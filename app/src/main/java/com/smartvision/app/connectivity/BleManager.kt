package com.smartvision.app.connectivity

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.smartvision.app.core.config.BleProtocolConfig
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.core.utilities.TimeUtils
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DiagnosticCommand
import com.smartvision.app.domain.models.DiagnosticCommandResponse
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.domain.models.LogSeverity
import com.smartvision.app.domain.models.SensorFrame
import com.smartvision.app.domain.models.SerialLogEntry
import com.smartvision.app.domain.repositories.BleDiscoveredDevice
import com.smartvision.app.domain.repositories.DiagnosticTransportProvider
import com.smartvision.app.domain.repositories.SensorDataProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BleManager @Inject constructor(
    @ApplicationContext private val context: Context
) : SensorDataProvider, DiagnosticTransportProvider {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val config = BleProtocolConfig()
    private val decoder = SensorPacketDecoder(config.fragmentTimeoutMs)
    private val imuFilter = ImuFilter()

    private val _sensorData = MutableStateFlow(SensorFrame())
    override val sensorData: StateFlow<SensorFrame> = _sensorData.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<BleDiscoveredDevice>>(emptyList())
    override val discoveredDevices: StateFlow<List<BleDiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    override val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _supportedCommands = MutableStateFlow(DiagnosticCommand.entries.toSet())
    override val supportedCommands: StateFlow<Set<DiagnosticCommand>> = _supportedCommands.asStateFlow()

    private val _serialLogs = MutableSharedFlow<SerialLogEntry>(extraBufferCapacity = 128)
    override val serialLogs: Flow<SerialLogEntry> = _serialLogs.asSharedFlow()

    private val _discoveredServiceSummary = MutableStateFlow<List<String>>(emptyList())
    val discoveredServiceSummary: StateFlow<List<String>> = _discoveredServiceSummary.asStateFlow()

    private var bluetoothGatt: BluetoothGatt? = null
    private var lastConnectedAddress: String? = null
    private var userInitiatedDisconnect = false
    private var watchdogJob: Job? = null
    private val recentImuSamples = ArrayDeque<ImuSample>()

    private val cccdQueue = ArrayDeque<BluetoothGattDescriptor>()
    private var writingDescriptor = false

    private val requestCounter = AtomicInteger(1)
    private val logCounter = AtomicLong(1)
    private val pendingCommands = ConcurrentHashMap<Int, CompletableDeferred<DiagnosticCommandResponse>>()

    private var lastTofSeq: Long? = null
    private var totalExpectedTof = 0L
    private var totalReceivedTof = 0L
    private var packetRateCounter = 0
    private var packetRateWindowStartMs = SystemClock.elapsedRealtime()

    private val bluetoothAdapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun hasBlePermissions(): Boolean =
        PermissionHelper.hasPermissions(context, PermissionHelper.requiredBluetoothPermissions())

    @SuppressLint("MissingPermission")
    override suspend fun startScan() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            emitLog(LogSeverity.WARN, "Bluetooth adapter is disabled or unavailable.")
            _connectionState.value = ConnectionState.ERROR
            return
        }
        if (!hasBlePermissions()) {
            emitLog(LogSeverity.WARN, "Bluetooth scan/connect permissions not granted.")
            _connectionState.value = ConnectionState.ERROR
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: run {
            emitLog(LogSeverity.ERROR, "BLE scanner unavailable on this device.")
            return
        }

        _discoveredDevices.value = emptyList()
        _isScanning.value = true
        emitLog(LogSeverity.INFO, "Scanning for BLE devices (${config.targetDeviceName})...")

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, scanCallback)
    }

    @SuppressLint("MissingPermission")
    override suspend fun stopScan() {
        if (!_isScanning.value) return
        _isScanning.value = false
        if (hasBlePermissions()) {
            runCatching { bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        }
        emitLog(LogSeverity.INFO, "BLE scan stopped.")
    }

    @SuppressLint("MissingPermission")
    override suspend fun connect(deviceAddress: String?) {
        if (!hasBlePermissions()) {
            emitLog(LogSeverity.ERROR, "Cannot connect: Bluetooth permissions missing.")
            _connectionState.value = ConnectionState.ERROR
            return
        }
        stopScan()
        val adapter = bluetoothAdapter ?: run {
            emitLog(LogSeverity.ERROR, "Bluetooth adapter unavailable.")
            _connectionState.value = ConnectionState.ERROR
            return
        }
        // Strict manual connection only: require an explicitly selected device address
        val address = deviceAddress?.trim()
        if (address.isNullOrBlank()) {
            emitLog(LogSeverity.WARN, "Select a discovered BLE device before connecting.")
            return
        }

        userInitiatedDisconnect = false
        lastConnectedAddress = address
        updateConnectionState(ConnectionState.CONNECTING)
        emitLog(LogSeverity.INFO, "Connecting manually to BLE GATT device $address...")

        val device: BluetoothDevice = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            emitLog(LogSeverity.ERROR, "Invalid BLE address: $address")
            updateConnectionState(ConnectionState.ERROR)
            return
        }

        bluetoothGatt?.close()
        decoder.clear()
        cccdQueue.clear()
        writingDescriptor = false
        imuFilter.reset()
        recentImuSamples.clear()

        bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        startWatchdog()
    }

    @SuppressLint("MissingPermission")
    override suspend fun disconnect() {
        userInitiatedDisconnect = true
        watchdogJob?.cancel()
        if (hasBlePermissions()) {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
        }
        bluetoothGatt = null
        cccdQueue.clear()
        writingDescriptor = false
        updateConnectionState(ConnectionState.DISCONNECTED)
        emitLog(LogSeverity.INFO, "BLE disconnected by user.")
    }

    override suspend fun reconnect() {
        val addr = lastConnectedAddress
        if (addr.isNullOrBlank()) {
            emitLog(LogSeverity.WARN, "No previously selected device to reconnect manually.")
            return
        }
        connect(addr)
    }

    fun zeroImuReference() {
        imuFilter.zeroReference()
        emitLog(LogSeverity.INFO, "BLE LSM6DS0 zero-reference applied.")
    }

    fun calibrateGyroBias(): Boolean {
        val samples = synchronized(recentImuSamples) { recentImuSamples.toList() }
        if (samples.isEmpty()) {
            emitLog(LogSeverity.WARN, "Cannot calibrate IMU: no live LSM6DS0 samples received yet.")
            return false
        }
        imuFilter.calibrateGyroBias(samples)
        emitLog(LogSeverity.INFO, "BLE LSM6DS0 gyro bias calibrated from ${samples.size} samples.")
        return true
    }

    @SuppressLint("MissingPermission")
    override suspend fun sendCommand(command: DiagnosticCommand): DiagnosticCommandResponse {
        val gatt = bluetoothGatt
        if (gatt == null || _connectionState.value == ConnectionState.DISCONNECTED || !hasBlePermissions()) {
            return DiagnosticCommandResponse(
                requestId = 0,
                command = command.commandName,
                status = "NOT_CONNECTED",
                code = 6,
                latencyMs = 0L,
                payloadJson = "{\"error\":\"BLE device not connected\"}"
            )
        }

        val service = gatt.getService(config.serviceUuid)
        val writeChar = service?.getCharacteristic(config.commandWriteCharacteristicUuid)
        if (writeChar == null) {
            return DiagnosticCommandResponse(
                requestId = 0,
                command = command.commandName,
                status = "NOT_SUPPORTED",
                code = 1,
                latencyMs = 0L,
                payloadJson = "{\"error\":\"Command characteristic not discovered on peripheral\"}"
            )
        }

        val reqId = requestCounter.getAndIncrement()
        val payload = "{\"id\":$reqId,\"cmd\":\"${command.commandName}\"}"
        val deferred = CompletableDeferred<DiagnosticCommandResponse>()
        pendingCommands[reqId] = deferred

        val startedAt = SystemClock.elapsedRealtime()
        emitLog(LogSeverity.CMD, "TX #$reqId: ${command.commandName}")

        val bytes = payload.toByteArray(Charsets.UTF_8)
        val writeSuccess = writeCharacteristicCompat(gatt, writeChar, bytes)
        if (!writeSuccess) {
            pendingCommands.remove(reqId)
            return DiagnosticCommandResponse(
                requestId = reqId,
                command = command.commandName,
                status = "WRITE_FAILED",
                code = 4,
                latencyMs = SystemClock.elapsedRealtime() - startedAt,
                payloadJson = "{\"error\":\"GATT write failed\"}"
            )
        }

        val response = withTimeoutOrNull(config.commandTimeoutMs) { deferred.await() }
        pendingCommands.remove(reqId)
        val measuredRtt = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(1L)
        return response?.copy(latencyMs = measuredRtt) ?: DiagnosticCommandResponse(
            requestId = reqId,
            command = command.commandName,
            status = "TIMEOUT",
            code = 6,
            latencyMs = measuredRtt,
            payloadJson = "{\"error\":\"Timed out after ${config.commandTimeoutMs} ms\"}"
        )
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(
                characteristic,
                value,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ) == BluetoothGatt.GATT_SUCCESS
        } else {
            characteristic.value = value
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            gatt.writeCharacteristic(characteristic)
        }
    }

    private fun startWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (true) {
                delay(1_000L)
                val current = _sensorData.value
                val now = SystemClock.elapsedRealtime()
                val latestSensorMs = maxOf(
                    current.tof?.receivedAtElapsedMs ?: 0L,
                    current.imu?.receivedAtElapsedMs ?: 0L
                )
                if (_connectionState.value == ConnectionState.LIVE &&
                    latestSensorMs > 0L &&
                    now - latestSensorMs > config.staleThresholdMs
                ) {
                    updateConnectionState(ConnectionState.STALE)
                    emitLog(LogSeverity.WARN, "BLE sensor stream stale (> ${config.staleThresholdMs} ms).")
                }
                if (hasBlePermissions() && _connectionState.value == ConnectionState.LIVE) {
                    runCatching { bluetoothGatt?.readRemoteRssi() }
                }
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            val name = result.scanRecord?.deviceName ?: device.name ?: "Unnamed BLE Device"
            val hasServiceUuid = result.scanRecord?.serviceUuids?.any { it.uuid == config.serviceUuid } == true
            val isCandidate = hasServiceUuid || name.contains(config.targetDeviceName, ignoreCase = true)
            val discovered = BleDiscoveredDevice(
                name = name,
                address = address,
                rssi = result.rssi,
                isSmartVisionCandidate = isCandidate
            )
            _discoveredDevices.update { current ->
                val others = current.filterNot { it.address == address }
                (listOf(discovered) + others).sortedWith(
                    compareByDescending<BleDiscoveredDevice> { it.isSmartVisionCandidate }
                        .thenByDescending { it.rssi }
                )
            }
        }

        override fun onScanFailed(errorCode: Int) {
            _isScanning.value = false
            emitLog(LogSeverity.ERROR, "BLE scan failed (errorCode=$errorCode).")
            updateConnectionState(ConnectionState.ERROR)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                emitLog(LogSeverity.INFO, "BLE GATT connected. Requesting MTU ${config.requestedMtu}...")
                gatt.requestMtu(config.requestedMtu)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                emitLog(
                    if (userInitiatedDisconnect) LogSeverity.INFO else LogSeverity.WARN,
                    if (userInitiatedDisconnect) "BLE GATT disconnected." else "BLE connection lost (status=$status). Use Reconnect Manually."
                )
                updateConnectionState(if (userInitiatedDisconnect) ConnectionState.DISCONNECTED else ConnectionState.ERROR)
                gatt.close()
                if (bluetoothGatt === gatt) bluetoothGatt = null
                // No automatic reconnection per manual-connection policy
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            _sensorData.update { it.copy(negotiatedMtu = mtu) }
            emitLog(LogSeverity.INFO, "Negotiated BLE MTU=$mtu (status=$status). Discovering services...")
            gatt.discoverServices()
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                emitLog(LogSeverity.ERROR, "Service discovery failed (status=$status).")
                updateConnectionState(ConnectionState.ERROR)
                return
            }

            val summaries = gatt.services.map { svc ->
                val chars = svc.characteristics.joinToString(", ") { it.uuid.toString().take(8) }
                "${svc.uuid} [$chars]"
            }
            _discoveredServiceSummary.value = summaries

            val service = gatt.getService(config.serviceUuid)
            if (service == null) {
                emitLog(LogSeverity.WARN, "SmartVision service UUID ${config.serviceUuid} not found on device.")
                updateConnectionState(ConnectionState.DEGRADED)
                return
            }

            listOf(
                config.tofCharacteristicUuid,
                config.imuCharacteristicUuid,
                config.statusCharacteristicUuid,
                config.diagnosticLogCharacteristicUuid,
                config.commandResponseCharacteristicUuid
            ).forEach { charUuid ->
                service.getCharacteristic(charUuid)?.let { ch ->
                    gatt.setCharacteristicNotification(ch, true)
                    ch.getDescriptor(config.cccdUuid)?.let { desc ->
                        cccdQueue.add(desc)
                    }
                }
            }
            writeNextDescriptor(gatt)
            updateConnectionState(ConnectionState.LIVE)
            emitLog(LogSeverity.INFO, "SmartVision BLE characteristics subscribed.")
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            writingDescriptor = false
            writeNextDescriptor(gatt)
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                _sensorData.update { it.copy(rssiDbm = rssi) }
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleNotification(characteristic.uuid, value)
        }

        @Suppress("DEPRECATION")
        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val bytes = characteristic.value ?: return
            handleNotification(characteristic.uuid, bytes)
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun writeNextDescriptor(gatt: BluetoothGatt) {
        if (writingDescriptor) return
        val next = cccdQueue.poll() ?: return
        writingDescriptor = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(next, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            next.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            gatt.writeDescriptor(next)
        }
    }

    private fun handleNotification(charUuid: UUID, bytes: ByteArray) {
        val now = SystemClock.elapsedRealtime()
        packetRateCounter++
        val windowElapsed = now - packetRateWindowStartMs
        var computedRateHz: Float? = null
        if (windowElapsed >= 1_000L) {
            computedRateHz = (packetRateCounter * 1000f) / windowElapsed
            packetRateCounter = 0
            packetRateWindowStartMs = now
        }

        when (charUuid) {
            config.commandResponseCharacteristicUuid -> {
                val decoded = decoder.feedNotification(bytes, now)
                val text = when (decoded) {
                    is DecodedBlePacket.CommandResponse -> decoded.jsonPayload
                    else -> bytes.toString(Charsets.UTF_8).trim()
                }
                resolveCommandResponse(text, now)
            }

            config.diagnosticLogCharacteristicUuid -> {
                val decoded = decoder.feedNotification(bytes, now)
                if (decoded is DecodedBlePacket.LogLine) {
                    emitLog(decoded.severity, decoded.message)
                } else {
                    emitLog(LogSeverity.RAW, bytes.toString(Charsets.UTF_8).trim())
                }
            }

            else -> {
                when (val decoded = decoder.feedNotification(bytes, now)) {
                    is DecodedBlePacket.ToF -> {
                        val seq = decoded.frame.sequence
                        lastTofSeq?.let { prev ->
                            if (seq > prev) {
                                totalExpectedTof += (seq - prev)
                                totalReceivedTof += 1
                            }
                        } ?: run {
                            totalExpectedTof = 1
                            totalReceivedTof = 1
                        }
                        lastTofSeq = seq
                        val lossPct = if (totalExpectedTof > 0) {
                            (((totalExpectedTof - totalReceivedTof).coerceAtLeast(0L)).toFloat() / totalExpectedTof) * 100f
                        } else 0f
                        _sensorData.update {
                            it.copy(
                                tof = decoded.frame,
                                connectionState = ConnectionState.LIVE,
                                packetRateHz = computedRateHz ?: it.packetRateHz,
                                estimatedPacketLossPercent = lossPct
                            )
                        }
                    }

                    is DecodedBlePacket.Imu -> {
                        synchronized(recentImuSamples) {
                            if (recentImuSamples.size >= 25) recentImuSamples.pollFirst()
                            recentImuSamples.addLast(decoded.sample)
                        }
                        val filtered = imuFilter.update(decoded.sample)
                        _sensorData.update {
                            it.copy(
                                imu = filtered,
                                connectionState = ConnectionState.LIVE,
                                packetRateHz = computedRateHz ?: it.packetRateHz
                            )
                        }
                    }

                    is DecodedBlePacket.Status -> {
                        _sensorData.update {
                            it.copy(
                                telemetry = decoded.telemetry,
                                connectionState = ConnectionState.LIVE
                            )
                        }
                    }

                    is DecodedBlePacket.Error -> emitLog(LogSeverity.WARN, "BLE packet error: ${decoded.reason}")
                    else -> Unit
                }
            }
        }
    }

    private fun resolveCommandResponse(jsonText: String, nowElapsedMs: Long) {
        emitLog(LogSeverity.DATA, "RX CMD: $jsonText")
        runCatching {
            val obj = JSONObject(jsonText)
            val id = obj.optInt("id", -1)
            val cmd = obj.optString("cmd", "")
            val status = obj.optString("status", "OK")
            val code = obj.optInt("code", 0)
            pendingCommands.remove(id)?.complete(
                DiagnosticCommandResponse(
                    requestId = id,
                    command = cmd,
                    status = status,
                    code = code,
                    latencyMs = 0L,
                    payloadJson = jsonText
                )
            )
        }
    }

    private fun updateConnectionState(state: ConnectionState) {
        _connectionState.value = state
        _sensorData.update { it.copy(connectionState = state) }
    }

    private fun emitLog(severity: LogSeverity, message: String) {
        _serialLogs.tryEmit(
            SerialLogEntry(
                id = logCounter.getAndIncrement(),
                timestampText = TimeUtils.formatHms(),
                epochMs = System.currentTimeMillis(),
                severity = severity,
                message = message
            )
        )
    }
}

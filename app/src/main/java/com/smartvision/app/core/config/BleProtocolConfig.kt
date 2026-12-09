package com.smartvision.app.core.config

import java.util.UUID

/**
 * Centralized BLE GATT configuration for the XIAO ESP32-S3 Sense firmware contract.
 *
 * NOTE: UUIDs below are configurable development defaults and must be aligned with
 * the hardware teammate's ESP32 firmware before physical hardware integration.
 */
data class BleProtocolConfig(
    val targetDeviceName: String = DEFAULT_DEVICE_NAME,
    val protocolVersion: Int = PROTOCOL_VERSION,
    val serviceUuid: UUID = UUID.fromString(DEFAULT_SERVICE_UUID),
    val tofCharacteristicUuid: UUID = UUID.fromString(DEFAULT_TOF_CHAR_UUID),
    val imuCharacteristicUuid: UUID = UUID.fromString(DEFAULT_IMU_CHAR_UUID),
    val statusCharacteristicUuid: UUID = UUID.fromString(DEFAULT_STATUS_CHAR_UUID),
    val diagnosticLogCharacteristicUuid: UUID = UUID.fromString(DEFAULT_LOG_CHAR_UUID),
    val commandWriteCharacteristicUuid: UUID = UUID.fromString(DEFAULT_CMD_WRITE_CHAR_UUID),
    val commandResponseCharacteristicUuid: UUID = UUID.fromString(DEFAULT_CMD_RESP_CHAR_UUID),
    val cccdUuid: UUID = UUID.fromString(CCCD_UUID),
    val requestedMtu: Int = 512,
    val connectTimeoutMs: Long = 10_000L,
    val commandTimeoutMs: Long = 3_000L,
    val fragmentTimeoutMs: Long = 250L,
    val staleThresholdMs: Long = 2_000L,
    val maxReconnectAttempts: Int = 5
) {
    companion object {
        const val DEFAULT_DEVICE_NAME = "SmartVision"
        const val PROTOCOL_VERSION = 1

        const val DEFAULT_SERVICE_UUID = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
        const val DEFAULT_TOF_CHAR_UUID = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
        const val DEFAULT_IMU_CHAR_UUID = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"
        const val DEFAULT_STATUS_CHAR_UUID = "6e400004-b5a3-f393-e0a9-e50e24dcca9e"
        const val DEFAULT_LOG_CHAR_UUID = "6e400005-b5a3-f393-e0a9-e50e24dcca9e"
        const val DEFAULT_CMD_WRITE_CHAR_UUID = "6e400006-b5a3-f393-e0a9-e50e24dcca9e"
        const val DEFAULT_CMD_RESP_CHAR_UUID = "6e400007-b5a3-f393-e0a9-e50e24dcca9e"
        const val CCCD_UUID = "00002902-0000-1000-8000-00805f9b34fb"
    }
}

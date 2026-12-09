package com.smartvision.app.hardwarelab

import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.core.utilities.TimeUtils
import com.smartvision.app.data.database.DiagnosticLogDao
import com.smartvision.app.data.database.DiagnosticLogEntity
import com.smartvision.app.domain.models.LogSeverity
import com.smartvision.app.domain.models.SerialLogEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Arduino IDE-style Wireless Serial Monitor manager with bounded ring buffer,
 * pause/resume, severity filtering, search, local log clear, and export formatting.
 */
@Singleton
class SerialMonitorManager @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val diagnosticLogDao: DiagnosticLogDao
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val localIdCounter = AtomicLong(100_000L)

    private val _logs = MutableStateFlow<List<SerialLogEntry>>(emptyList())
    val logs: StateFlow<List<SerialLogEntry>> = _logs.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _autoScroll = MutableStateFlow(true)
    val autoScroll: StateFlow<Boolean> = _autoScroll.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedSeverities = MutableStateFlow(LogSeverity.entries.toSet())
    val selectedSeverities: StateFlow<Set<LogSeverity>> = _selectedSeverities.asStateFlow()

    init {
        scope.launch {
            hardwareConnectionManager.serialLogs.collect { entry ->
                if (!_isPaused.value) {
                    appendEntry(entry)
                }
            }
        }
    }

    fun appendLocalLog(severity: LogSeverity, message: String, isSimulated: Boolean) {
        appendEntry(
            SerialLogEntry(
                id = localIdCounter.getAndIncrement(),
                timestampText = TimeUtils.formatHms(),
                epochMs = System.currentTimeMillis(),
                severity = severity,
                message = message,
                isSimulated = isSimulated
            )
        )
    }

    @Synchronized
    private fun appendEntry(entry: SerialLogEntry) {
        val current = _logs.value
        val updated = if (current.size >= MAX_LOG_LINES) {
            current.drop(current.size - MAX_LOG_LINES + 1) + entry
        } else {
            current + entry
        }
        _logs.value = updated
        scope.launch(Dispatchers.IO) {
            runCatching {
                diagnosticLogDao.insert(
                    DiagnosticLogEntity(
                        epochMs = entry.epochMs,
                        severity = entry.severity.tag,
                        message = entry.message,
                        isSimulated = entry.isSimulated
                    )
                )
            }
        }
    }

    fun setPaused(paused: Boolean) {
        _isPaused.value = paused
    }

    fun togglePaused() {
        _isPaused.value = !_isPaused.value
    }

    fun setAutoScroll(enabled: Boolean) {
        _autoScroll.value = enabled
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun toggleSeverity(severity: LogSeverity) {
        val current = _selectedSeverities.value
        _selectedSeverities.value = if (severity in current && current.size > 1) {
            current - severity
        } else {
            current + severity
        }
    }

    fun clearLogs() {
        _logs.value = emptyList()
        scope.launch(Dispatchers.IO) {
            runCatching { diagnosticLogDao.clearAll() }
        }
    }

    fun filteredLogs(): List<SerialLogEntry> {
        val q = _searchQuery.value.trim()
        val severities = _selectedSeverities.value
        return _logs.value.filter { entry ->
            entry.severity in severities &&
                (q.isEmpty() || entry.message.contains(q, ignoreCase = true) || entry.severity.tag.contains(q, ignoreCase = true))
        }
    }

    fun exportLogsAsText(): String = filteredLogs().joinToString("\n") { entry ->
        val simPrefix = if (entry.isSimulated) "[SIM] " else ""
        "[${entry.timestampText}] ${entry.severity.tag}: $simPrefix${entry.message}"
    }

    companion object {
        const val MAX_LOG_LINES = 500
    }
}

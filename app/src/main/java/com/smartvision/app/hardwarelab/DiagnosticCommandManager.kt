package com.smartvision.app.hardwarelab

import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.domain.models.DiagnosticCommand
import com.smartvision.app.domain.models.DiagnosticCommandResponse
import com.smartvision.app.domain.models.LogSeverity
import com.smartvision.app.guidance.GuidanceEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Enforces the allowlisted diagnostic command contract:
 * - Rejects arbitrary non-allowlisted strings without sending to hardware
 * - Blocks disruptive commands while Walking Assistance is active
 * - Logs command requests & responses to the Serial Monitor
 */
@Singleton
class DiagnosticCommandManager @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val guidanceEngine: GuidanceEngine,
    private val serialMonitorManager: SerialMonitorManager
) {
    private val _lastResponse = MutableStateFlow<DiagnosticCommandResponse?>(null)
    val lastResponse: StateFlow<DiagnosticCommandResponse?> = _lastResponse.asStateFlow()

    suspend fun executeRawInput(rawInput: String): DiagnosticCommandResponse {
        val parsed = DiagnosticCommand.fromInput(rawInput)
        if (parsed == null) {
            val isSim = hardwareConnectionManager.currentMode.value.isSimulated
            val resp = DiagnosticCommandResponse(
                requestId = 0,
                command = rawInput.trim().ifBlank { "<EMPTY>" },
                status = "UNSUPPORTED_COMMAND",
                code = 1,
                latencyMs = 0L,
                payloadJson = "{\"error\":\"Command not in allowlist. Allowed: ${DiagnosticCommand.entries.joinToString { it.commandName }}\"}",
                isSimulated = isSim
            )
            serialMonitorManager.appendLocalLog(
                LogSeverity.WARN,
                "Blocked non-allowlisted command '${resp.command}'",
                isSimulated = isSim
            )
            _lastResponse.value = resp
            return resp
        }
        return execute(parsed)
    }

    suspend fun execute(command: DiagnosticCommand): DiagnosticCommandResponse {
        val isSim = hardwareConnectionManager.currentMode.value.isSimulated
        if (command.disruptiveToAssistance && guidanceEngine.isWalkingAssistanceActive.value) {
            val resp = DiagnosticCommandResponse(
                requestId = 0,
                command = command.commandName,
                status = "BUSY_ASSISTANCE_ACTIVE",
                code = 3,
                latencyMs = 0L,
                payloadJson = "{\"error\":\"Blocked disruptive command while Walking Assistance is active\"}",
                isSimulated = isSim
            )
            serialMonitorManager.appendLocalLog(
                LogSeverity.WARN,
                "Blocked ${command.commandName}: stop Walking Assistance first.",
                isSimulated = isSim
            )
            _lastResponse.value = resp
            return resp
        }

        val resp = hardwareConnectionManager.sendDiagnosticCommand(command)
        _lastResponse.value = resp
        return resp
    }
}

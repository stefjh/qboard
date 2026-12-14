package org.example.qvackeyboard.settings.state

import kotlinx.coroutines.CancellationException
import org.example.qvackeyboard.keyboard.ReadinessIssue
import org.example.qvackeyboard.workflows.CompactSpeechAdvice

internal data class VoiceSetupDeviceAdvice(
    val compactSpeech: CompactSpeechAdvice? = null,
    val deferWriting: Boolean = false,
)

internal data class VoiceSetupAssessment(
    val issue: ReadinessIssue? = ReadinessIssue.Checking,
    val device: VoiceSetupDeviceAdvice = VoiceSetupDeviceAdvice(),
) {
    /** Speech readiness remains usable even if an optional device signal fails. */
    suspend fun withDeviceAdvice(read: suspend () -> VoiceSetupDeviceAdvice): VoiceSetupAssessment =
        try { copy(device = read()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { this }
}

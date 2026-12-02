package org.example.qvackeyboard.capture

import org.example.qvackeyboard.keyboard.InputControl
import org.example.qvackeyboard.workflows.*

/** Derives control availability from the session and current screen facts.
 * The IME still authorizes a tap and may explain a blocked prerequisite. */
internal data class KeyboardPresentation(
    val busy: Boolean,
    val recording: Boolean,
    val keepScreenOn: Boolean,
    val showRecovery: Boolean,
    val listenEnabled: Boolean,
    val selectionEnabled: Boolean,
    val voiceActionEnabled: Boolean,
    val fixEnabled: Boolean,
    val recovery: SessionState.RecoveryRequired?,
) {
    companion object {
        fun of(state: SessionState, hasEditor: Boolean, hasPreset: Boolean,
            runtimeReady: Boolean, voiceActionApproved: Boolean = false, voice: InputControl? = null): KeyboardPresentation {
            val busy = state.pendingOperation() != null
            val recording = state is SessionState.Active && state.stage == SessionStage.RECORDING
            val ready = hasEditor && runtimeReady && !busy
            return KeyboardPresentation(
                busy, recording,
                // Stop & Draft still owns the visible field while speech is transcribed
                // and the desktop works. Release the display when the user has a choice to make.
                hasEditor && voice == InputControl.ASK_AGENT && state is SessionState.Active &&
                    (state.stage == SessionStage.TRANSCRIBING || state.stage == SessionStage.PROCESSING),
                state is SessionState.RecoveryRequired || state is SessionState.CleanupBlocked || state is SessionState.QuestionRequired,
                hasEditor && (recording || ready && hasPreset),
                ready && hasPreset,
                ready && voiceActionApproved,
                runtimeReady && (!busy || state is SessionState.RecoveryRequired),
                state as? SessionState.RecoveryRequired,
            )
        }
    }
}

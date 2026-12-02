package org.example.qvackeyboard.capture

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.keyboard.InputControl
import org.example.qvackeyboard.keyboard.ReadinessIssue
import org.example.qvackeyboard.platform.EditorBlock
import org.example.qvackeyboard.settings.ExposurePresentation
import org.example.qvackeyboard.workflows.*

internal class KeyboardStateHolder(
    private val session: StateFlow<SessionState>,
    private val exposure: StateFlow<OperationExposure?>,
    private val runtime: StateFlow<LocalRuntimeState>,
    private val activity: StateFlow<InferenceActivity?>,
) {
    private val configuredRoute = RouteExposure(InferenceExposure.ON_DEVICE)
    private var dismissed: OperationId? = null
    private var refreshPending = false
    var readinessControl = InputControl.LISTEN

    val updates = combine(session, exposure, runtime, activity) { _, _, _, _ -> Unit }

    fun dismissCompletedResult() {
        val completed = session.value as? SessionState.Completed ?: return
        if (!completed.remoteStopUnconfirmed) dismissed = completed.operation
    }

    fun deferReadinessRefresh() { refreshPending = true }

    fun takeReadinessRefresh(): Boolean {
        if (!refreshPending || session.value.pendingOperation() != null) return false
        refreshPending = false
        return true
    }

    fun snapshot(
        hasEditor: Boolean,
        preset: PromptPreset?,
        editorBlock: EditorBlock?,
        agentApproved: Boolean,
        voiceControl: (SessionState) -> InputControl?,
        blocker: (InputControl) -> ReadinessIssue?,
        recovery: (SessionState, InputControl?) -> ReadinessIssue?,
    ): KeyboardRenderState {
        val current = session.value
        val state = if (current is SessionState.Completed && current.operation === dismissed) SessionState.Idle else current
        val voice = voiceControl(state)
        val issue = recovery(state, voice) ?: if (hasEditor && state.pendingOperation() == null) blocker(readinessControl) else null
        val recording = state is SessionState.Active && state.stage == SessionStage.RECORDING
        return KeyboardRenderState(state, hasEditor, preset, runtime.value, activity.value, voice, agentApproved,
            readinessControl, ExposurePresentation.choose(state, exposure.value, configuredRoute),
            if (recording) null else blocker(InputControl.LISTEN), issue, editorBlock)
    }
}

package org.example.qvackeyboard.capture

import org.example.qvackeyboard.keyboard.ProblemPresentation
import org.example.qvackeyboard.keyboard.InputControl
import org.example.qvackeyboard.keyboard.KeyboardReadiness
import org.example.qvackeyboard.keyboard.KeyboardSettingsPage
import org.example.qvackeyboard.keyboard.ReadinessFix
import org.example.qvackeyboard.keyboard.ReadinessIssue
import org.example.qvackeyboard.keyboard.agentRepair
import kotlinx.coroutines.CancellationException
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.R
import org.example.qvackeyboard.workflows.*

/** Owns UI command context, not the editor lease or the session's job.
 * Service callbacks serialize access on Android main. Rendering only reads it. */
internal class KeyboardController(
    private val session: InputSession,
    private val preferences: ActionPreferences,
    private val textModels: TextModelSettings,
    private val planText: (ModelSelection, ProcessingLimits) -> Outcome<InferencePlan>,
    private val actions: VoiceActionFactory,
) {
    private data class VoiceOperation(val id: OperationId, val control: InputControl, val authorized: () -> Boolean)
    private var voice: VoiceOperation? = null
    private var admittingVoice: OperationId? = null
    private var preparingInput = false

    private fun planInput(speech: ModelSelection, limits: ProcessingLimits, preset: PromptPreset,
        values: Map<String, String>, modifiers: List<PromptStage>, configured: Outcome<InferencePlan>): Outcome<InferencePlan> =
        InferenceRequirements.of(preset, values, modifiers.isNotEmpty()).plan(speech, limits, configured)

    /** Validate visible intent before saving choices or planning any execution. */
    suspend fun prepareInput(id: OperationId, target: EditorTarget, speech: ModelSelection, limits: ProcessingLimits,
        preset: PromptPreset?, selection: KeyboardInputSelection, modifiers: List<PromptStage>,
        language: LanguagePreference, authorized: () -> Boolean): KeyboardInputPreparation {
        if (preparingInput || session.state.value.pendingOperation() != null)
            return KeyboardInputPreparation.Refused(KeyboardRequestProblem.BUSY)
        preparingInput = true
        return try { prepareSnapshot(id, target, speech, limits, preset, selection, modifiers, language, authorized) }
        finally { preparingInput = false }
    }

    private suspend fun prepareSnapshot(id: OperationId, target: EditorTarget, speech: ModelSelection,
        limits: ProcessingLimits, preset: PromptPreset?, selection: KeyboardInputSelection,
        modifiers: List<PromptStage>, language: LanguagePreference, authorized: () -> Boolean): KeyboardInputPreparation {
        if (preset == null) return KeyboardInputPreparation.Refused(KeyboardRequestProblem.NO_PRESET)
        // A delayed Spinner callback cannot authorize a request using another cached flow.
        if (selection.visiblePreset != preset.id)
            return KeyboardInputPreparation.Refused(KeyboardRequestProblem.VISIBLE_PRESET_CHANGED)
        val snapshot = preset.detached()
        val values = selection.parameters.toMap()
        val stages = if (selection.modifier) modifiers.map { it.copy(preset = it.preset.detached(), parameters = it.parameters.toMap()) } else emptyList()
        val configured = try { planText(speech, limits) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return KeyboardInputPreparation.Failed(FailureCode.ADAPTER_FAILED) }
        val plan = planInput(speech, limits, snapshot, values, stages, configured)
        if (plan is Outcome.Failed) return KeyboardInputPreparation.Failed(plan.code)
        plan as Outcome.Success
        try { preferences.savePresetValues(snapshot, values) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return KeyboardInputPreparation.Refused(KeyboardRequestProblem.PARAMETERS_NOT_SAVED) }
        // Persistence suspends. The Android host must still own this exact view, choices and editor epoch.
        if (!authorized()) return KeyboardInputPreparation.Refused(KeyboardRequestProblem.REQUEST_CHANGED)
        return KeyboardInputPreparation.Ready(InputRequest(id, target, snapshot, language,
            plan.value.selection, plan.value.limits, values, stages).detached())
    }

    fun prepareAction(control: InputControl, conversation: AgentConversationMode) = actions.prepare(control, conversation)

    fun recoveryIssue(state: SessionState, hasEditor: Boolean, voice: InputControl?, readiness: KeyboardReadiness): ReadinessIssue? {
        val problem = ProblemPresentation.problem(state, hasEditor)
        val code = (problem as? SessionProblem.Failed)?.code ?: return null
        if (voice == InputControl.ASK_AGENT) return agentRepair(code)
        if (state is SessionState.CleanupBlocked) return null
        if (code != FailureCode.MODEL_MISSING || state !is SessionState.RecoveryRequired || state.stage != FailedStage.GENERATION) return null
        val missing = readiness.issue(InputControl.SELECTION)
        if (missing?.fix is ReadinessFix.Model) return missing
        val text = if (!readiness.required.translation) try { textModels.selectedTextModel() } catch (_: Exception) { null } else null
        return if (text != null) ReadinessIssue(R.string.keyboard_text_required, ReadinessFix.Model(text))
            else ReadinessIssue(R.string.problem_model_missing, ReadinessFix.Settings(KeyboardSettingsPage.MODELS))
    }

    suspend fun listen(request: InputRequest) = session.startVoice(request)
    suspend fun select(request: InputRequest, text: PrivateText) = session.submitText(request, text)

    suspend fun ask(request: VoiceActionRequest, recognizer: SpeechRecognizer, control: InputControl,
        action: EditorAction, authorized: () -> Boolean): Admission {
        require(control.voiceAction)
        if (session.state.value.pendingOperation() != null) return Admission.Busy
        if (!authorized()) return Admission.Refused(FailureCode.PROVIDER_CHANGED)
        voice = VoiceOperation(request.operation, control, authorized)
        admittingVoice = request.operation
        var accepted = false
        try {
            return session.startVoiceAction(request, recognizer, action)
                .also { accepted = it == Admission.Accepted }
        } finally {
            if (admittingVoice === request.operation) admittingVoice = null
            if (!accepted && voice?.id === request.operation) voice = null
        }
    }

    fun voiceControl(state: SessionState): InputControl? {
        val operation = if (state is SessionState.Completed) state.operation else state.pendingOperation()
        return voice?.takeIf { it.id === operation }?.control
    }

    fun approvalChanged(state: SessionState): Boolean =
        voice?.let { it.id === state.pendingOperation() && !it.authorized() } == true

    fun observeSession() {
        if (admittingVoice == null && voiceControl(session.state.value) == null) voice = null
    }

    fun onEditorInvalidated() {
        if (admittingVoice == null && session.state.value.pendingOperation() == null) voice = null
    }
}

internal enum class KeyboardRequestProblem { NO_PRESET, VISIBLE_PRESET_CHANGED, PARAMETERS_NOT_SAVED, REQUEST_CHANGED, BUSY }
internal sealed interface KeyboardInputPreparation {
    data class Ready(val request: InputRequest) : KeyboardInputPreparation
    data class Refused(val problem: KeyboardRequestProblem) : KeyboardInputPreparation
    data class Failed(val code: FailureCode) : KeyboardInputPreparation
}

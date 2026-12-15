package org.example.qvackeyboard.capture

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.wiring.QBoardApplication
import org.example.qvackeyboard.settings.SettingsActivity
import org.example.qvackeyboard.settings.state.ActionRolePolicy
import org.example.qvackeyboard.platform.AndroidAudioCapture
import org.example.qvackeyboard.platform.AndroidEditorOutput
import org.example.qvackeyboard.platform.EditorKey
import org.example.qvackeyboard.R
import org.example.qvackeyboard.keyboard.InputControl
import org.example.qvackeyboard.keyboard.ReadinessObservation
import org.example.qvackeyboard.keyboard.KeyboardSettingsPage
import org.example.qvackeyboard.keyboard.ReadinessFix
import org.example.qvackeyboard.keyboard.ReadinessIssue
import org.example.qvackeyboard.keyboard.ProblemPresentation
import org.example.qvackeyboard.presentation.PresetLabels
import org.example.qvackeyboard.workflows.*
import java.util.UUID

/** Android input lifecycle and editor ownership. The view renders facts; the coordinator prepares requests. */
class LocalSpeechInputMethodService : InputMethodService() {
    private val app get() = application as QBoardApplication
    private val baseLimits = ProcessingLimits(VoiceCaptureProfile.MAX_MILLIS, 8_000, 512, 120_000, 180_000, 90_000)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val desktopNotices by lazy { getSharedPreferences("desktop-work", MODE_PRIVATE) }
    private val review get() = app.outboundReview
    private val editor by lazy { AndroidEditorOutput(review::authorize) }
    private var keyboard: KeyboardView? = null
    private var flows: List<PromptPreset> = emptyList()
    private var modifiers: List<PromptStage> = emptyList()
    private val readinessObservation = ReadinessObservation(scope) { render() }
    private val readiness get() = readinessObservation.value
    private lateinit var presentation: KeyboardStateHolder
    private var selectedPreset: PromptPreset? = null
    private var presetJob: Job? = null
    private var presetGeneration = 0L
    private lateinit var session: InputSession
    private lateinit var controller: KeyboardController
    private var target: EditorTarget? = null
    private var observer: Job? = null
    private val runtime get() = app.localRuntime.status

    override fun onCreate() {
        super.onCreate()
        val diagnostics = object : WorkflowDiagnostics {
            override fun record(code: WorkflowDiagnostic) { android.util.Log.w("QvacCapture", code.name) }
            override fun dictationDelivered(timing: DictationTiming) {
                android.util.Log.i("QvacCapture", "DICTATION_STOP_TO_INSERT elapsed_ms=${timing.stopToInsertionMillis}")
                app.practiceDictation.delivered(timing)
            }
        }
        val audio: AudioCapture = try {
            AndroidAudioCapture(this, app.recordings, scope)
        } catch (_: Exception) {
            android.util.Log.w("QvacCapture", "STORAGE_UNAVAILABLE")
            object : AudioCapture {
                override suspend fun start(request: RecordingRequest): Outcome<Unit> = Outcome.Failed(FailureCode.STORAGE_FAILED)
                override suspend fun stop(operation: OperationId): Outcome<RecordedAudio> = Outcome.Failed(FailureCode.STORAGE_FAILED)
                override suspend fun cancel(operation: OperationId) = Unit
                override suspend fun release(operation: OperationId) = Unit
            }
        }
        val bindings = app.textProviders.bindings(diagnostics)
        session = DefaultInputSession(scope, audio, bindings, editor.output, diagnostics, 2_000) {
            desktopNotices.edit().putString("unconfirmed", java.util.UUID.randomUUID().toString()).apply()
        }
        controller = KeyboardController(session, app.actionPreferences, app.modelSettings, app.textProviders::plan,
            ConfiguredAgentVoiceActionFactory(app.workspaceAccess::inputGrant, app.workspace.agent))
        presentation = KeyboardStateHolder(session.state, session.exposure, runtime.state, runtime.activity)
        scope.launch { app.agentSettings.load() }
    }

    override fun onEvaluateFullscreenMode() = false
    override fun onCreateInputView(): View {
        requireNotNull(window.window).addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        observer?.cancel()
        keyboard?.close()
        val labels = PresetLabels(this) { app.starterPresets }
        val next = KeyboardView(this, layoutInflater, scope, labels, ::handle, ::pressKey) { target != null }
        keyboard = next
        refreshPresets()
        refreshReadiness()
        observer = scope.launch {
            launch { review.observe(next::renderReview) }
            launch {
                app.agentSettings.state.collect {
                    if (controller.approvalChanged(session.state.value)) invalidate(CancellationReason.USER, rebind = true)
                    else render()
                }
            }
            presentation.updates.collect {
                controller.observeSession()
                if (presentation.takeReadinessRefresh()) refreshReadiness()
                render()
            }
        }
        return next.view
    }

    /** Android navigation and editor access remain here; widgets only emit typed intent. */
    private fun handle(command: KeyboardCommand) {
        when (command) {
            KeyboardCommand.Listen -> toggleRecording()
            KeyboardCommand.Selection -> submitSelection()
            is KeyboardCommand.AskAgent -> askAgent(command.conversation)
            is KeyboardCommand.ApproveText -> review.approve(command.ticket, command.pause)
            is KeyboardCommand.DismissText -> review.dismiss(command.ticket)
            KeyboardCommand.ResumeTextReview -> review.resume()
            is KeyboardCommand.AcknowledgeDesktopNotice -> {
                if (desktopNotices.getString("unconfirmed", null) == command.notice) {
                    desktopNotices.edit().remove("unconfirmed").apply()
                    render()
                }
            }
            KeyboardCommand.Cancel -> invalidate(CancellationReason.USER, rebind = true)
            KeyboardCommand.Settings -> openSettings()
            KeyboardCommand.EditModifiers -> openSettings { putExtra(SettingsActivity.EXTRA_EDIT_MODIFIERS, true) }
            KeyboardCommand.ModifierChanged -> refreshActionReadiness()
            KeyboardCommand.ParametersChanged -> { presentation.dismissCompletedResult(); refreshReadiness() }
            is KeyboardCommand.Repair -> when (val fix = command.fix) {
                ReadinessFix.Retry -> refreshReadiness()
                is ReadinessFix.Model -> openSettings { putExtra(SettingsActivity.EXTRA_DOWNLOAD_MODEL_ID, fix.model.id.value) }
                is ReadinessFix.Settings -> openSettings { putExtra(SettingsActivity.EXTRA_REPAIR_PAGE, fix.page.name) }
            }
            is KeyboardCommand.Recover -> scope.launch {
                if (session.recover(command.operation, command.ticket, command.action) != ActionAdmission.ACCEPTED)
                    notice(R.string.keyboard_recovery_expired)
            }
            is KeyboardCommand.SelectPreset -> {
                val choice = flows.singleOrNull { it.id == command.id } ?: return
                if (choice.id == selectedPreset?.id) return
                val generation = ++presetGeneration
                val view = keyboard
                keyboard?.disablePresetSelection()
                scope.launch {
                    try {
                        app.actionPreferences.selectPreset(choice.id)
                        if (generation != presetGeneration || keyboard !== view) return@launch
                        selectedPreset = choice
                        keyboard?.bindActions(flows, selectedPreset, modifiers.isNotEmpty(),
                            app.modifierRoles)
                        bindParameters(); refreshActionReadiness()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        if (generation == presetGeneration && keyboard === view) {
                            keyboard?.bindActions(flows, selectedPreset, modifiers.isNotEmpty(),
                                app.modifierRoles)
                            notice(R.string.keyboard_preset_error)
                        }
                    }
                }
            }
            is KeyboardCommand.Answer -> {
                scope.launch {
                    if (session.answerQuestion(command.operation, command.ticket, command.choice) != ActionAdmission.ACCEPTED)
                        notice(R.string.agent_question_expired)
                }
            }
            is KeyboardCommand.Source -> {
                scope.launch {
                    if (session.resolveLanguage(command.operation, command.ticket, command.language) != ActionAdmission.ACCEPTED) {
                        android.util.Log.w("QvacCapture", "LANGUAGE_RECOVERY_REFUSED")
                        notice(R.string.keyboard_recovery_expired)
                    }
                }
            }
        }
    }

    private fun toggleRecording() {
        keyboard?.stopEditorRepeat()
        scope.launch {
            val state = session.state.value
            if (state is SessionState.Active && state.stage == SessionStage.RECORDING) {
                session.stopRecording(state.operation)
            } else {
                val destination = target ?: return@launch
                if (showBlocker(InputControl.LISTEN)) return@launch
                val id = OperationId(UUID.randomUUID().toString())
                val voice = readiness.speech.inputPlan(baseLimits) ?: return@launch
                val request = inputRequest(id, destination, voice.speech, voice.language) ?: return@launch
                if (target != destination) return@launch
                val practiceField = currentInputEditorInfo?.takeIf { it.packageName == packageName }?.privateImeOptions
                val admission = controller.listen(request)
                if (admission == Admission.Accepted) app.practiceDictation.admitted(practiceField, id)
                presentAdmission(admission)
            }
        }
    }

    private fun openSettings(configure: Intent.() -> Unit = {}) {
        stopEditorRepeat()
        invalidate(CancellationReason.IME_HIDDEN)
        startActivity(Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            configure()
        })
    }

    private suspend fun inputRequest(id: OperationId, destination: EditorTarget, speech: ModelSelection,
        language: LanguagePreference): InputRequest? {
        val view = keyboard ?: return null
        val visible = view.selection()
        val action = selectedPreset
        val generation = readinessObservation.generation
        return when (val result = controller.prepareInput(id, destination, speech, baseLimits, action,
            visible, modifiers, language) {
                target == destination && keyboard === view && selectedPreset === action &&
                    readinessObservation.generation == generation && view.selection() == visible
            }) {
            is KeyboardInputPreparation.Ready -> result.request
            is KeyboardInputPreparation.Failed -> { notice(ProblemPresentation.message(result.code)); null }
            is KeyboardInputPreparation.Refused -> {
                if (result.problem == KeyboardRequestProblem.VISIBLE_PRESET_CHANGED)
                    android.util.Log.w("QvacCapture", "FLOW_SELECTION_MISMATCH")
                notice(when (result.problem) {
                    KeyboardRequestProblem.PARAMETERS_NOT_SAVED -> R.string.parameter_required
                    KeyboardRequestProblem.BUSY -> R.string.problem_busy
                    else -> R.string.keyboard_preset_error
                })
                null
            }
        }
    }

    private fun submitSelection() {
        keyboard?.stopEditorRepeat()
        val destination = target ?: return
        if (showBlocker(InputControl.SELECTION)) return
        val selected = editor.selectedText(destination, 8_000)
        if (selected !is Outcome.Success) { notice(R.string.keyboard_no_selection); return }
        val id = OperationId(UUID.randomUUID().toString())
        // Explicit text has no speech hint; the text workflow ignores this field for selected input.
        scope.launch {
            val request = inputRequest(id, destination, ModelSelection.Recommended, LanguagePreference.Auto) ?: return@launch
            presentAdmission(controller.select(request, selected.value))
        }
    }

    private fun askAgent(conversation: AgentConversationMode) {
        val prepared = controller.prepareAction(InputControl.ASK_AGENT, conversation) ?: run {
            openSettings { putExtra(SettingsActivity.EXTRA_REPAIR_PAGE, KeyboardSettingsPage.AGENT.name) }
            return
        }
        startVoiceAction(prepared)
    }

    private fun startVoiceAction(prepared: PreparedVoiceAction) {
        keyboard?.stopEditorRepeat()
        if (session.state.value.pendingOperation() != null) return
        // The editor lease is an output target. Never read editor text here.
        val destination = target ?: return
        if (showBlocker(prepared.control)) return
        val id = OperationId(UUID.randomUUID().toString())
        val limits = baseLimits.copy(maxInputCodePoints = prepared.maxInputCodePoints)
        val voice = readiness.speech.inputPlan(limits) ?: return
        val request = VoiceActionRequest(id, destination, voice)
        val recognizer = app.localRuntime.speech
        scope.launch {
            if (target != destination) return@launch
            val admission = controller.ask(request, recognizer, prepared.control, prepared.create(), prepared.authorized)
            if (admission != Admission.Accepted) presentAdmission(admission)
        }
    }

    private fun presentAdmission(admission: Admission) = when (admission) {
        Admission.Accepted -> consumeModifiers()
        Admission.Busy -> notice(R.string.problem_busy)
        is Admission.Refused -> notice(ProblemPresentation.message(admission.code))
    }

    private fun consumeModifiers() {
        if (keyboard?.consumeModifier() != true) return
        // Request already owns the preset/revision snapshot. Retry reuses it;
        // consuming the UI toggle must not start model checks during inference.
        if (session.state.value.pendingOperation() == null) refreshReadiness()
        else presentation.deferReadinessRefresh()
    }

    private fun refreshPresets() {
        presetJob?.cancel()
        val generation = ++presetGeneration
        selectedPreset = null
        keyboard?.disablePresetSelection()
        render()
        presetJob = scope.launch {
            try { app.loadPreferences() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notice(R.string.keyboard_preset_error); return@launch }
            val items = when (val result = app.presets.list()) {
                is Outcome.Success -> result.value
                is Outcome.Failed -> { notice(R.string.keyboard_preset_error); render(); return@launch }
            }
            if (generation != presetGeneration) return@launch
            val preferred = try { app.actionPreferences.selectedPresetId() } catch (_: Exception) { null }
            val roles = app.modifierRoles
            modifiers = items.filter { ActionRolePolicy.isModifier(it, roles.keys) }.map {
                PromptStage(it, app.actionPreferences.presetValues(it))
            }
            flows = items.filter { item -> modifiers.none { it.preset.id == item.id } }
            selectedPreset = flows.singleOrNull { it.id == preferred } ?: flows.firstOrNull()
            keyboard?.bindActions(flows, selectedPreset, modifiers.isNotEmpty(), roles)
            bindParameters()
            refreshReadiness()
        }
    }

    private fun bindParameters() {
        val preset = selectedPreset
        keyboard?.bindParameters(preset, if (preset == null) emptyMap() else app.actionPreferences.presetValues(preset))
    }

    private fun pressKey(key: EditorKey): Boolean {
        // Invalidate first, then bind a fresh epoch. A delayed transcript cannot
        // overwrite manual editing or commit to a cursor position it never owned.
        invalidate(CancellationReason.USER, rebind = true)
        val destination = target ?: return false
        val outcome = editor.pressKey(destination, key)
        if (outcome != CommitOutcome.INSERTED) notice(R.string.keyboard_edit_unknown)
        return outcome == CommitOutcome.INSERTED
    }

    private fun refreshActionReadiness() {
        presentation.dismissCompletedResult()
        presentation.readinessControl = InputControl.LISTEN
        refreshReadiness()
    }

    private fun inputBlocker(control: InputControl): ReadinessIssue? = readiness.blocker(
        control, selectedPreset?.processing, keyboard?.parameterValues().orEmpty(),
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
    )

    private fun showBlocker(control: InputControl): Boolean {
        presentation.readinessControl = control
        if (inputBlocker(control) == null) return false
        presentation.dismissCompletedResult()
        render()
        return true
    }

    private fun refreshReadiness() {
        val required = InferenceRequirements.of(selectedPreset, keyboard?.parameterValues().orEmpty(), keyboard?.modifierEnabled() == true)
        readinessObservation.refresh(required) { publish ->
            app.loadPreferences()
            app.readiness.checkKeyboardReadiness(required, baseLimits, publish)
        }
    }

    private fun stopEditorRepeat() { keyboard?.stopEditorRepeat() }

    private fun render() {
        keyboard?.renderDesktopNotice(desktopNotices.getString("unconfirmed", null))
        keyboard?.render(presentation.snapshot(target != null, selectedPreset, editor.bindingBlock,
            app.workspaceAccess.inputGrant() != null, controller::voiceControl, ::inputBlocker) { state, voice ->
            controller.recoveryIssue(state, target != null, voice, readiness)
        })
    }

    /** Transient notices replace any older diagnostic tooltip along with its visible text. */
    private fun notice(message: Int) { keyboard?.notice(message) }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        stopEditorRepeat()
        // Android replays this callback with the same connection while rebuilding
        // the IME after rotation. That rebuild does not end the editor epoch.
        if (!editor.retainsRestart(restarting, info, currentInputConnection)) bindEditor(info)
        render()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        stopEditorRepeat()
        // onStartInput owns new epochs. Showing/recreating a view is presentation
        // only, unless the actual connection or field has changed underneath us.
        if (!editor.matches(info, currentInputConnection)) bindEditor(info)
        render()
    }

    private fun bindEditor(info: EditorInfo?) {
        invalidate(CancellationReason.EDITOR_INVALIDATED)
        target = editor.bind(info, currentInputConnection)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        stopEditorRepeat()
        var rebuilt = false
        try {
            editor.rebuildViews { super.onConfigurationChanged(newConfig) }
            rebuilt = true
        } finally {
            // No grace timer or package-name guess: a hidden/replaced field loses
            // its ticket even if it happened during a configuration dispatch.
            if (!rebuilt || !editor.retainsAfterRebuild(isInputViewShown, currentInputEditorInfo, currentInputConnection))
                invalidate(CancellationReason.EDITOR_INVALIDATED)
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        review.refresh()
        // Android may restore the same view after hiding it without recreating
        // the input view. Rebind the current editor, never an old cached target.
        if (target == null) target = editor.bind(currentInputEditorInfo, currentInputConnection)
        refreshPresets()
        refreshReadiness()
        render()
    }

    override fun onUpdateSelection(oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldStart, oldEnd, newStart, newEnd, candidatesStart, candidatesEnd)
        if (oldStart != newStart || oldEnd != newEnd) invalidate(CancellationReason.EDITOR_INVALIDATED, rebind = true)
    }

    private fun invalidate(reason: CancellationReason, rebind: Boolean = false) {
        val operation = session.state.value.pendingOperation()
        controller.onEditorInvalidated()
        keyboard?.hideQuestion()
        editor.invalidate()
        target = null
        review.dismissPending()
        operation?.let { id -> scope.launch { session.cancel(id, reason) } }
        if (rebind) target = editor.bind(currentInputEditorInfo, currentInputConnection)
        render()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        stopEditorRepeat()
        if (finishingInput || !editor.rebuildingViews) invalidate(CancellationReason.IME_HIDDEN)
        super.onFinishInputView(finishingInput)
    }
    override fun onFinishInput() { stopEditorRepeat(); invalidate(CancellationReason.EDITOR_INVALIDATED); super.onFinishInput() }
    override fun onUnbindInput() { stopEditorRepeat(); invalidate(CancellationReason.EDITOR_INVALIDATED); super.onUnbindInput() }
    override fun onWindowHidden() {
        stopEditorRepeat()
        readinessObservation.invalidate()
        // Only defer hides nested inside synchronous framework recreation. The
        // configuration callback checks final visibility before permitting writes.
        if (!editor.rebuildingViews) invalidate(CancellationReason.IME_HIDDEN)
        super.onWindowHidden()
    }
    override fun onDestroy() {
        stopEditorRepeat()
        readinessObservation.invalidate()
        presetGeneration++
        presetJob?.cancel()
        editor.invalidate()
        observer?.cancel()
        review.dismissPending()
        keyboard?.hideQuestion()
        // Start cleanup before cancelling the owner. Workflow cleanup is NonCancellable.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { session.close() }
        scope.cancel()
        keyboard?.close()
        keyboard = null
        super.onDestroy()
    }
}

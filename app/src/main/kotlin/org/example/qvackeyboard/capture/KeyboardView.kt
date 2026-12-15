package org.example.qvackeyboard.capture

import org.example.qvackeyboard.keyboard.ProblemPresentation
import org.example.qvackeyboard.keyboard.InputControl
import org.example.qvackeyboard.keyboard.ReadinessFix
import org.example.qvackeyboard.keyboard.ReadinessIssue
import android.content.Context
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.*
import kotlinx.coroutines.CoroutineScope
import org.example.qvackeyboard.R
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.platform.EditorBlock
import org.example.qvackeyboard.presentation.PresetLabels
import org.example.qvackeyboard.platform.EditorKey
import org.example.qvackeyboard.platform.HeldKeyRepeater
import org.example.qvackeyboard.settings.ActionChoices
import org.example.qvackeyboard.settings.ChoiceQuestionPanel
import org.example.qvackeyboard.settings.InferenceStatus
import org.example.qvackeyboard.settings.KeyboardExposureRenderer
import org.example.qvackeyboard.settings.PresetParameterPanel
import org.example.qvackeyboard.settings.StatusKind
import org.example.qvackeyboard.settings.panels.PresetPresentation
import org.example.qvackeyboard.settings.panels.showStatus
import org.example.qvackeyboard.workflows.*

/** Capture visible controls together. Delayed Spinner callbacks are not execution authority. */
internal data class KeyboardInputSelection(val visiblePreset: PresetId?, val parameters: Map<String, String>, val modifier: Boolean)

/** Presentation consumes immutable facts. It has no Application, model, connection or session service. */
internal data class KeyboardRenderState(
    val session: SessionState,
    val hasEditor: Boolean,
    val preset: PromptPreset?,
    val runtime: LocalRuntimeState,
    val activity: InferenceActivity?,
    val voice: InputControl?,
    val agentApproved: Boolean,
    val readinessControl: InputControl,
    val route: RouteExposure,
    val listenIssue: ReadinessIssue?,
    val issue: ReadinessIssue?,
    val editorBlock: EditorBlock?,
)

/** Widget ownership and projection only. Manual keys keep a synchronous host acknowledgment. */
internal class KeyboardView(
    private val context: Context,
    inflater: LayoutInflater,
    scope: CoroutineScope,
    private val presetLabels: PresetLabels,
    private val command: (KeyboardCommand) -> Unit,
    private val pressKey: (EditorKey) -> Boolean,
    private val hasEditor: () -> Boolean,
) {
    private val content = inflater.inflate(R.layout.voice_keyboard, null, false)
    private val reviewPanel = OutboundReviewPanel(context, ::emit)
    private val status = content.findViewById<TextView>(R.id.keyboard_status)
    private val fixMessage = content.findViewById<TextView>(R.id.keyboard_model_status)
    private val fixButton = content.findViewById<Button>(R.id.keyboard_download_model)
    private val presetSelector = content.findViewById<Spinner>(R.id.keyboard_flow)
    private val polish = content.findViewById<ToggleButton>(R.id.keyboard_polish)
    private val selectionButton = content.findViewById<Button>(R.id.keyboard_selection)
    private val agentActions = AgentActionButtons(content.findViewById(R.id.keyboard_ask_agent)) { mode ->
        emit(KeyboardCommand.AskAgent(mode))
    }
    private val retry = content.findViewById<Button>(R.id.keyboard_retry)
    private val original = content.findViewById<Button>(R.id.keyboard_original)
    private val record = content.findViewById<Button>(R.id.keyboard_listen)
    private val cancel = content.findViewById<Button>(R.id.keyboard_cancel)
    private val editKeys = listOf(R.id.keyboard_backspace to EditorKey.BACKSPACE,
        R.id.keyboard_enter to EditorKey.ENTER, R.id.keyboard_space to EditorKey.SPACE)
        .map { (id, key) -> content.findViewById<Button>(id).apply { setOnClickListener { edit(key) } } }
    private val question = ChoiceQuestionPanel(context)
    private val parameters = PresetParameterPanel(context, presetLabels) { emit(KeyboardCommand.ParametersChanged) }
    private val exposure = KeyboardExposureRenderer(content, content.findViewById(R.id.keyboard_exposure), record)
    private val repeater = HeldKeyRepeater(scope)
    private var repeatEpoch = 0L
    private var presets: List<PromptPreset> = emptyList()
    private var hasModifiers = false
    private var renderedFix: ReadinessFix? = null
    private var recovering = false
    private var closed = false
    val view: ScrollView

    init {
        content.findViewById<LinearLayout>(R.id.keyboard_question).addView(question.view)
        content.findViewById<LinearLayout>(R.id.keyboard_parameters).addView(parameters.view)
        fixButton.setOnClickListener { renderedFix?.let { emit(KeyboardCommand.Repair(it)) } }
        correctionListener()
        polish.setOnLongClickListener {
            emit(KeyboardCommand.EditModifiers)
            true // Editing a prompt must not also toggle it on.
        }
        selectionButton.setOnClickListener { emit(KeyboardCommand.Selection) }
        record.setOnClickListener { emit(KeyboardCommand.Listen) }
        cancel.setOnClickListener { stopEditorRepeat(); emit(KeyboardCommand.Cancel) }
        content.findViewById<Button>(R.id.keyboard_settings).setOnClickListener { emit(KeyboardCommand.Settings) }
        installBackspaceRepeat(editKeys.first())
        view = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val screenCap = resources.getFraction(R.fraction.keyboard_max_screen_height,
                    resources.displayMetrics.heightPixels, resources.displayMetrics.heightPixels).toInt()
                val parentCap = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
                    else MeasureSpec.getSize(heightMeasureSpec)
                val cap = minOf(resources.getDimensionPixelSize(R.dimen.keyboard_max_height), screenCap, parentCap)
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
            }
        }.apply {
            isFillViewport = false
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(reviewPanel.view)
                addView(content)
            })
            // Reserve Android's delivered navigation inset, not a device-specific guessed height.
            setOnApplyWindowInsetsListener { child, insets ->
                child.setPadding(0, 0, 0, org.example.qvackeyboard.platform.AndroidWindowInsets.navigationBottom(insets) +
                    resources.getDimensionPixelSize(R.dimen.keyboard_padding))
                insets
            }
            requestApplyInsets()
        }
    }

    private fun emit(value: KeyboardCommand) { if (!closed) command(value) }
    private fun edit(key: EditorKey) = !closed && pressKey(key)
    private fun correctionListener() = polish.setOnCheckedChangeListener { _, _ -> emit(KeyboardCommand.ModifierChanged) }
    fun selection() = KeyboardInputSelection(presets.getOrNull(presetSelector.selectedItemPosition)?.id,
        parameters.values().toMap(), polish.isChecked)
    fun parameterValues() = parameters.values().toMap()
    fun modifierEnabled() = polish.isChecked
    fun disablePresetSelection() { presetSelector.isEnabled = false }
    fun bindParameters(preset: PromptPreset?, values: Map<String, String>) = parameters.bind(preset, values)
    fun bindActions(items: List<PromptPreset>, selected: PromptPreset?, modifiersPresent: Boolean, roles: Map<PresetId, String>) {
        presets = items.toList()
        hasModifiers = modifiersPresent
        polish.visibility = if (hasModifiers) View.VISIBLE else View.GONE
        val modifierLabel = presetLabels.modifiers(roles).values.joinToString(" + ")
        polish.textOn = text(R.string.keyboard_correction_checked, modifierLabel)
        polish.textOff = modifierLabel
        presetSelector.onItemSelectedListener = null
        presetSelector.adapter = ActionChoices(context, presets, presetLabels)
        presetSelector.setSelection(presets.indexOf(selected).coerceAtLeast(0))
        presetSelector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, child: View?, position: Int, id: Long) {
                presets.getOrNull(position)?.let { emit(KeyboardCommand.SelectPreset(it.id)) }
            }
        }
    }

    /** Consume only presentation state; the admitted request already owns its modifier snapshot. */
    fun consumeModifier(): Boolean {
        if (!polish.isChecked) return false
        polish.setOnCheckedChangeListener(null)
        polish.isChecked = false
        correctionListener()
        return true
    }

    fun renderDesktopNotice(notice: String?) {
        val button = content.findViewById<Button>(R.id.keyboard_remote_notice)
        button.visibility = if (notice == null) View.GONE else View.VISIBLE
        button.setOnClickListener {
            if (notice != null) command(KeyboardCommand.AcknowledgeDesktopNotice(notice))
        }
    }

    fun renderReview(state: OutboundReviewState) {
        content.visibility = if (state.pending == null) View.VISIBLE else View.GONE
        reviewPanel.render(state)
        if (state.pending != null) view.scrollTo(0, 0)
    }

    fun hideQuestion() = question.hide()
    fun stopEditorRepeat() {
        repeatEpoch++
        repeater.stop()
        editKeys.first().let { it.isPressed = false; it.parent?.requestDisallowInterceptTouchEvent(false) }
    }
    private fun installBackspaceRepeat(button: Button) {
        var accepted = false
        button.setOnClickListener { accepted = edit(EditorKey.BACKSPACE) }
        fun release() { repeater.stop(); button.isPressed = false; button.parent?.requestDisallowInterceptTouchEvent(false) }
        button.setOnTouchListener { _, event ->
            if (closed || !button.isEnabled) { release(); return@setOnTouchListener false }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    button.isPressed = true
                    button.parent?.requestDisallowInterceptTouchEvent(true)
                    val epoch = repeatEpoch
                    button.performClick() // One deletion and accessibility feedback, no extra UP click.
                    if (accepted) repeater.start(ViewConfiguration.getLongPressTimeout().toLong(),
                        context.resources.getInteger(R.integer.backspace_repeat_interval_ms).toLong()) {
                        !closed && repeatEpoch == epoch && hasEditor() && edit(EditorKey.BACKSPACE)
                    }
                }
                MotionEvent.ACTION_MOVE -> if (event.x < 0 || event.y < 0 || event.x >= button.width || event.y >= button.height) release()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> release()
            }
            true
        }
    }

    fun render(facts: KeyboardRenderState) {
        if (closed) return
        val state = facts.session
        val style = exposure.render(facts.route)
        val runtimeReady = facts.runtime == LocalRuntimeState.IDLE
        val controls = KeyboardPresentation.of(state, facts.hasEditor, facts.preset != null, runtimeReady, facts.agentApproved, facts.voice)
        view.keepScreenOn = controls.keepScreenOn
        if (controls.showRecovery && !recovering) view.post { view.smoothScrollTo(0, 0) }
        recovering = controls.showRecovery
        val busy = controls.busy
        val recording = controls.recording
        val voiceActive = facts.voice != null && busy
        record.setText(if (recording && voiceActive) R.string.agent_stop_ask else if (recording) R.string.stop_listening else R.string.listen)
        record.contentDescription = if (recording) text(when (facts.voice) {
            InputControl.ASK_AGENT -> R.string.agent_stop_ask_help
            else -> R.string.stop_input_description
        }) else if (facts.listenIssue != null) text(R.string.keyboard_listen_blocked, text(facts.listenIssue.message))
        else facts.preset?.let { text(R.string.listen_input_description, text(PresetPresentation.behavior(it))) } ?: text(R.string.listen)
        record.tooltipText = record.contentDescription
        record.isEnabled = controls.listenEnabled
        parameters.enabled(!busy)
        // A tap may explain a missing prerequisite. Admission checks it before reading selected text.
        selectionButton.isEnabled = controls.selectionEnabled
        agentActions.render(facts.agentApproved, busy, controls.voiceActionEnabled)
        polish.isEnabled = !busy
        polish.visibility = if (busy || !hasModifiers) View.GONE else View.VISIBLE
        polish.setTextColor(context.getColor(if (polish.isChecked) style.accent else R.color.keyboard_muted))
        presetSelector.isEnabled = !busy
        renderedFix = facts.issue?.fix
        fixMessage.visibility = if (renderedFix != null) View.VISIBLE else View.GONE
        facts.issue?.takeIf { it.fix != null }?.let { fixMessage.showStatus(text(it.message), it.blocking) }
        val fixLabel = when (val fix = renderedFix) {
            ReadinessFix.Retry -> text(R.string.keyboard_retry)
            is ReadinessFix.Model -> text(R.string.model_get_named, fix.model.name)
            is ReadinessFix.Settings -> text(fix.page.button)
            null -> null
        }
        fixButton.visibility = if (fixLabel == null) View.GONE else View.VISIBLE
        if (fixLabel != null) fixButton.text = fixLabel
        bindRecovery(retry, controls.recovery, RecoveryAction.RETRY)
        bindRecovery(original, controls.recovery, RecoveryAction.INSERT_ORIGINAL)
        fixButton.isEnabled = controls.fixEnabled
        editKeys.forEach { it.isEnabled = facts.hasEditor }
        cancel.visibility = if (busy) View.VISIBLE else View.GONE
        record.alpha = if (record.isEnabled && facts.listenIssue == null) 1f else 0.38f
        editKeys.forEach { it.alpha = if (it.isEnabled) 1f else 0.38f }
        renderStatus(facts, runtimeReady, voiceActive)
        status.tooltipText = ProblemPresentation.problem(state, facts.hasEditor)?.let(ProblemPresentation::diagnosticCode)
        renderQuestion(facts)
    }

    private fun bindRecovery(button: Button, prompt: SessionState.RecoveryRequired?, action: RecoveryAction) {
        if (prompt == null || action !in prompt.actions) {
            button.visibility = View.GONE
            button.setOnClickListener(null)
            return
        }
        button.visibility = View.VISIBLE
        button.setOnClickListener { emit(KeyboardCommand.Recover(prompt.operation, prompt.ticket, action)) }
    }

    private fun renderStatus(facts: KeyboardRenderState, runtimeReady: Boolean, voiceActive: Boolean) {
        fun show(value: String, error: Boolean = false) = status.showStatus(value, error, R.color.keyboard_muted)
        val state = facts.session
        if (!facts.hasEditor) return show(text(when (facts.editorBlock) {
            EditorBlock.PASSWORD -> R.string.keyboard_password
            EditorBlock.UNSUPPORTED_INPUT -> R.string.keyboard_unsupported
            else -> R.string.keyboard_no_connection
        }), true)
        val issue = facts.issue
        if (issue?.fix != null && (state !is SessionState.Completed || !state.remoteStopUnconfirmed)) return show("")
        when (state) {
            SessionState.Idle -> when {
                issue != null -> show(text(issue.message), issue.blocking)
                facts.preset == null -> show(text(R.string.keyboard_preset_error), true)
                !runtimeReady && facts.runtime == LocalRuntimeState.BLOCKED -> show(text(R.string.keyboard_cleanup_blocked), true)
                !runtimeReady -> show(text(R.string.keyboard_cleaning))
                else -> show(correctionHint(facts) ?: readyLabel(facts))
            }
            is SessionState.Active -> {
                val detail = InferenceStatus.resolve(state.stage, facts.runtime, facts.activity)
                val message = if (voiceActive && state.stage == SessionStage.RECORDING) text(R.string.agent_recording)
                else if (facts.voice == InputControl.ASK_AGENT && state.stage == SessionStage.PROCESSING) text(when (state.delivery) {
                    null -> R.string.agent_connecting
                    AgentDelivery.PREPARING -> R.string.agent_preparing
                    AgentDelivery.SUBMITTING -> R.string.agent_submitting
                    AgentDelivery.QUEUED -> R.string.agent_queued
                    AgentDelivery.DIRECT_PEER_SEEN -> R.string.agent_peer_seen
                    AgentDelivery.DIRECT_PEER_UNSEEN -> R.string.agent_peer_unseen
                    AgentDelivery.RESPONDING -> R.string.agent_waiting
                    AgentDelivery.APPROVAL_REQUESTED -> R.string.agent_awaiting_tool
                })
                else if (detail == StatusKind.LOADING && facts.activity != null) text(when (facts.activity.capability) {
                    Capability.TRANSCRIPTION -> R.string.keyboard_loading_speech
                    Capability.TRANSLATION -> R.string.keyboard_loading_translation
                    Capability.TEXT_GENERATION -> R.string.keyboard_loading_text
                }) else text(when (detail) {
                    StatusKind.LISTENING -> R.string.keyboard_recording
                    StatusKind.TRANSCRIBING -> R.string.keyboard_transcribing
                    StatusKind.TRANSLATING -> R.string.keyboard_translating
                    StatusKind.GENERATING -> R.string.keyboard_generating_text
                    StatusKind.INSERTING -> R.string.keyboard_inserting
                    StatusKind.CLEANING -> R.string.keyboard_cleaning
                    else -> R.string.keyboard_processing
                })
                show(message)
            }
            is SessionState.RecoveryRequired -> show(text(R.string.keyboard_recovery, ProblemPresentation.message(context, state.problem)), true)
            is SessionState.QuestionRequired -> show(text(if (state.question.offersInsertion)
                R.string.agent_insert_offer else R.string.agent_choice_waiting))
            is SessionState.Completed -> {
                val outcome = state.completion
                fun completed(value: String, error: Boolean = false) {
                    if (state.remoteStopUnconfirmed) show(value + "\n" + text(R.string.provider_stop_unconfirmed), true)
                    else show(value, error)
                }
                when (outcome) {
                    Completion.Inserted -> when {
                        facts.voice == InputControl.ASK_AGENT -> completed(text(R.string.agent_message_ready))
                        issue != null -> completed(text(issue.message), issue.blocking)
                        else -> completed(correctionHint(facts) ?: text(R.string.speech_inserted))
                    }
                    is Completion.Cancelled -> completed(text(R.string.keyboard_cancelled))
                    is Completion.Failed -> completed(text(R.string.keyboard_failure, ProblemPresentation.message(context, outcome.problem)), true)
                }
            }
            is SessionState.CleanupBlocked -> show(text(R.string.keyboard_cleanup_blocked), true)
        }
    }

    private fun correctionHint(facts: KeyboardRenderState): String? {
        if (facts.readinessControl.voiceAction || !polish.isChecked) return null
        val translation = facts.preset?.processing as? PresetProcessing.Translate
        val targetLabel = translation?.let { parameters.choiceLabel(it.targetParameter) }
        return if (targetLabel == null) text(R.string.keyboard_correction_armed)
            else text(R.string.keyboard_correction_translation, targetLabel)
    }
    private fun readyLabel(facts: KeyboardRenderState): String {
        if (facts.readinessControl == InputControl.ASK_AGENT) return text(R.string.keyboard_ready_agent)
        when (val action = facts.preset?.processing) {
            PresetProcessing.PassThrough -> return text(if (facts.readinessControl == InputControl.SELECTION)
                R.string.keyboard_ready_unchanged else R.string.keyboard_ready_dictation)
            is PresetProcessing.Translate -> parameters.choiceLabel(action.targetParameter)?.let { return text(R.string.keyboard_ready_translation, it) }
            else -> Unit
        }
        return text(R.string.speech_ready)
    }
    private fun renderQuestion(facts: KeyboardRenderState) {
        val state = facts.session
        if (state is SessionState.QuestionRequired && facts.hasEditor) {
            if (state.question.offersInsertion) {
                question.showInsertion(state.operation, state.ticket, state.question.options.single()) {
                    emit(KeyboardCommand.Answer(state.operation, state.ticket, 0))
                }
            } else {
                val options = state.question.options.mapIndexed { index, label -> ParameterChoice(index.toString(), label) }
                question.show(state.operation, state.question.prompt, options, ticket = state.ticket,
                    placeholder = R.string.agent_choice_placeholder, confirmLabel = R.string.agent_choice_send) { option ->
                    option.toIntOrNull()?.let { emit(KeyboardCommand.Answer(state.operation, state.ticket, it)) }
                }
            }
            question.view.parent?.let { (it as View).visibility = View.VISIBLE }
            return
        }
        val recovery = state as? SessionState.RecoveryRequired
        if (recovery?.problem != SessionProblem.Failed(FailureCode.LANGUAGE_UNCERTAIN) || !facts.hasEditor) { question.hide(); return }
        val choices = facts.preset?.let(PresetParameters::translationSources).orEmpty()
        if (choices.isEmpty()) { question.hide(); return }
        // Inline choices preserve the original editor epoch without an overlay or editable field.
        question.show(recovery.operation, text(R.string.language_question), choices, recovery.ticket) { language ->
            emit(KeyboardCommand.Source(recovery.operation, recovery.ticket, language))
        }
        question.view.parent?.let { (it as View).visibility = View.VISIBLE }
    }
    fun notice(message: Int) { if (!closed) { status.showStatus(text(message), true); status.tooltipText = null } }
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    fun close() { reviewPanel.clear(); view.keepScreenOn = false; stopEditorRepeat(); question.hide(); closed = true; presets = emptyList(); presetSelector.onItemSelectedListener = null }
}

package org.example.qvackeyboard.settings.pages

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.example.qvackeyboard.R
import org.example.qvackeyboard.presentation.PresetLabels
import org.example.qvackeyboard.core.LanguagePreference
import org.example.qvackeyboard.core.LocalModelDescriptor
import org.example.qvackeyboard.core.ModelId
import org.example.qvackeyboard.core.PresetId
import org.example.qvackeyboard.core.PromptPreset
import org.example.qvackeyboard.keyboard.ReadinessFix
import org.example.qvackeyboard.keyboard.SpeechReadiness
import org.example.qvackeyboard.platform.AndroidWindowInsets
import org.example.qvackeyboard.pairing.InvitationKind
import org.example.qvackeyboard.settings.panels.AboutPanel
import org.example.qvackeyboard.settings.panels.AgentReplySettingsPanel
import org.example.qvackeyboard.settings.panels.AgentSetupPanel
import org.example.qvackeyboard.settings.panels.InputGuidePanel
import org.example.qvackeyboard.settings.panels.ModelGroup
import org.example.qvackeyboard.settings.panels.ModelSetupPanel
import org.example.qvackeyboard.settings.panels.ParameterEditorPanel
import org.example.qvackeyboard.settings.panels.PresetPresentation
import org.example.qvackeyboard.settings.panels.PresetSetupPanel
import org.example.qvackeyboard.settings.panels.SettingsOverview
import org.example.qvackeyboard.settings.panels.SettingsWidgets
import org.example.qvackeyboard.settings.panels.VoiceSettingsPanel
import org.example.qvackeyboard.settings.state.VoiceSetupDeviceAdvice
import org.example.qvackeyboard.settings.panels.VoiceSetupPanel
import org.example.qvackeyboard.settings.panels.showStatus
import org.example.qvackeyboard.settings.state.AgentPreferencesDraft
import org.example.qvackeyboard.settings.state.AgentSetupController
import org.example.qvackeyboard.settings.state.MicrophonePermissionPolicy
import org.example.qvackeyboard.settings.state.ModelEntry
import org.example.qvackeyboard.settings.state.ParameterSchemaEditor
import org.example.qvackeyboard.settings.state.SettingsPage
import org.example.qvackeyboard.settings.state.VoiceSettingsDraft
import org.example.qvackeyboard.workflows.ActionPreferences
import org.example.qvackeyboard.workflows.DictationTiming
import org.example.qvackeyboard.settings.state.PracticeDictation
import org.example.qvackeyboard.workflows.SetupRecommendationPolicy
import org.example.qvackeyboard.workflows.LocalModelManagement
import org.example.qvackeyboard.workflows.LocalRuntimeControl
import org.example.qvackeyboard.workflows.ModelImportSource
import org.example.qvackeyboard.workflows.ModelSettings
import org.example.qvackeyboard.workflows.PresetDraftSession
import org.example.qvackeyboard.workflows.SetupPreferences
import org.example.qvackeyboard.workflows.VoiceSettings

internal interface PresetPageActions : AutoCloseable {
    fun open(id: PresetId)
    fun showList(newAction: () -> Unit)
    fun confirmReload(draft: PresetDraftSession)
}

internal class VoiceSetupInputs(
    val ime: ComponentName,
    val models: ModelSettings,
    val preferences: SetupPreferences,
    val checkSpeech: suspend () -> SpeechReadiness,
    val deviceAdvice: suspend (SpeechReadiness) -> VoiceSetupDeviceAdvice,
)

/** One rendered page owns its views and observers. Drafts are retained by the activity. */
internal class SettingsPageView(
    private val activity: Activity,
    parent: CoroutineScope,
    private val presetLabels: PresetLabels,
    private val navigate: (SettingsPage) -> Unit,
    private val refresh: () -> Unit,
    bindPresets: (LinearLayout, SettingsWidgets, CoroutineScope) -> PresetPageActions,
) : AutoCloseable {
    private val owner = SettingsPageScope(parent)
    private val ui = SettingsWidgets(activity, owner::dispatch)
    private val root = ui.column().apply {
        val gap = (16 * resources.displayMetrics.density).toInt()
        setPadding(gap, gap, gap, gap)
    }
    val view = ScrollView(activity).apply {
        addView(root)
        setOnApplyWindowInsetsListener { container, insets ->
            val space = AndroidWindowInsets.settingsContent(insets)
            container.setPadding(space.left, space.top, space.right, space.bottom)
            insets
        }
        requestApplyInsets()
    }
    private val overview = SettingsOverview(ui)
    private val presets = bindPresets(root, ui, owner)
    private var practiceSession: PracticeDictation.Session? = null
    private var setup: VoiceSetupPanel? = null
    private var model: ModelSetupPanel? = null
    private var parameters: ParameterEditorPanel? = null
    private var refreshMicrophone: (() -> Unit)? = null
    private var voiceDialog: AlertDialog? = null

    private fun go(page: SettingsPage) {
        owner.dispatch { navigate(page) }
    }

    fun backButton(back: () -> Unit) {
        root.addView(ui.button(activity.getString(R.string.settings_back), back))
    }

    fun home(returnLabel: Int, pairingInProgress: Boolean, voiceSetup: VoiceSetupInputs,
             language: () -> LanguagePreference.Explicit?, roles: Map<PresetId, String>,
             microphone: () -> MicrophonePermissionPolicy.Action, request: () -> Unit,
             repair: (ReadinessFix) -> Unit) {
        if (pairingInProgress) {
            root.addView(ui.button(activity.getString(R.string.agent_device_open_status)) { go(SettingsPage.AGENT) })
        }
        val panel = VoiceSetupPanel(activity, ui, owner, voiceSetup.ime, voiceSetup.models, voiceSetup.preferences,
            voiceSetup.checkSpeech, voiceSetup.deviceAdvice, { microphoneLabel(microphone()) }, request,
            { if (owner.isActive) repair(it) }, { go(SettingsPage.PRACTICE) })
        setup = panel
        panel.refresh()
        overview.home(root, panel.view, language, ::go) { modifierEntries(roles) }
        root.addView(ui.button(activity.getString(returnLabel)) { activity.finish() })
    }

    fun practice(settings: VoiceSettings, practice: PracticeDictation, openCompact: (ModelId) -> Unit) {
        root.isFocusableInTouchMode = true
        root.addView(ui.text(activity.getString(R.string.setup_try_dictation), true))
        root.addView(ui.text(activity.getString(R.string.setup_practice_help)))
        val (field, input) = ui.field(activity.getString(R.string.setup_practice_field), "", 2000, multiline = true)
        val session = practice.open().also { practiceSession = it }
        input.privateImeOptions = session.editorOptions
        input.hint = activity.getString(R.string.setup_practice_hint)
        root.addView(field)
        val offer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        root.addView(offer)
        owner.launch {
            val recent = ArrayDeque<DictationTiming>(3)
            session.timings.collect { timing ->
                if (offer.childCount > 0) return@collect
                if (recent.size == 3) recent.removeFirst()
                recent.addLast(timing)
                val voice = settings.voiceConfiguration()
                val current = settings.speechModel(voice) ?: return@collect
                val compact = SetupRecommendationPolicy.suggestCompactAfterPractice(
                    voice, current, settings.speechCatalog, recent.toList(),
                ) ?: return@collect
                offer.addView(ui.text(activity.getString(R.string.setup_practice_compact_detail)).apply {
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                })
                offer.addView(ui.button(activity.getString(R.string.model_get_named, compact.name)) { openCompact(compact.id) })
                offer.addView(ui.button(activity.getString(R.string.setup_practice_keep_model)) { offer.visibility = View.GONE })
                offer.visibility = View.VISIBLE
            }
        }
    }

    fun guide() { root.addView(InputGuidePanel(activity).view) }
    fun about() { root.addView(AboutPanel(activity, ui, owner).view) }

    fun workspace(notice: Int?, controller: (CoroutineScope) -> AgentSetupController, scan: (InvitationKind) -> Unit, confirmStop: (() -> Unit) -> Unit,
                  editPreferences: () -> Unit) {
        root.addView(AgentSetupPanel(activity, owner, ui, controller(owner), scan, notice, confirmStop) {
            owner.dispatch(editPreferences)
        }.view)
    }

    fun agentPreferences(draft: AgentPreferencesDraft) {
        root.addView(AgentReplySettingsPanel(activity, owner, ui, draft) { go(SettingsPage.AGENT) }.view)
    }

    fun voice(settings: VoiceSettings, draft: VoiceSettingsDraft, microphone: () -> MicrophonePermissionPolicy.Action, request: () -> Unit,
              reload: () -> Unit, enableKeyboard: () -> Unit, switchKeyboard: () -> Unit) {
        val status = ui.text("").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val permission = ui.button("", request)
        root.addView(status)
        root.addView(permission)
        refreshMicrophone = {
            val action = microphone()
            val granted = action == MicrophonePermissionPolicy.Action.GRANTED
            val label = if (granted) R.string.setup_microphone_granted else R.string.keyboard_microphone_required
            status.showStatus(activity.getString(label), !granted)
            permission.setText(if (granted) R.string.microphone_app_permissions else microphoneLabel(action))
        }
        refreshMicrophone?.invoke()
        root.addView(VoiceSettingsPanel(activity, ui, settings, owner, draft, saved = { go(SettingsPage.HOME) }, reload = {
            if (owner.isActive) {
                voiceDialog?.dismiss()
                voiceDialog = AlertDialog.Builder(activity).setMessage(R.string.settings_voice_reload_question)
                    .setNegativeButton(R.string.settings_keep_editing, null)
                    .setPositiveButton(R.string.settings_reload) { _, _ -> if (owner.isActive) reload() }.show()
            }
        }).view)
        root.addView(ui.button(activity.getString(R.string.settings_enable_keyboard), enableKeyboard))
        root.addView(ui.button(activity.getString(R.string.settings_switch_keyboard), switchKeyboard))
    }

    private fun microphoneLabel(action: MicrophonePermissionPolicy.Action) =
        if (action == MicrophonePermissionPolicy.Action.APP_PERMISSIONS) R.string.microphone_app_permissions
        else R.string.setup_allow_microphone

    fun modifiers(roles: Map<PresetId, String>) {
        root.addView(ui.text(activity.getString(R.string.modifier_prompts_title), true))
        if (roles.isEmpty()) root.addView(ui.text(activity.getString(R.string.modifier_missing)))
        modifierEntries(roles)
    }

    private fun modifierEntries(roles: Map<PresetId, String>) {
        for ((id, label) in presetLabels.modifiers(roles)) {
            val title = activity.getString(R.string.edit_modifier_prompt, label)
            val summary = activity.getString(R.string.modifier_editor_summary)
            root.addView(ui.button("$title\n$summary") { openPreset(id) })
        }
    }

    fun openPreset(id: PresetId) { if (owner.isActive) presets.open(id) }
    fun actions() = presets.showList { go(SettingsPage.EXAMPLES) }

    fun examples(starters: List<PromptPreset>, create: (PromptPreset) -> Unit) {
        root.addView(ui.text(activity.getString(R.string.settings_action_start), true))
        root.addView(ui.text(activity.getString(R.string.settings_action_templates_help)))
        for (template in starters) {
            val summary = activity.getString(PresetPresentation.behavior(template))
            root.addView(ui.button("${presetLabels.name(template)}\n$summary") { create(template) })
        }
    }

    fun editor(draft: PresetDraftSession, starters: List<PromptPreset>, modifierIds: Set<PresetId>,
               preferences: ActionPreferences, duplicate: (PromptPreset) -> Unit) {
        root.addView(PresetSetupPanel(activity, ui, owner, starters, modifierIds, preferences,
            draft, advanced = { go(SettingsPage.ADVANCED) }, saved = { go(SettingsPage.ACTIONS) },
            changed = { if (owner.isActive) refresh() }).view)
        root.addView(ui.button(activity.getString(R.string.settings_action_duplicate)) { draft.draft?.let(duplicate) })
        root.addView(ui.button(activity.getString(R.string.settings_action_reload)) { presets.confirmReload(draft) })
    }

    fun advanced(draft: PresetDraftSession, selected: Int, schema: ParameterSchemaEditor, select: (Int) -> Unit) {
        val panel = ParameterEditorPanel(activity, ui, draft, selected, schema) {
            if (owner.isActive) select(it)
        }
        parameters = panel
        root.addView(panel.view)
    }

    fun models(groups: List<ModelGroup>, storedBytes: suspend () -> Long, status: LocalRuntimeControl,
               open: (ModelId) -> Unit) {
        overview.models(root, groups, storedBytes, owner, open)
        overview.runtimeStatus(root, owner, status)
    }

    fun model(models: LocalModelManagement, status: LocalRuntimeControl, group: ModelGroup, id: ModelId?,
              entry: ModelEntry, done: suspend (LocalModelDescriptor) -> Unit,
              select: (ModelId) -> Unit, pick: (ModelId) -> Unit) {
        val panel = ModelSetupPanel(activity, ui, owner, models, status, group, id, entry, done,
            { if (owner.isActive) select(it) }, { if (owner.isActive) pick(it) })
        model = panel
        root.addView(panel.view)
        overview.runtimeStatus(root, owner, status)
    }

    fun importModel(id: ModelId, source: () -> ModelImportSource) = model?.import(id, source) == true
    fun start() { model?.refreshForeground() }
    fun resume() {
        setup?.refresh()
        refreshMicrophone?.invoke()
    }
    fun focus() { setup?.selectionChanged() }
    fun stop() { model?.cancelForeground() }

    override fun close() {
        practiceSession?.close()
        owner.cancel()
        stop()
        voiceDialog?.dismiss()
        parameters?.close()
        setup?.close()
        presets.close()
    }
}

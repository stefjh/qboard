package org.example.qvackeyboard.settings

import org.example.qvackeyboard.keyboard.KeyboardSettingsPage
import org.example.qvackeyboard.keyboard.ReadinessFix
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.Toast
import kotlinx.coroutines.*
import org.example.qvackeyboard.R
import org.example.qvackeyboard.presentation.PresetLabels
import org.example.qvackeyboard.pairing.InvitationKind
import org.example.qvackeyboard.wiring.ScannedInvitation
import org.example.qvackeyboard.wiring.QBoardApplication
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.settings.panels.SettingsWidgets
import org.example.qvackeyboard.settings.panels.modelGroups
import org.example.qvackeyboard.settings.state.AgentPreferencesDraft
import org.example.qvackeyboard.settings.state.MicrophonePermissionPolicy
import org.example.qvackeyboard.settings.state.ModelEntry
import org.example.qvackeyboard.settings.state.VoiceSettingsDraft
import org.example.qvackeyboard.settings.pages.SettingsPageView
import org.example.qvackeyboard.settings.pages.VoiceSetupInputs
import org.example.qvackeyboard.settings.state.SettingsPage as Page
import org.example.qvackeyboard.workflows.*
import java.util.UUID

/** Entry point for launcher, Android input-method settings, and keyboard repair actions. */
class SettingsActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, _ ->
        android.util.Log.e("QBoardSettings", "SETTINGS_OPERATION_FAILED")
        runOnUiThread { message(getString(R.string.settings_operation_failed)) }
    })
    private var pageView: SettingsPageView? = null
    private var preferenceLoad: Job? = null
    private var preferenceLoadFailed = false
    private val foreground = SettingsForegroundPolicy()
    private var navigationDialog: AlertDialog? = null
    private lateinit var state: SettingsState
    private lateinit var controller: SettingsController
    private lateinit var ui: SettingsWidgets
    private val app get() = application as QBoardApplication
    private val presetLabels by lazy { PresetLabels(this) { app.starterPresets } }
    private val modelPicker = ModelDocumentPicker<Uri>()
    private val scan by lazy { SettingsWorkspaceScan(this, app.workspace.invitationScanner) }
    private var backCallback: android.window.OnBackInvokedCallback? = null
    companion object {
        private const val IMPORT_MODEL = 42
        private const val MICROPHONE_PERMISSION = 1
        const val EXTRA_PRESET_ID = "qboard.preset-id"
        const val EXTRA_DOWNLOAD_MODEL_ID = "qboard.download-model-id"
        const val EXTRA_EDIT_MODIFIERS = "qboard.edit-modifiers"
        const val EXTRA_REPAIR_PAGE = "qboard.repair-page"
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        ui = SettingsWidgets(this)
        state = lastNonConfigurationInstance as? SettingsState ?: SettingsState(PresetDraftSession(app.presets))
        state.microphoneDenialObserved = state.microphoneDenialObserved || savedInstanceState?.getBoolean("microphone-denial-observed") == true
        controller = SettingsController(state, app.modelSettings, ::getString)
        val pendingKind = savedInstanceState?.getInt("workspace-pairing-request")?.let(::invitationForRequest)
            ?: InvitationKind.ACCOUNT_DEVICE.takeIf { savedInstanceState?.getBoolean("account-device-review") == true }
        scan.restore(savedInstanceState?.getBoolean("workspace-scan-pending") == true,
            pendingKind.takeIf { app.workspacePairing.current == null })
        if (scan.pending || pendingKind != null) state.page = Page.AGENT
        savedInstanceState?.getString("pending-model-id")?.let { modelPicker.request(ModelId(it)) }
        modelPicker.requestedModel?.takeUnless { scan.pending }?.let { id ->
            state.page = Page.MODEL
            state.model = id
            state.modelEntry = ModelEntry.entries.firstOrNull { it.name == savedInstanceState?.getString("pending-model-entry") }
                ?: ModelEntry.LIBRARY
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            backCallback = android.window.OnBackInvokedCallback { back() }.also {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
            }
        }
        render()
        if (lastNonConfigurationInstance == null && savedInstanceState?.getBoolean("unsaved-settings-draft") == true)
            message(getString(R.string.settings_draft_lost))
    }
    override fun onRetainNonConfigurationInstance(): Any = state
    // Native dispatcher is registered on API 33+. This override serves API 29–32;
    // GestureBackNavigation only recognizes the AndroidX wrapper, not that versioned registration.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Legacy API 29–32 dispatch; newer releases use OnBackInvokedCallback")
    override fun onBackPressed() = back()
    private fun message(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()

    private fun navigate(page: Page, replaceDraft: Boolean = false, stillCurrent: () -> Boolean = { true }, action: () -> Unit = {}) {
        val origin = pageView
        val navigation = controller.navigation(page, replaceDraft) { pageView === origin && stillCurrent() } ?: return
        fun proceed() { if (navigation.proceed(action)) render() }
        when (navigation.decision) {
            SettingsNavigationPolicy.Decision.FINISH_SCHEMA -> {
                message(getString(R.string.parameter_schema_finish_before_leaving))
                return
            }
            SettingsNavigationPolicy.Decision.BUSY -> { message(getString(R.string.settings_save_running)); return }
            SettingsNavigationPolicy.Decision.PROCEED -> { proceed(); return }
            SettingsNavigationPolicy.Decision.CONFIRM -> Unit
        }
        navigationDialog?.dismiss()
        navigationDialog = AlertDialog.Builder(this).setTitle(R.string.settings_unsaved_title)
            .setMessage(R.string.settings_unsaved_question)
            .setNegativeButton(R.string.settings_keep_editing, null)
            .setNeutralButton(R.string.settings_discard) { _, _ -> proceed() }
            .setPositiveButton(R.string.settings_save) { _, _ -> scope.launch {
                if (!navigation.isCurrent()) return@launch
                val problem = navigation.save()
                if (!navigation.isCurrent()) return@launch
                if (problem == null) proceed() else message(problem)
            } }.show()
    }
    private fun back() {
        when (state.page) {
            Page.HOME -> finish()
            Page.EDITOR -> navigate(Page.ACTIONS)
            Page.ADVANCED -> navigate(Page.EDITOR)
            Page.EXAMPLES -> navigate(Page.ACTIONS)
            Page.MODEL -> navigate(if (state.modelEntry == ModelEntry.SETUP) Page.HOME else Page.MODELS)
            Page.AGENT_PREFERENCES -> navigate(Page.AGENT)
            else -> navigate(Page.HOME)
        }
    }
    private fun bindPresets(root: LinearLayout, widgets: SettingsWidgets, owner: CoroutineScope) =
        SettingsPresetActions(root, widgets, owner, app.presets, presetLabels, ::render, ::message) { preset, stillCurrent ->
            navigate(Page.EDITOR, replaceDraft = true, stillCurrent = stillCurrent) {
                check(state.draft.begin(preset)) { "Draft busy" }
            }
        }

    private fun render() {
        if (!foreground.renderNow()) return
        if (!app.preferencesLoaded) {
            foreground.deferRender()
            if (preferenceLoadFailed) showPreferenceLoading(true) else loadPreferences()
            return
        }
        closePage()
        val page = SettingsPageView(this, scope, presetLabels, { navigate(it) }, ::render, ::bindPresets)
        pageView = page
        if (state.page != Page.HOME) page.backButton(::back)
        when (state.page) {
            Page.HOME -> {
                val setup = VoiceSetupInputs(app.imeComponent, app.modelSettings,
                    app.setupPreferences, app.readiness::checkSpeechReadiness, app::voiceSetupAdvice)
                val returnLabel = if (intent.action == Intent.ACTION_MAIN) android.R.string.ok else R.string.model_return_to_keyboard
                page.home(returnLabel, app.workspacePairing.current != null, setup,
                    { app.modelSettings.voiceConfiguration().language }, app.modifierRoles,
                    ::microphonePermissionAction, ::microphonePermission, ::repair)
            }
            Page.PRACTICE -> page.practice(app.modelSettings, app.practiceDictation) {
                openModel(it, ModelEntry.SETUP)
            }
            Page.GUIDE -> page.guide()
            Page.AGENT -> {
                val notice = scan.takeNotice()
                page.workspace(notice, { owner ->
                    workspaceSetupController(owner, app.agentSettings, app.workspaceAccess, app::disconnectWorkspace,
                        app.workspacePairing.current, ApprovalName(getString(R.string.agent_name)), notice != null)
                }, ::scanWorkspace, ::confirmStopPairing) {
                    app.agentSettings.approved()?.let { approved ->
                        navigate(Page.AGENT_PREFERENCES) { state.agentPreferences = AgentPreferencesDraft(approved, app.agentSettings) }
                    }
                }
            }
            Page.AGENT_PREFERENCES -> state.agentPreferences?.let(page::agentPreferences)
            Page.ABOUT -> page.about()
            Page.MODIFIERS -> page.modifiers(app.modifierRoles)
            Page.VOICE -> {
                val draft = state.voice ?: loadVoiceDraft().also { state.voice = it }
                page.voice(app.modelSettings, draft, ::microphonePermissionAction, ::microphonePermission,
                    reload = { state.voice = loadVoiceDraft(); render() },
                    enableKeyboard = { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                    switchKeyboard = { getSystemService(InputMethodManager::class.java).showInputMethodPicker() })
            }
            Page.ACTIONS -> page.actions()
            Page.EXAMPLES -> page.examples(app.starterPresets) { template ->
                state.draft.create(template, PresetId(UUID.randomUUID().toString()))
                navigate(Page.EDITOR)
            }
            Page.EDITOR, Page.ADVANCED -> {
                if (state.draft.draft == null) { state.page = Page.ACTIONS; render(); return }
                if (state.page == Page.EDITOR) page.editor(state.draft, app.starterPresets, app.modifierRoles.keys, app.actionPreferences) { preset ->
                    state.draft.create(preset, PresetId(UUID.randomUUID().toString()))
                    render()
                } else page.advanced(state.draft, state.parameter, state.schema) { selected ->
                    state.parameter = selected
                    render()
                }
            }
            Page.MODELS -> {
                val local = app.localRuntime
                page.models(modelGroups(app.modelSettings), local.models::storedBytes, local.status) { openModel(it) }
            }
            Page.MODEL -> {
                val group = modelGroups(app.modelSettings).singleOrNull { it.catalog.any { model -> model.id == state.model } }
                if (group == null) { state.page = Page.MODELS; render(); return }
                page.model(app.localRuntime.models, app.localRuntime.status, group, state.model, state.modelEntry, ::modelSetupDone, { state.model = it }, ::pickModelDocument)
            }
        }
        if (pageView !== page) return
        setContentView(page.view)
        if (state.initialRoutePending) { state.initialRoutePending = false; route(intent) }
        consumeImportResult()
    }

    /** No configuration reads or intent routing occur before the confirmed preference snapshot is loaded. */
    private fun loadPreferences() {
        if (!foreground.started) { foreground.deferRender(); return }
        if (preferenceLoad?.isActive == true) return
        preferenceLoadFailed = false
        showPreferenceLoading(false)
        preferenceLoad = scope.launch {
            try { app.loadPreferences(); ensureActive() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { preferenceLoadFailed = true; render(); return@launch }
            // An intervening foreground intent may already have rendered the
            // newly published snapshot. Do not cancel its freshly started import.
            if (!foreground.canConsume(app.preferencesLoaded)) render()
        }
    }
    private fun showPreferenceLoading(failed: Boolean) {
        if (!foreground.started) { foreground.deferRender(); return }
        setContentView(ui.column().apply {
            val gap = (16 * resources.displayMetrics.density).toInt()
            setPadding(gap, gap, gap, gap)
            addView(ui.text(getString(if (failed) R.string.settings_load_failed else R.string.settings_loading)))
            if (failed) addView(ui.button(getString(R.string.keyboard_retry)) { loadPreferences() })
        })
    }

    private fun microphonePermissionAction() = MicrophonePermissionPolicy.action(
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO), state.microphoneDenialObserved)

    private fun openAppPermissions() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    /** Recovery remains an explicit user choice, including when Android no longer shows its prompt. */
    private fun microphonePermission() {
        fun request() = requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE_PERMISSION)
        when (microphonePermissionAction()) {
            MicrophonePermissionPolicy.Action.GRANTED, MicrophonePermissionPolicy.Action.APP_PERMISSIONS -> openAppPermissions()
            MicrophonePermissionPolicy.Action.REQUEST -> request()
            MicrophonePermissionPolicy.Action.EXPLAIN -> {
                val origin = pageView ?: return
                navigationDialog?.dismiss()
                navigationDialog = AlertDialog.Builder(this)
                    .setTitle(R.string.microphone_permission).setMessage(R.string.microphone_rationale)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setNeutralButton(R.string.microphone_app_permissions) { _, _ -> if (pageView === origin) openAppPermissions() }
                    .setPositiveButton(R.string.setup_allow_microphone) { _, _ -> if (pageView === origin) request() }.show()
            }
        }
    }
    private fun loadVoiceDraft(): VoiceSettingsDraft {
        return try {
            val configuration = app.modelSettings.voiceConfiguration()
            val language = configuration.language
            require(language == null || app.modelSettings.speechCatalog.any { language.languageTag in it.languages })
            VoiceSettingsDraft(configuration)
        }
        catch (_: Exception) {
            message(getString(R.string.settings_voice_repair))
            VoiceSettingsDraft(VoiceConfiguration(null, SpeechModelPolicy.default), true)
        }
    }
    private fun repair(fix: ReadinessFix) {
        when (fix) {
            ReadinessFix.Retry -> render()
            is ReadinessFix.Model -> openModel(fix.model.id, ModelEntry.SETUP)
            is ReadinessFix.Settings -> openRepairPage(fix.page)
        }
    }

    private suspend fun modelSetupDone(model: LocalModelDescriptor) {
        if (state.modelEntry == ModelEntry.KEYBOARD) { finish(); return }
        SetupFeature.entries.singleOrNull { it.capability == model.capability }?.let { app.setupPreferences.finishOffer(it) }
        currentCoroutineContext().ensureActive()
        navigate(Page.HOME)
    }

    private fun pickModelDocument(id: ModelId) {
        modelPicker.request(id)
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }, IMPORT_MODEL)
    }

    private fun confirmStopPairing(stop: () -> Unit) {
        val origin = pageView ?: return
        navigationDialog?.dismiss()
        navigationDialog = AlertDialog.Builder(this).setTitle(R.string.agent_device_stop_question)
            .setNegativeButton(R.string.agent_device_keep_waiting, null)
            .setPositiveButton(R.string.agent_device_stop) { _, _ -> if (pageView === origin) stop() }.show()
    }

    private fun closePage() {
        val previous = pageView
        pageView = null
        navigationDialog?.dismiss()
        navigationDialog = null
        previous?.close()
    }

    private fun openPreset(id: PresetId) {
        // Reopening the action already being edited means keep its draft, not fetch
        // an old revision and offer to discard/re-save the same configuration.
        if (state.page in listOf(Page.EDITOR, Page.ADVANCED) && state.draft.draft?.id == id) navigate(Page.EDITOR)
        else pageView?.openPreset(id)
    }

    private fun route(request: Intent) {
        if (!foreground.canConsume(app.preferencesLoaded)) {
            state.initialRoutePending = true
            foreground.deferRender()
            return
        }
        request.getStringExtra(EXTRA_REPAIR_PAGE)?.let { value ->
            request.removeExtra(EXTRA_REPAIR_PAGE)
            KeyboardSettingsPage.entries.firstOrNull { it.name == value }?.let(::openRepairPage)
            return
        }
        request.getStringExtra(EXTRA_PRESET_ID)?.let { value ->
            request.removeExtra(EXTRA_PRESET_ID)
            openPreset(PresetId(value))
        }
        if (request.getBooleanExtra(EXTRA_EDIT_MODIFIERS, false)) {
            request.removeExtra(EXTRA_EDIT_MODIFIERS)
            val roles = app.modifierRoles.keys.toList()
            if (roles.size == 1) openPreset(roles.single()) else navigate(Page.MODIFIERS)
        }
        request.getStringExtra(EXTRA_DOWNLOAD_MODEL_ID)?.let { value ->
            request.removeExtra(EXTRA_DOWNLOAD_MODEL_ID)
            val id = ModelId(value)
            if (modelGroups(app.modelSettings).any { group -> group.catalog.any { it.id == id } })
                openModel(id, ModelEntry.KEYBOARD)
            else message(getString(R.string.settings_requested_model_unavailable))
        }
    }
    private fun openRepairPage(page: KeyboardSettingsPage) {
        when (page) {
            KeyboardSettingsPage.VOICE -> navigate(Page.VOICE)
            KeyboardSettingsPage.TEXT -> navigate(Page.MODELS)
            KeyboardSettingsPage.AGENT -> navigate(Page.AGENT)
            KeyboardSettingsPage.MODELS -> navigate(Page.MODELS)
        }
    }
    private fun openModel(id: ModelId, entry: ModelEntry = ModelEntry.LIBRARY) {
        navigate(Page.MODEL) { state.model = id; state.modelEntry = entry }
    }
    private fun scanWorkspace(kind: InvitationKind) {
        if (state.page != Page.AGENT) return
        navigationDialog?.dismiss()
        val origin = pageView ?: return
        navigationDialog = scan.confirm(kind, { pageView === origin }, ::render)
    }
    private fun startPairing(invitation: ScannedInvitation): Boolean {
        val started = app.workspacePairing.start(invitation)
        if (started && invitation.kind == InvitationKind.ACCOUNT_DEVICE) message(getString(R.string.agent_device_scanned))
        return started
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        if (foreground.canConsume(app.preferencesLoaded)) route(intent)
        else { state.initialRoutePending = true; render() }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("workspace-scan-pending", scan.pending)
        if (state.page == Page.AGENT) app.workspacePairing.current?.let {
            outState.putInt("workspace-pairing-request", it.kind.requestCode)
        }
        outState.putBoolean("unsaved-settings-draft",
            state.draft.dirty || state.schema.hasUnappliedChanges || state.voice?.dirty == true || state.agentPreferences?.dirty == true)
        outState.putBoolean("microphone-denial-observed", state.microphoneDenialObserved)
        modelPicker.requestedModel?.let {
            outState.putString("pending-model-id", it.value)
            outState.putString("pending-model-entry", state.modelEntry.name)
        }
        super.onSaveInstanceState(outState)
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val enrollmentPage = state.page == Page.AGENT
        if (scan.receive(requestCode, resultCode, data, enrollmentPage, ::startPairing)) {
            if (enrollmentPage) render()
            return
        }
        if (requestCode != IMPORT_MODEL) return
        modelPicker.returned(resultCode == RESULT_OK, data?.data)
        if (resultCode == RESULT_OK) render()
    }

    private fun consumeImportResult() {
        if (!foreground.canConsume(app.preferencesLoaded)) return
        val delivered = modelPicker.deliver { model, uri ->
            pageView?.importModel(model) {
                org.example.qvackeyboard.platform.AndroidModelImportSource(app.contentResolver, uri)
            } == true
        }
        if (!delivered) importUnavailable()
    }

    private fun importUnavailable() =
        message(getString(R.string.settings_import_resume_failed))

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MICROPHONE_PERMISSION) {
            val index = permissions.indexOf(Manifest.permission.RECORD_AUDIO)
            if (index >= 0 && grantResults.getOrNull(index) == PackageManager.PERMISSION_DENIED) state.microphoneDenialObserved = true
        }
        render()
    }
    override fun onStart() {
        super.onStart()
        if (foreground.start()) render()
        else { pageView?.start(); consumeImportResult() }
    }
    override fun onResume() { super.onResume(); pageView?.resume() }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) pageView?.focus()
    }
    override fun onStop() { foreground.stop(); pageView?.stop(); super.onStop() }
    override fun onDestroy() {
        closePage()
        if (::controller.isInitialized) controller.close()
        if (modelPicker.discardResult()) importUnavailable()
        scope.cancel()
        if (android.os.Build.VERSION.SDK_INT >= 33) backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        super.onDestroy()
    }
}

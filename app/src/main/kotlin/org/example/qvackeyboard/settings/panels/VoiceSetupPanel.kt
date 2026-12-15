package org.example.qvackeyboard.settings.panels

import org.example.qvackeyboard.core.LocalModelDescriptor
import org.example.qvackeyboard.keyboard.KeyboardSettingsPage
import org.example.qvackeyboard.keyboard.ReadinessFix
import org.example.qvackeyboard.keyboard.ReadinessIssue
import org.example.qvackeyboard.keyboard.SpeechReadiness
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.inputmethod.InputMethodManager
import kotlinx.coroutines.*
import org.example.qvackeyboard.R
import org.example.qvackeyboard.presentation.languageLabel
import org.example.qvackeyboard.settings.state.VoiceSetupAssessment
import org.example.qvackeyboard.settings.state.VoiceSetupDeviceAdvice
import org.example.qvackeyboard.workflows.*

internal enum class VoiceSetupStep {
    ENABLE, MICROPHONE, LANGUAGE, MODEL, TRANSLATION, WRITING, SELECT, READY;

    companion object {
        fun current(enabled: Boolean, microphone: Boolean, progress: SetupProgress, modelIssue: ReadinessIssue?,
                    selected: Boolean) = when {
            !enabled -> ENABLE
            !microphone -> MICROPHONE
            !progress.languageChosen -> LANGUAGE
            modelIssue != null -> MODEL
            !progress.translationAnswered -> TRANSLATION
            !progress.writingAnswered -> WRITING
            !selected -> SELECT
            else -> READY
        }
    }
}

/** A question only navigates to model management. Download consent and file checks belong there. */
internal class VoiceSetupPanel(
    private val activity: Activity, ui: SettingsWidgets, private val owner: CoroutineScope,
    private val ime: ComponentName, private val settings: ModelSettings, private val preferences: SetupPreferences,
    private val checkSpeech: suspend () -> SpeechReadiness,
    private val deviceAdvice: suspend (SpeechReadiness) -> VoiceSetupDeviceAdvice,
    private val permissionLabel: () -> Int, private val requestPermission: () -> Unit,
    private val repair: (ReadinessFix) -> Unit, private val practice: () -> Unit,
) {
    val view = ui.column().apply {
        val inset = resources.getDimensionPixelSize(R.dimen.setup_inset)
        setPadding(inset, inset, inset, inset)
        setBackgroundColor(activity.getColor(R.color.keyboard_surface))
    }
    private val title = ui.text("", true).apply { isAccessibilityHeading = true }
    private val detail = ui.text("").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val highlight = SetupHighlight()
    private val button = ui.button("") {}
    private val skip = ui.button(text(R.string.setup_skip)) {}
    private val manager = activity.getSystemService(InputMethodManager::class.java)
    private var enabled = false
    private var microphone = false
    private var assessment = VoiceSetupAssessment()
    private var check: Job? = null
    private var saving = false
    private var languageDialog: AlertDialog? = null

    init {
        listOf(title, detail, button, skip).forEach(view::addView)
    }

    fun close() { languageDialog?.dismiss(); languageDialog = null }

    fun refresh() {
        if (saving) return
        check?.cancel()
        enabled = manager.enabledInputMethodList.any { it.component == ime }
        microphone = activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        assessment = VoiceSetupAssessment()
        val progress = try { preferences.setupProgress() } catch (_: Exception) {
            storageError()
            return
        }
        render(progress)
        if (enabled && microphone && progress.languageChosen) check = owner.launch {
            val speech = checkSpeech()
            ensureActive()
            val ready = VoiceSetupAssessment(speech.issue)
            assessment = ready
            render(progress)

            val withAdvice = ready.withDeviceAdvice { deviceAdvice(speech) }
            ensureActive()
            if (withAdvice != ready) {
                assessment = withAdvice
                render(progress)
            }
        }
    }

    // The system IME picker may only take window focus, without pausing this activity.
    fun selectionChanged() {
        if (!saving && enabled && microphone && assessment.issue == null) {
            val progress = try { preferences.setupProgress() } catch (_: Exception) { storageError(); return }
            if (progress.translationAnswered && progress.writingAnswered) render(progress)
        }
    }

    private fun text(id: Int, vararg args: Any) = activity.getString(id, *args)

    private fun show(titleId: Int, body: String, error: Boolean, label: String? = null, action: () -> Unit = {}) {
        title.setText(titleId)
        detail.showStatus(body, error)
        skip.visibility = View.GONE
        button.visibility = if (label == null) View.GONE else View.VISIBLE
        button.isEnabled = !saving
        highlight.show(if (label == null || saving) null else button)
        button.text = label
        button.setOnClickListener { if (owner.isActive) action() }
    }

    private fun render(progress: SetupProgress) {
        val selected = if (Build.VERSION.SDK_INT >= 34) manager.currentInputMethodInfo?.component == ime
            else Settings.Secure.getString(activity.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.let(ComponentName::unflattenFromString) == ime
        val problem = assessment.issue
        when (VoiceSetupStep.current(enabled, microphone, progress, problem, selected)) {
            VoiceSetupStep.ENABLE -> show(R.string.setup_step_enable, text(R.string.setup_enable_detail), false,
                text(R.string.setup_enable)) { activity.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
            VoiceSetupStep.MICROPHONE -> show(R.string.setup_step_microphone, text(R.string.setup_microphone_detail), false,
                text(permissionLabel()), requestPermission)
            VoiceSetupStep.LANGUAGE -> show(R.string.setup_step_language, text(R.string.setup_language_detail), false,
                text(R.string.setup_choose_language), ::chooseLanguage)
            VoiceSetupStep.MODEL -> {
                val missing = requireNotNull(problem)
                when (val fix = missing.fix) {
                    ReadinessFix.Retry -> show(R.string.setup_step_model, text(missing.message), true, text(R.string.keyboard_retry), ::refresh)
                    is ReadinessFix.Model -> {
                        val advice = assessment.device.compactSpeech
                        val body = if (missing.installation == ModelInstallation.MISSING)
                            text(R.string.setup_model_detail, fix.model.name) else text(missing.message)
                        val reason = advice?.let { text(when (it.reason) {
                            CompactSpeechReason.LIMITED_MEMORY -> R.string.setup_compact_reason_memory
                            CompactSpeechReason.PROCESSOR_PROFILE -> R.string.setup_compact_reason_processor
                        }) }
                        show(R.string.setup_step_model, listOfNotNull(body, reason).joinToString("\n\n"),
                            missing.installation != ModelInstallation.MISSING, text(R.string.model_get_named, fix.model.name)) { repair(fix) }
                        if (advice != null) offerCompactSpeech(advice.model)
                    }
                    is ReadinessFix.Settings -> show(R.string.setup_step_model, text(missing.message), missing.blocking,
                        text(fix.page.button)) { repair(fix) }
                    null -> show(R.string.setup_step_model, text(missing.message), missing.blocking)
                }
            }
            VoiceSetupStep.TRANSLATION -> offer(SetupFeature.TRANSLATION)
            VoiceSetupStep.WRITING -> offer(SetupFeature.WRITING)
            VoiceSetupStep.SELECT -> show(R.string.setup_step_select, text(R.string.setup_select_detail), false,
                text(R.string.setup_choose_keyboard)) { manager.showInputMethodPicker() }
            VoiceSetupStep.READY -> show(R.string.setup_ready, text(R.string.setup_ready_detail), false,
                text(R.string.setup_try_dictation), practice)
        }
    }

    private fun offerCompactSpeech(alternative: LocalModelDescriptor) {
        skip.visibility = View.VISIBLE
        skip.isEnabled = !saving
        val size = android.text.format.Formatter.formatShortFileSize(activity, alternative.bytes)
        skip.text = text(R.string.setup_recommend_compact, alternative.name, size)
        highlight.show(skip)
        skip.setOnClickListener {
            if (owner.isActive) repair(ReadinessFix.Model(alternative))
        }
    }

    private fun chooseLanguage() {
        val languages = dictationLanguages(settings)
        val current = try { settings.voiceConfiguration() } catch (_: Exception) {
            repair(ReadinessFix.Settings(KeyboardSettingsPage.VOICE))
            return
        }
        val labels = languages.map { languageLabel(activity, it.languageTag) }.toTypedArray()
        languageDialog = AlertDialog.Builder(activity).setTitle(R.string.transcription_language)
            .setSingleChoiceItems(labels, languages.indexOf(current.language)) { dialog, index ->
                dialog.dismiss()
                save { settings.saveVoiceSettings(current.copy(language = languages[index])) }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun offer(feature: SetupFeature) {
        val translation = feature == SetupFeature.TRANSLATION
        val heading = if (translation) R.string.setup_step_translation else R.string.setup_step_writing
        val model = try {
            if (translation) settings.translationCatalog.firstOrNull() else settings.selectedTextModel()
        } catch (_: Exception) { null }
        if (model == null) {
            show(heading, text(R.string.setup_optional_unavailable), true, text(R.string.keyboard_fix_models)) {
                repair(ReadinessFix.Settings(KeyboardSettingsPage.MODELS))
            }
        } else {
            val body = if (translation) R.string.setup_translation_detail else R.string.setup_writing_detail
            show(heading, text(body, model.name, model.bytes / 1_000_000), false,
                text(if (translation) R.string.setup_yes_translate else R.string.setup_yes_write)) {
                repair(ReadinessFix.Model(model))
            }
        }
        skip.visibility = View.VISIBLE
        skip.isEnabled = !saving
        val recommendSkip = !translation && assessment.device.deferWriting
        if (recommendSkip || model == null) highlight.show(skip)
        skip.text = text(if (recommendSkip)
            R.string.setup_recommend_skip_writing else R.string.setup_skip)
        skip.setOnClickListener { save { preferences.finishOffer(feature) } }
    }

    private fun save(write: suspend () -> Unit) {
        if (saving) return
        saving = true
        highlight.show(null)
        button.isEnabled = false
        skip.isEnabled = false
        owner.launch {
            try { write() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { saving = false; storageError(); return@launch }
            saving = false
            refresh()
        }
    }

    private fun storageError() = show(R.string.setup_preferences_title, text(R.string.setup_preferences_failed), true,
        text(R.string.keyboard_retry), ::refresh)
}

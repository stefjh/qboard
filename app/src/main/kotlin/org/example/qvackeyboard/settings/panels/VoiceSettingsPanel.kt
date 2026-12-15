package org.example.qvackeyboard.settings.panels

import org.example.qvackeyboard.keyboard.previewSpeechModel
import android.content.Context
import kotlinx.coroutines.*
import org.example.qvackeyboard.R
import org.example.qvackeyboard.presentation.languageLabel
import org.example.qvackeyboard.settings.state.VoiceSettingsDraft
import org.example.qvackeyboard.workflows.*
import org.example.qvackeyboard.core.*

internal fun dictationLanguages(settings: VoiceSettings): List<LanguagePreference.Explicit> =
    settings.speechCatalog.flatMap { it.languages }.distinct().sorted().map { LanguagePreference.Explicit(it) }

/** Language/policy save is one preference transaction; acquisition remains independent. */
internal class VoiceSettingsPanel(context: Context, ui: SettingsWidgets, settings: VoiceSettings, owner: CoroutineScope,
    draft: VoiceSettingsDraft, saved: () -> Unit, reload: () -> Unit) {
    val view = ui.column()
    init {
        val languages = dictationLanguages(settings)
        val status = ui.text("")
        val save = ui.button(context.getString(R.string.settings_voice_save)) { }
        fun refresh() {
            val config = draft.current
            val preview = previewSpeechModel(settings, config)
            val model = (preview as? Outcome.Success)?.value
            val message = when {
                draft.uncertain -> context.getString(R.string.settings_voice_save_interrupted)
                config.language == null -> context.getString(R.string.keyboard_spoken_language_required)
                preview is Outcome.Failed -> context.getString(R.string.settings_voice_model_needs_repair)
                model == null -> context.getString(R.string.settings_voice_model_unavailable)
                else -> context.getString(R.string.settings_voice_model_summary, model.name)
            }
            status.showStatus(message, draft.uncertain || model == null)
            SettingsWidgets.enabled(view, !draft.busy.value)
            save.isEnabled = model != null && !draft.busy.value && !draft.uncertain
        }
        save.setOnClickListener {
            owner.launch {
                val result = draft.save(settings::saveVoiceSettings)
                if (result is Outcome.Success) saved() else refresh()
            }
        }
        view.addView(ui.text(context.getString(R.string.settings_voice_languages), true))
        val languageLabels = listOf(context.getString(R.string.setup_choose_language)) +
            languages.map { languageLabel(context, it.languageTag) }
        view.addView(ui.choices(context.getString(R.string.transcription_language), languageLabels,
            languages.indexOf(draft.current.language) + 1) { index ->
            draft.update { it.copy(language = languages.getOrNull(index - 1)) }; refresh()
        })
        view.addView(ui.text(context.getString(R.string.speech_source_hint_help)))
        val policies = SpeechModelPolicy.entries
        val policyLabels = policies.map {
            context.getString(when (it) {
                SpeechModelPolicy.COMPACT -> R.string.settings_voice_policy_compact
                SpeechModelPolicy.GENERAL -> R.string.settings_voice_policy_recommended
                SpeechModelPolicy.MANUAL -> R.string.settings_voice_policy_manual
            })
        }
        view.addView(ui.choices(context.getString(R.string.settings_voice_model_preference), policyLabels, policies.indexOf(draft.current.policy)) {
            draft.update { current -> current.copy(policy = policies[it]) }; refresh()
        })
        view.addView(ui.text(context.getString(R.string.settings_voice_specific_model_help)))
        view.addView(status); view.addView(save)
        view.addView(ui.button(context.getString(R.string.settings_voice_reload), reload)); refresh()
        owner.launch { draft.busy.collect { refresh() } }
    }
}

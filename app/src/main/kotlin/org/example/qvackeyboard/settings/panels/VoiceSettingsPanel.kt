package org.example.qvackeyboard.settings.panels

import org.example.qvackeyboard.keyboard.previewSpeechModel
import android.content.Context
import kotlinx.coroutines.*
import org.example.qvackeyboard.R
import org.example.qvackeyboard.settings.state.VoiceSettingsDraft
import org.example.qvackeyboard.workflows.*
import org.example.qvackeyboard.core.*

internal fun dictationLanguages(settings: VoiceSettings): List<LanguagePreference.Explicit> =
    settings.speechCatalog.flatMap { it.languages }.distinct().sorted().map { LanguagePreference.Explicit(it) }

internal fun languageLabel(language: LanguagePreference.Explicit): String =
    java.util.Locale.forLanguageTag(language.languageTag).displayName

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
            val message = if (draft.uncertain) "Save interrupted or failed. Reload saved settings before trying again."
                else if (config.language == null) context.getString(R.string.keyboard_spoken_language_required)
                else if (preview is Outcome.Failed) "Saved model choice needs repair. Choose a model in Models & storage or review another model preference."
                else if (model == null) "No compatible transcription model for this language."
                else "Speech model: ${model.name}. This is declared language support, not a quality benchmark."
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
        view.addView(ui.choices(context.getString(R.string.transcription_language), listOf(context.getString(R.string.setup_choose_language)) + languages.map(::languageLabel),
            languages.indexOf(draft.current.language) + 1) { index ->
            draft.update { it.copy(language = languages.getOrNull(index - 1)) }; refresh()
        })
        view.addView(ui.text(context.getString(R.string.speech_source_hint_help)))
        val policies = SpeechModelPolicy.entries
        view.addView(ui.choices(context.getString(R.string.settings_voice_model_preference), policies.map { when (it) { SpeechModelPolicy.COMPACT -> "Smaller compatible download"; SpeechModelPolicy.GENERAL -> "Recommended compatible model"; SpeechModelPolicy.MANUAL -> "My selected model" } }, policies.indexOf(draft.current.policy)) {
            draft.update { current -> current.copy(policy = policies[it]) }; refresh()
        })
        view.addView(ui.text(context.getString(R.string.settings_voice_specific_model_help)))
        view.addView(status); view.addView(save)
        view.addView(ui.button(context.getString(R.string.settings_voice_reload), reload)); refresh()
        owner.launch { draft.busy.collect { refresh() } }
    }
}

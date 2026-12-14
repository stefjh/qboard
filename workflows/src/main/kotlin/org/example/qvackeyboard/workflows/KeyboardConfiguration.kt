package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*

data class VoiceConfiguration(val language: LanguagePreference.Explicit?, val policy: SpeechModelPolicy)

/** Saved choices only. Implementations preserve the existing storage identity and confirm writes. */
interface ModelPreferences {
    fun voice(): VoiceConfiguration
    fun preferredSpeech(): ModelId?
    fun selectedText(): ModelId?
    suspend fun saveVoice(value: VoiceConfiguration)
    suspend fun selectSpeech(id: ModelId)
    suspend fun selectText(id: ModelId)
}

interface VoiceSettings {
    val speechCatalog: List<LocalModelDescriptor>
    /** One confirmed transaction, not two getters that can straddle an asynchronous save. */
    fun voiceConfiguration(): VoiceConfiguration
    fun speechModel(config: VoiceConfiguration = voiceConfiguration()): LocalModelDescriptor?
    suspend fun useSpeechModel(model: LocalModelDescriptor)
    suspend fun saveVoiceSettings(config: VoiceConfiguration)
}

interface TextModelSettings {
    val textCatalog: List<LocalModelDescriptor>
    fun selectedTextModel(): LocalModelDescriptor
    suspend fun selectTextModel(model: LocalModelDescriptor)
}

interface ModelSettings : VoiceSettings, TextModelSettings {
    val translationCatalog: List<LocalModelDescriptor>
}

/** Policy depends on catalog values and saved choices, not Android preferences or a particular engine. */
class ConfiguredModelSettings(
    private val models: LocalModelManagement,
    private val preferences: ModelPreferences,
    private val onSpeechSettingsChanged: () -> Unit = {},
) : ModelSettings {
    override val speechCatalog get() = models.catalog(Capability.TRANSCRIPTION)
    override val textCatalog get() = models.catalog(Capability.TEXT_GENERATION)
    override val translationCatalog get() = models.catalog(Capability.TRANSLATION)
    override fun voiceConfiguration() = preferences.voice()
    override fun speechModel(config: VoiceConfiguration) =
        SpeechModelRecommendation.resolve(speechCatalog,
            if (config.policy == SpeechModelPolicy.MANUAL) preferences.preferredSpeech() else null, config.language, config.policy)
    override suspend fun useSpeechModel(model: LocalModelDescriptor) {
        require(model in speechCatalog)
        val changed = preferences.voice().policy != SpeechModelPolicy.MANUAL || preferences.preferredSpeech() != model.id
        preferences.selectSpeech(model.id)
        if (changed) onSpeechSettingsChanged()
    }
    override suspend fun saveVoiceSettings(config: VoiceConfiguration) {
        val language = requireNotNull(config.language)
        require(speechCatalog.any { language.languageTag in it.languages })
        val changed = preferences.voice() != config
        preferences.saveVoice(config)
        if (changed) onSpeechSettingsChanged()
    }
    override fun selectedTextModel(): LocalModelDescriptor {
        val id = preferences.selectedText()
        return if (id == null) textCatalog.first() else textCatalog.single { it.id == id }
    }
    override suspend fun selectTextModel(model: LocalModelDescriptor) {
        require(model in textCatalog)
        preferences.selectText(model.id)
    }
}

/** Explicit preset configuration only; input, populated instructions and results are never stored here. */
interface ActionPreferences {
    fun selectedPresetId(): PresetId?
    suspend fun selectPreset(id: PresetId)
    fun presetValues(preset: PromptPreset): Map<String, String>
    suspend fun savePresetValues(preset: PromptPreset, values: Map<String, String>)
}

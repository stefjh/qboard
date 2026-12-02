package org.example.qvackeyboard.platform

import android.content.SharedPreferences
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

/** Keep legacy preference keys and transactions stable while hiding Android storage from policy and views. */
class AndroidKeyboardPreferences(private val open: () -> SharedPreferences,
    private val io: CoroutineDispatcher = Dispatchers.IO) : ModelPreferences, ActionPreferences, SetupPreferences {
    private val writes = Mutex()
    private lateinit var preferences: SharedPreferences
    @Volatile private var confirmed: Map<String, *>? = null
    val loaded: Boolean get() = confirmed != null

    /** Opening SharedPreferences can wait for disk. Lifecycle callbacks only construct this adapter. */
    suspend fun load() = withContext(io) {
        writes.withLock {
            if (confirmed == null) {
                val source = open()
                val snapshot = source.all.toMap()
                preferences = source
                confirmed = snapshot
            }
        }
    }

    private fun snapshot() = checkNotNull(confirmed) { "Preferences not loaded" }
    private var uncertainKeys = emptySet<String>()

    private fun string(values: Map<String, *>, key: String, default: String? = null) = (values[key] as String?) ?: default

    /** Android commits to memory before disk. Publish choices only after a confirmed disk write. */
    private suspend fun write(changes: Map<String, String?>) = withContext(io) {
        writes.withLock {
            val next = snapshot().toMutableMap()
            changes.forEach { (key, value) -> if (value == null) next.remove(key) else next[key] = value }
            val affected = uncertainKeys + changes.keys
            val editor = preferences.edit()
            affected.forEach { key ->
                val value = next[key] as String?
                if (value == null) editor.remove(key) else editor.putString(key, value)
            }
            // A later unrelated save restores earlier failed choices, never silently approves them.
            // Commit itself is blocking: once entered, finish publishing its actual result even if
            // the awaiting UI is cancelled. The caller still receives cancellation, not a false save.
            uncertainKeys = affected
            check(editor.commit()) { "Preference save not confirmed" }
            confirmed = next
            uncertainKeys = emptySet()
        }
    }

    /** Older installs saved Auto or Mixed. Reopen language selection without altering other preferences. */
    private fun spokenLanguage(code: String?): LanguagePreference.Explicit? = when (code) {
        null, "", "auto", "mixed" -> null
        else -> LanguagePreference.Explicit(code)
    }

    override fun voice(): VoiceConfiguration {
        val values = snapshot()
        val language = spokenLanguage(string(values, "speech-language"))
        return VoiceConfiguration(language, SpeechModelPolicy.restore(string(values, "speech-policy"), values.containsKey("selected")))
    }
    override fun setupProgress(): SetupProgress {
        val values = snapshot()
        return SetupProgress(spokenLanguage(values["speech-language"] as? String) != null,
            string(values, offerKey(SetupFeature.TRANSLATION)) == "done",
            string(values, offerKey(SetupFeature.WRITING)) == "done")
    }

    private fun offerKey(feature: SetupFeature) = when (feature) {
        SetupFeature.TRANSLATION -> "setup-translation"
        SetupFeature.WRITING -> "setup-writing"
    }

    override suspend fun finishOffer(feature: SetupFeature) { write(mapOf(offerKey(feature) to "done")) }

    override fun preferredSpeech() = string(snapshot(), "selected")?.let(::ModelId)
    override fun selectedText() = string(snapshot(), "text-model")?.let(::ModelId)
    override suspend fun saveVoice(value: VoiceConfiguration) {
        val code = requireNotNull(value.language).languageTag
        write(mapOf("speech-language" to code, "speech-policy" to value.policy.name))
    }
    override suspend fun selectSpeech(id: ModelId) {
        write(mapOf("selected" to id.value, "speech-policy" to "MANUAL"))
    }
    override suspend fun selectText(id: ModelId) { write(mapOf("text-model" to id.value)) }
    override fun selectedPresetId() = string(snapshot(), "preset")?.let(::PresetId)
    override suspend fun selectPreset(id: PresetId) { write(mapOf("preset" to id.value)) }
    override fun presetValues(preset: PromptPreset): Map<String, String> {
        val values = snapshot()
        return preset.parameters.associate { parameter ->
            val value = string(values, "parameter:${preset.id.value}:${parameter.id}", parameter.defaultValue).orEmpty()
            parameter.id to value.takeIf { candidate -> parameter.choices.any { it.value == candidate } }.orEmpty()
        }
    }
    override suspend fun savePresetValues(preset: PromptPreset, values: Map<String, String>) {
        PresetParameters.validate(preset)
        require(values.keys.all { key -> preset.parameters.any { it.id == key } })
        val valid = values.filterValues { it.isNotEmpty() }
        require(valid.all { (key, value) -> preset.parameters.single { it.id == key }.choices.any { it.value == value } })
        write(preset.parameters.associate { "parameter:${preset.id.value}:${it.id}" to valid[it.id] })
    }
}

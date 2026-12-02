package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*

/** Catalog order defines the default. Keep an explicit compatible choice; never
 * invent language support or silently substitute a model during an active request. */
enum class SpeechModelPolicy {
    COMPACT, GENERAL, MANUAL;

    companion object {
        val default: SpeechModelPolicy = GENERAL

        /** A legacy explicit choice stays manual; a fresh install follows the catalog. */
        fun restore(saved: String?, hasSavedModel: Boolean): SpeechModelPolicy =
            saved?.let(SpeechModelPolicy::valueOf) ?: if (hasSavedModel) MANUAL else default
    }
}

object SpeechModelRecommendation {
    fun supports(model: LocalModelDescriptor, language: LanguagePreference.Explicit?): Boolean =
        model.capability == Capability.TRANSCRIPTION && language != null && language.languageTag in model.languages

    fun resolve(catalog: List<LocalModelDescriptor>, preferred: ModelId?, language: LanguagePreference.Explicit?, policy: SpeechModelPolicy = SpeechModelPolicy.MANUAL): LocalModelDescriptor? {
        val candidates = catalog.filter { supports(it, language) }
        return when (policy) {
            SpeechModelPolicy.MANUAL -> candidates.firstOrNull { it.id == preferred } ?: candidates.firstOrNull()
            SpeechModelPolicy.GENERAL -> candidates.firstOrNull()
            SpeechModelPolicy.COMPACT -> candidates.minWithOrNull(
                // Compare whole-MB buckets first: a 13 KB difference should not defeat a language-specific Tiny,
                // but a large specialized model must not win over a compact compatible model.
                compareBy<LocalModelDescriptor> { it.bytes / 1_000_000 }.thenBy { it.languages.size }.thenBy { it.bytes })
        }
    }
}

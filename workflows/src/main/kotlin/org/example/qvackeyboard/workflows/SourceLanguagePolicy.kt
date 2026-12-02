package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*

internal enum class LanguageEvidence { EXPLICIT_SOURCE, DETECTOR, SPEECH_SETTING }
internal data class ResolvedLanguage(val code: String, val evidence: LanguageEvidence)

/** Explicit hints resolve uncertainty only. They never conceal model failures or govern selected text. */
internal object SourceLanguagePolicy {
    fun resolve(source: String, target: String, detected: Outcome<String>?, speechHint: String?,
        supported: Set<String>): Outcome<ResolvedLanguage> {
        if (target !in supported) return Outcome.Failed(FailureCode.LANGUAGE_UNSUPPORTED)
        if (source != "auto") return if (source in supported) Outcome.Success(ResolvedLanguage(source, LanguageEvidence.EXPLICIT_SOURCE))
            else Outcome.Failed(FailureCode.LANGUAGE_UNSUPPORTED)
        val uncertainty = when (detected) {
            is Outcome.Success -> {
                if (detected.value !in supported) return Outcome.Failed(FailureCode.LANGUAGE_UNSUPPORTED)
                if (detected.value != target) return Outcome.Success(ResolvedLanguage(detected.value, LanguageEvidence.DETECTOR))
                // An Auto guess equal to the target still needs explicit evidence.
                FailureCode.LANGUAGE_UNCERTAIN
            }
            is Outcome.Failed -> detected.code
            null -> return Outcome.Failed(FailureCode.INVALID_REQUEST)
        }
        if (uncertainty != FailureCode.LANGUAGE_UNCERTAIN || speechHint == null) return Outcome.Failed(uncertainty)
        if (speechHint !in supported) return Outcome.Failed(FailureCode.LANGUAGE_UNSUPPORTED)
        return Outcome.Success(ResolvedLanguage(speechHint, LanguageEvidence.SPEECH_SETTING))
    }
}

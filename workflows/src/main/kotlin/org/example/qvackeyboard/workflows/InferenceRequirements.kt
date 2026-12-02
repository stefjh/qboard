package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*

data class InferenceRequirements(val text: Boolean, val translation: Boolean,
    val manualSourceAvoidsText: Boolean = false) {
    companion object {
        fun of(preset: PromptPreset?, parameters: Map<String, String>, modifiers: Boolean): InferenceRequirements {
            val kind = preset?.processing
            val source = (kind as? PresetProcessing.Translate)?.let {
                try { PresetParameters.values(preset, parameters).getValue(it.sourceParameter) }
                catch (_: IllegalArgumentException) { null } // Missing choices are repaired before inference.
            }
            return InferenceRequirements(modifiers || kind is PresetProcessing.Transform || source == "auto",
                kind is PresetProcessing.Translate,
                manualSourceAvoidsText = source == "auto" && !modifiers &&
                    PresetParameters.translationSources(preset).isNotEmpty())
        }
    }

    /** Only an action that can run without text generation may carry an unavailable
     * text route. A command discovered after transcription still sees the exact failure. */
    fun plan(speech: ModelSelection, limits: ProcessingLimits, configured: Outcome<InferencePlan>): Outcome<InferencePlan> =
        when (configured) {
            is Outcome.Success -> configured
            is Outcome.Failed -> if (text) configured else Outcome.Success(
                InferencePlan.capture(speech, TextRoutePlan.Unavailable(configured.code), limits))
        }
}

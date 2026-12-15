package org.example.qvackeyboard.settings.panels

import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.R

/** Summaries describe mechanics, never infer them from private user-selected names. */
internal object PresetPresentation {
    fun behavior(preset: PromptPreset): Int = when (preset.processing) {
        PresetProcessing.PassThrough -> R.string.action_behavior_unchanged
        is PresetProcessing.Transform -> R.string.action_behavior_instruction
        is PresetProcessing.Translate -> R.string.action_behavior_translation
    }
    fun error(field: PresetField): Int = when (field) {
        PresetField.NAME -> R.string.action_invalid_name
        PresetField.INSTRUCTION -> R.string.action_invalid_instruction
        PresetField.PARAMETERS -> R.string.action_invalid_parameters
        PresetField.IDENTITY, PresetField.REVISION -> R.string.action_invalid_identity
    }
}

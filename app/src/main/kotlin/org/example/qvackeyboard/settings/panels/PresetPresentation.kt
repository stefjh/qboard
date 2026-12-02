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
    fun error(field: PresetField) = when (field) {
        PresetField.NAME -> "Give this action a name (up to 48 characters)."
        PresetField.INSTRUCTION -> "Add an instruction (up to 3000 characters)."
        PresetField.PARAMETERS -> "Check language choices, parameter keys and instruction placeholders in Advanced."
        else -> "Configuration identity is invalid. Create a new action or reload it."
    }
}

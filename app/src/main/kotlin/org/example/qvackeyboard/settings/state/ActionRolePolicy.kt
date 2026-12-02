package org.example.qvackeyboard.settings.state

import org.example.qvackeyboard.core.*

/** Picker membership and save-selection share this rule; names never assign a role. */
internal object ActionRolePolicy {
    fun isModifier(preset: PromptPreset, assigned: Set<PresetId>): Boolean =
        preset.id in assigned && preset.processing is PresetProcessing.Transform
}

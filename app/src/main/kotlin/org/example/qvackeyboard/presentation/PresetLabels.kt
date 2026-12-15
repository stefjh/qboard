package org.example.qvackeyboard.presentation

import android.content.Context
import org.example.qvackeyboard.R
import org.example.qvackeyboard.core.ParameterChoice
import org.example.qvackeyboard.core.PresetId
import org.example.qvackeyboard.core.PresetParameter
import org.example.qvackeyboard.core.PromptPreset

private const val TRANSLATE_ID = "starter-3"

/** Resolves stock copy at display time. Saved labels can be edited independently. */
internal class PresetLabels(private val context: Context, starters: () -> List<PromptPreset>) {
    private val defaults by lazy { starters().associateBy { it.id } }

    fun name(preset: PromptPreset): String =
        stockNameResource(preset, defaults[preset.id]?.name?.value)?.let(context::getString) ?: preset.name.value

    fun parameter(preset: PromptPreset, parameter: PresetParameter): String {
        if (preset.id.value != TRANSLATE_ID || defaultParameter(preset, parameter.id)?.label != parameter.label)
            return parameter.label
        val resource = when (parameter.id) {
            "source" -> R.string.action_translate_from
            "target" -> R.string.action_translate_to
            else -> return parameter.label
        }
        return context.getString(resource)
    }

    fun choice(preset: PromptPreset, parameter: PresetParameter, choice: ParameterChoice): String {
        if (preset.id.value != TRANSLATE_ID || choice !in defaultParameter(preset, parameter.id)?.choices.orEmpty())
            return choice.label
        return if (choice.value == "auto") context.getString(R.string.action_translate_auto)
        else languageLabel(context, choice.value)
    }

    fun modifiers(roles: Map<PresetId, String>): Map<PresetId, String> =
        roles.mapValues { (id, label) ->
            if (id.value == "starter-2") context.getString(R.string.keyboard_polish) else label
        }

    private fun defaultParameter(preset: PromptPreset, id: String): PresetParameter? =
        defaults[preset.id]?.parameters?.firstOrNull { it.id == id }
}

internal fun stockNameResource(preset: PromptPreset, bundledName: String?): Int? {
    if (bundledName != preset.name.value) return null
    return when (preset.id.value) {
        "starter-1" -> R.string.action_name_dictate
        "starter-2" -> R.string.action_name_rewrite
        TRANSLATE_ID -> R.string.action_name_translate
        "starter-4" -> R.string.action_name_draft
        else -> null
    }
}

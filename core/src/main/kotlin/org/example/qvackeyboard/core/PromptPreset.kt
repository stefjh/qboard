package org.example.qvackeyboard.core

@JvmInline value class PresetId(val value: String)

/** Names have no execution meaning. These mechanics are available to every preset. */
sealed interface PresetProcessing {
    data object PassThrough : PresetProcessing
    data class Transform(val instruction: PrivateText) : PresetProcessing
    data class Translate(val sourceParameter: String, val targetParameter: String) : PresetProcessing
}

data class PromptPreset(
    val id: PresetId,
    val revision: Long,
    val name: PrivateText,
    val processing: PresetProcessing,
    val parameters: List<PresetParameter> = emptyList(),
)

/** Bounded choice data, not executable templates or an unbounded form language. */
data class ParameterChoice(val value: String, val label: String)
data class PresetParameter(val id: String, val label: String, val choices: List<ParameterChoice>, val defaultValue: String = "")

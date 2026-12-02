package org.example.qvackeyboard.core

object PresetParameters {
    private val identifier = Regex("[a-z][a-z0-9_]{0,31}")
    // Android ICU rejects bare closing braces even though desktop java.util.regex accepts them.
    private val placeholder = Regex("\\{\\{([a-z][a-z0-9_]{0,31})\\}\\}")
    fun validate(preset: PromptPreset) {
        require(preset.parameters.size <= 8 && preset.parameters.map { it.id }.distinct().size == preset.parameters.size)
        preset.parameters.forEach { p ->
            require(identifier.matches(p.id) && p.label.isNotBlank() && p.label.length <= 48)
            require(p.choices.size in 1..32 && p.choices.map { it.value }.distinct().size == p.choices.size)
            p.choices.forEach { require(it.value.matches(Regex("[A-Za-z0-9_-]{1,48}")) && it.label.isNotBlank() && it.label.length <= 64) }
            require(p.defaultValue.isEmpty() || p.choices.any { it.value == p.defaultValue })
        }
        when (val kind = preset.processing) {
            is PresetProcessing.Transform -> {
                require(kind.instruction.value.isNotBlank() && kind.instruction.value.length <= 3000)
                val stripped = placeholder.replace(kind.instruction.value) { match ->
                    require(preset.parameters.any { it.id == match.groupValues[1] }); ""
                }
                require("{{" !in stripped && "}}" !in stripped)
            }
            is PresetProcessing.Translate -> {
                require(kind.sourceParameter != kind.targetParameter)
                val source = requireNotNull(preset.parameters.singleOrNull { it.id == kind.sourceParameter })
                val target = requireNotNull(preset.parameters.singleOrNull { it.id == kind.targetParameter })
                require(source.choices.all { it.value == "auto" || it.value.matches(Regex("[a-z]{2,3}")) })
                require(target.choices.all { it.value.matches(Regex("[a-z]{2,3}")) })
            }
            PresetProcessing.PassThrough -> require(preset.parameters.isEmpty())
        }
    }
    /** Unknown/stale values fail; replacements are one pass and cannot introduce instructions. */
    fun values(preset: PromptPreset, supplied: Map<String, String>): Map<String, String> {
        validate(preset)
        require(supplied.keys.all { key -> preset.parameters.any { it.id == key } })
        return preset.parameters.associate { p ->
            val value = supplied[p.id] ?: p.defaultValue
            require(p.choices.any { it.value == value })
            p.id to value
        }
    }

    /** Only explicit source choices can resolve an already admitted translation. */
    fun translationSources(preset: PromptPreset): List<ParameterChoice> {
        val action = preset.processing as? PresetProcessing.Translate ?: return emptyList()
        return preset.parameters.singleOrNull { it.id == action.sourceParameter }?.choices.orEmpty()
            .filter { it.value != "auto" }
    }

    fun expand(template: PrivateText, values: Map<String, String>): PrivateText =
        PrivateText(placeholder.replace(template.value) { requireNotNull(values[it.groupValues[1]]) })
}

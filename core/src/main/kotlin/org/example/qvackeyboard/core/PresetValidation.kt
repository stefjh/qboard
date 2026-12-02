package org.example.qvackeyboard.core

/** Configuration validation is shared by storage and draft editing, independent of labels/UI. */
enum class PresetField { IDENTITY, REVISION, NAME, INSTRUCTION, PARAMETERS }
object PresetValidation {
    private val identity = Regex("[A-Za-z0-9_-]{1,64}")
    fun issues(preset: PromptPreset): Set<PresetField> = buildSet {
        if (!identity.matches(preset.id.value)) add(PresetField.IDENTITY)
        if (preset.revision !in 1..Long.MAX_VALUE - 1) add(PresetField.REVISION)
        if (preset.name.value.isBlank() || preset.name.value.length > 48) add(PresetField.NAME)
        val transform = preset.processing as? PresetProcessing.Transform
        if (transform != null && (transform.instruction.value.isBlank() || transform.instruction.value.length > 3000))
            add(PresetField.INSTRUCTION)
        try { PresetParameters.validate(preset) }
        catch (_: IllegalArgumentException) { if (PresetField.INSTRUCTION !in this) add(PresetField.PARAMETERS) }
    }
    fun requireValid(preset: PromptPreset) { require(issues(preset).isEmpty()) }
}

/** Kotlin read-only collections are not immutable: detach at ownership boundaries. */
fun PromptPreset.detached(): PromptPreset = copy(parameters = parameters.map { it.copy(choices = it.choices.toList()) })

fun PromptPreset.sameConfiguration(other: PromptPreset): Boolean {
    val a = processing; val b = other.processing
    val same = if (a is PresetProcessing.Transform && b is PresetProcessing.Transform)
        a.instruction.value == b.instruction.value else a == b
    return id == other.id && name.value == other.name.value && same && parameters == other.parameters
}

/** Applying a public example changes configuration, never record identity or private display name. */
fun PromptPreset.configuredFrom(template: PromptPreset): PromptPreset {
    PresetValidation.requireValid(template)
    return copy(processing = template.processing, parameters = template.detached().parameters)
}

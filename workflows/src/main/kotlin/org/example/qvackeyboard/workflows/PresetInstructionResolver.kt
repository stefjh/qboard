package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*

/** Shared preset mechanics; generated output is data, never a new spoken command. */
internal object PresetInstructionResolver {
    fun resolve(text: PrivateText, preset: PromptPreset, parameters: Map<String, String>): InstructionResolution {
        val values = try { PresetParameters.values(preset, parameters) }
            catch (_: IllegalArgumentException) { return InstructionResolution.InvalidCommand(CommandProblem.INVALID_PARAMETERS) }
        return when (val processing = preset.processing) {
            PresetProcessing.PassThrough -> InstructionResolution.PassThrough(text)
            is PresetProcessing.Translate -> InstructionResolution.Translate(
                values.getValue(processing.sourceParameter), values.getValue(processing.targetParameter), text)
            is PresetProcessing.Transform -> if (processing.instruction.value.isBlank()) {
                InstructionResolution.InvalidCommand(CommandProblem.EMPTY_INSTRUCTION)
            } else {
                InstructionResolution.Transform(PresetParameters.expand(processing.instruction, values), text)
            }
        }
    }

}

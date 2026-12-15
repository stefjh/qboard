package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*

/** Marker grammar is centralized; preset labels never participate in dispatch. */
class LeadingCommandResolver : InstructionResolver {
    companion object {
        const val OPEN_MARKER = "AI COMMAND"
        const val CLOSE_MARKER = "END $OPEN_MARKER"
        private const val WORD_SEPARATOR = "[\\s,.:;–—-]+"
    }

    private val start = Regex("^\\s*" + OPEN_MARKER.replace(" ", WORD_SEPARATOR) + "\\b", RegexOption.IGNORE_CASE)
    private val end = Regex("\\b" + CLOSE_MARKER.replace(" ", WORD_SEPARATOR) + "\\b", RegexOption.IGNORE_CASE)

    override fun resolve(text: PrivateText, preset: PromptPreset, parameters: Map<String, String>): InstructionResolution {
        val leading = start.find(text.value)
        if (leading != null) {
            val rest = text.value.substring(leading.range.last + 1)
            val closing = end.find(rest)
                ?: return InstructionResolution.InvalidCommand(CommandProblem.INCOMPLETE)
            val instruction = stripSeparator(rest.substring(0, closing.range.first))
            val input = stripSeparator(rest.substring(closing.range.last + 1))
            if (instruction.isBlank()) return InstructionResolution.InvalidCommand(CommandProblem.EMPTY_INSTRUCTION)
            if (input.isBlank()) return InstructionResolution.InvalidCommand(CommandProblem.EMPTY_INPUT)
            return InstructionResolution.Transform(PrivateText(instruction), PrivateText(input))
        }
        return PresetInstructionResolver.resolve(text, preset, parameters)
    }

    // Spoken punctuation separates markers from payload; preserve internal punctuation verbatim.
    private fun stripSeparator(text: String): String =
        text.trimStart { it.isWhitespace() || it in ",.:;–—-" }.trimEnd()
}

package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*

/** Temporary UI data only; never appears in logs or saved editor state. */
class ActionQuestion private constructor(val prompt: String, val options: List<String>) {
    // A single candidate can only be inserted locally after the user taps Insert.
    val offersInsertion: Boolean get() = options.size == 1

    override fun toString() = "ActionQuestion([redacted])"

    companion object {
        internal fun offerInsertion(value: String) = ActionQuestion(value, listOf(value))

        fun parse(lines: List<String>): ActionQuestion? {
            if (lines.size !in 3..6 || !validLine(lines[0], 240)) return null
            val choices = lines.drop(1).map { line ->
                if (!line.startsWith("- ") && !line.startsWith("• ") && !line.startsWith("* ")) return null
                line.substring(2)
            }
            if (choices.any { !validLine(it, 120) }) return null
            if (choices.all { it == choices.first() }) return offerInsertion(choices.first())
            if (choices.distinctBy { it.lowercase() }.size != choices.size) return null
            return ActionQuestion(lines[0], choices)
        }

        private fun validLine(value: String, max: Int) = value.isNotBlank() && value == value.trim() &&
            value.codePointCount(0, value.length) <= max && value.none {
                it.isISOControl() || it == '<' || it == '>' || it.isBidiControl()
            }
    }
}

internal sealed interface ParsedAgentAnswer {
    data class Text(val value: PrivateText) : ParsedAgentAnswer
    data class Question(val value: ActionQuestion) : ParsedAgentAnswer
    data object Invalid : ParsedAgentAnswer

    companion object {
        private val marker = Regex("</?(?:question|message|response)\\b", RegexOption.IGNORE_CASE)
        private val singleWord = Regex("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}_-]{0,119}")

        private fun String.body(tag: String): String? =
            if (startsWith("<$tag>") && endsWith("</$tag>"))
                removePrefix("<$tag>").removeSuffix("</$tag>").trim()
            else null

        fun parse(input: PrivateText): ParsedAgentAnswer {
            val raw = input.value
            if (raw.codePointCount(0, raw.length) > AskConfiguredAgent.MAX_ANSWER ||
                raw.any { it.isBidiControl() || it.isISOControl() && it !in "\n\r\t" } || FinalTextPolicy.hasProviderMarkup(raw)) return Invalid
            val text = raw.replace("\r\n", "\n").trim()
            val wrapped = text.body("response")
            val inner = wrapped ?: text
            val question = inner.body("question")
            val message = inner.body("message")
            val body = question ?: message ?: inner
            if (body.isBlank() || marker.containsMatchIn(body)) return Invalid
            if (question != null) {
                // Desktop may render a bullet on its own line when text is copied.
                val lines = question.replace(Regex("[ \\t]+•[ \\t]+"), "\n• ")
                    .replace(Regex("(?m)^([•*-])[ \\t]*\\n(?=\\S)"), "$1 ").lines()
                return ActionQuestion.parse(lines)?.let(::Question) ?: Invalid
            }
            if (message != null || wrapped != null) return Text(PrivateText(body))
            // A bare word has no framing. Offer it for review instead of silently inserting it.
            return if (singleWord.matches(body)) Question(ActionQuestion.offerInsertion(body)) else Invalid
        }
    }
}

package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*

/** One final-text boundary for every provider; envelopes/thinking never reach an editor. */
object FinalTextPolicy {
    private val forbidden = Regex("<\\|[^>]*\\|>|</?(?:think|tool_call|function|analysis)(?:[=>\\s]|$)", RegexOption.IGNORE_CASE)
    /** Agent framing does not make nested provider control or reasoning markup safe. */
    internal fun hasProviderMarkup(value: String) = forbidden.containsMatchIn(value)
    fun validate(text: PrivateText, limit: Int, tokens: Double?, terminal: Boolean, tools: Boolean): Outcome<PrivateText> {
        val value = text.value
        return if (limit <= 0 || !terminal || tools || tokens == null || !tokens.isFinite() || tokens < 0 || tokens > limit ||
            value.isBlank() || value.length.toLong() > limit.toLong() * 32 || hasProviderMarkup(value) ||
            value.any { it == '\u0000' || it == '\u001b' }) Outcome.Failed(FailureCode.INVALID_OUTPUT)
        else Outcome.Success(text)
    }
}

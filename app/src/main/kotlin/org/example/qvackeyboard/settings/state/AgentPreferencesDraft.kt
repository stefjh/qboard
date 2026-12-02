package org.example.qvackeyboard.settings.state

import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

internal data class AgentPreferenceFields(val instructions: String, val seconds: String)

/** Same retained draft and uncertain-write rules as local voice settings. No transcript is persisted here. */
internal class AgentPreferencesDraft(private val baseline: ApprovedAgent, settings: AgentApprovalRepository) {
    private val writer = settings.preferencesFor(baseline)
    private val draft = ConfigurationDraft(AgentPreferenceFields(baseline.replies.instructions,
        baseline.timeout.seconds.toString())) {
        try {
            RequestTimeoutSeconds.parse(it.seconds)
            baseline.replies.copy(instructions = it.instructions.trim())
            null
        } catch (_: IllegalArgumentException) { FailureCode.INVALID_REQUEST }
    }
    val busy get() = draft.busy
    val dirty get() = draft.dirty
    val uncertain get() = draft.uncertain
    val current get() = draft.current
    fun update(change: (AgentPreferenceFields) -> AgentPreferenceFields) = draft.update(change)
    suspend fun save(): Outcome<Unit> {
        var refused: FailureCode? = null
        val result = draft.save { fields ->
            when (val saved = writer.save(RequestTimeoutSeconds.parse(fields.seconds),
                baseline.replies.copy(instructions = fields.instructions.trim()))) {
                is Outcome.Success -> Unit
                is Outcome.Failed -> { refused = saved.code; error("Agent preference write was not confirmed") }
            }
        }
        return refused?.let { Outcome.Failed(it) } ?: result
    }
}

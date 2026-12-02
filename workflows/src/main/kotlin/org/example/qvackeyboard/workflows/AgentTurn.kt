package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.PrivateText

/** Opaque local-to-worker authority; never included in editor text or diagnostics. */
data class AgentConversationRef(val value: String) {
    init { require(value.isNotBlank() && value.length <= 512 && value.none(Char::isISOControl)) }
    override fun toString() = "AgentConversationRef([redacted])"
}

sealed interface AgentTurn {
    val text: PrivateText
    val context: AgentRequestContext
    data class Question(override val text: PrivateText, val preferences: AgentReplyPreferences,
        override val context: AgentRequestContext, val mode: AgentConversationMode = AgentConversationMode.CONTINUE) : AgentTurn
    data class FollowUp(override val text: PrivateText, val conversation: AgentConversationRef,
        override val context: AgentRequestContext) : AgentTurn
}

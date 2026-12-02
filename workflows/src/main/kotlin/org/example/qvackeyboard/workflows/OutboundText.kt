package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.PrivateText
import org.example.qvackeyboard.core.isBidiControl

sealed interface TextDestination {
    data class Editor(val packageName: String) : TextDestination
    data class Desktop(val candidate: AgentCandidate, val chat: AgentConversationRef?) : TextDestination
}

enum class TextOrigin { USER_ACTION, EXTERNAL_REPLY, EXTERNAL_CHOICE }

class OutboundText(
    val destination: TextDestination,
    val text: PrivateText,
    val origin: TextOrigin,
    val summary: PrivateText = text,
    val remainingMillis: (() -> Long)? = null,
) {
    override fun toString() = "OutboundText([private])"
}

fun interface OutboundTextAuthorizer {
    suspend fun authorize(preview: OutboundText): Boolean
}

fun Char.isEscapedInTextReview(): Boolean = isBidiControl() || (isISOControl() && this !in "\n\t")

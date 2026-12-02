package org.example.qvackeyboard.capture

import org.example.qvackeyboard.keyboard.InputControl
import org.example.qvackeyboard.workflows.*

/** An explicit action supplies its own limit, current grant and per-operation resources. */
internal class PreparedVoiceAction(val control: InputControl, val maxInputCodePoints: Int,
    val authorized: () -> Boolean, val create: () -> EditorAction)

internal fun interface VoiceActionFactory {
    fun prepare(control: InputControl, conversation: AgentConversationMode): PreparedVoiceAction?
}

/** The configured desktop remains one implementation of the generic editor-action contract. */
internal class ConfiguredAgentVoiceActionFactory(
    private val approval: () -> AgentInputGrant?,
    private val connector: AgentConnector,
    private val context: () -> AgentRequestContext = { AgentRequestContext.capture() },
) : VoiceActionFactory {
    override fun prepare(control: InputControl, conversation: AgentConversationMode): PreparedVoiceAction? {
        if (control != InputControl.ASK_AGENT) return null
        val captured = approval() ?: return null
        return PreparedVoiceAction(control, AskConfiguredAgent.MAX_QUESTION,
            captured.isCurrent, { AskConfiguredAgent(captured, connector, context(), conversation) })
    }
}

package org.example.qvackeyboard.peer

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.example.qvackeyboard.core.FailureCode
import org.example.qvackeyboard.workflows.*
import java.util.concurrent.atomic.AtomicBoolean

/** Nothing carrying keyboard text crosses into the workspace worker until the exact send is authorized. */
internal class ReviewedPeerExchange(
    override val advertised: AgentCandidate,
    private val savedChat: AgentConversationRef?,
    private val review: OutboundTextAuthorizer,
    private val prompt: DesktopPrompt,
    private val dispatcher: CoroutineDispatcher,
    private val remaining: () -> Long,
    private val close: suspend () -> Unit,
    private val send: suspend (String, (AgentDelivery) -> Unit) -> AgentTurnResult,
) : AgentExchange {
    private val used = AtomicBoolean()
    @Volatile private var closed = false
    @Volatile override var submissionPossible = false
        private set

    override suspend fun ask(turn: AgentTurn, isCurrent: () -> Boolean, onProgress: (AgentDelivery) -> Unit) =
        withContext(dispatcher) { submitOnce(turn, isCurrent, onProgress) }

    private suspend fun submitOnce(turn: AgentTurn, isCurrent: () -> Boolean, onProgress: (AgentDelivery) -> Unit): AgentTurnResult {
        if (!used.compareAndSet(false, true) || closed) return refused(FailureCode.INVALID_REQUEST)
        if (!isCurrent()) return refused(FailureCode.PROVIDER_CHANGED)
        val chat = when (turn) {
            is AgentTurn.Question -> if (turn.mode == AgentConversationMode.FRESH) null else savedChat
            is AgentTurn.FollowUp -> if (turn.conversation == savedChat) savedChat
                else return refused(FailureCode.AGENT_CONVERSATION_UNAVAILABLE)
        }
        val prepared = prompt.prepare(turn, TextDestination.Desktop(advertised, chat), remaining)
            ?: return refused(FailureCode.INPUT_TOO_LARGE)
        if (!review.authorize(prepared.preview)) return refused(FailureCode.TEXT_REVIEW_DISMISSED)
        currentCoroutineContext().ensureActive()
        val budget = remaining()
        if (budget <= 0L) return refused(FailureCode.DEADLINE_EXCEEDED)
        val packet = PeerProtocol.reviewedInput(prepared, budget)
        if (closed || !isCurrent()) return refused(FailureCode.PROVIDER_CHANGED)
        submissionPossible = true
        return try { send(packet, onProgress) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { AgentTurnResult.Failed(FailureCode.REMOTE_STATE_UNKNOWN) }
    }

    override suspend fun release() { closed = true; close() }
    private fun refused(code: FailureCode) = AgentTurnResult.Failed(code, RunDisposition.NOT_SUBMITTED)
}

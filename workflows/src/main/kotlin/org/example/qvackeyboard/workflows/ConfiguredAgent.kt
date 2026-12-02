package org.example.qvackeyboard.workflows

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeout
import org.example.qvackeyboard.core.*

/** A transport-authenticated advertisement, distinct from a saved user grant. */
data class AgentCandidate(val endpoint: EndpointId, val identity: DelegateIdentity, val model: ModelId, val policy: String) {
    init {
        require(policy.matches(Regex("[a-f0-9]{64}")))
        require(model.value.isNotBlank() && model.value.length <= 200 && model.value.none { it.isISOControl() || it.isBidiControl() })
    }
    override fun toString() = "AgentCandidate([metadata])"
}

/** Only the configured-agent settings store issues this grant after explicit consent and readback. */
data class ApprovedAgent(val candidate: AgentCandidate, val name: ApprovalName, val timeout: RequestTimeoutSeconds,
    val replies: AgentReplyPreferences = AgentReplyPreferences.DEFAULT) {
    fun sameDestination(other: ApprovedAgent?) = other != null && candidate == other.candidate && name == other.name
    override fun toString() = "ApprovedAgent([configured])"
}

/** An in-process capability for exactly one issuance of the persisted approval. */
class AgentInputGrant(val approval: ApprovedAgent, val isCurrent: () -> Boolean)

/** No editor, storage, tool invocation or approval API crosses this boundary. */
fun interface AgentConnector {
    suspend fun open(endpoint: EndpointId, budgetMillis: Long, mode: AgentConversationMode): Outcome<AgentExchange>
}

interface AgentExchange {
    val advertised: AgentCandidate
    /** Some adapters can prove that cancellation happened before private text crossed their boundary. */
    val submissionPossible: Boolean get() = true
    suspend fun ask(turn: AgentTurn, isCurrent: () -> Boolean, onProgress: (AgentDelivery) -> Unit): AgentTurnResult
    /** Idempotent cleanup; close can overlap a completed turn's release. */
    suspend fun release()
}

/** Evidence from the owner of the submission. Transport loss cannot attest to a stop. */
enum class RunDisposition { NOT_SUBMITTED, UNCONFIRMED, TERMINAL }

sealed interface AgentTurnResult {
    data class Completed(val reply: AgentReply) : AgentTurnResult
    data class Failed(val code: FailureCode, val disposition: RunDisposition = RunDisposition.UNCONFIRMED) : AgentTurnResult
}

data class AgentReply(val text: PrivateText, val conversation: AgentConversationRef? = null)

/** One explicit question owns one exchange. Once sent, a lost reply or local
 * cancellation cannot establish that a remote skill did not run. */
class AskConfiguredAgent(private val grant: AgentInputGrant, private val connector: AgentConnector,
    private val context: AgentRequestContext, private val mode: AgentConversationMode = AgentConversationMode.CONTINUE) : EditorAction {
    private val approved = grant.approval
    companion object { const val MAX_QUESTION = 8_000; const val MAX_ANSWER = 16_384 }
    private val route = MutableStateFlow(RouteExposure(InferenceExposure.UNKNOWN_REMOTE, approved.name.value))
    override val exposure = route.asStateFlow()
    private val progress = MutableStateFlow<AgentDelivery?>(null)
    override val delivery = progress.asStateFlow()
    private var exchange: AgentExchange? = null
    private var used = false
    private var closed = false
    private var pendingQuestion: Any? = null
    private var disposition = RunDisposition.NOT_SUBMITTED

    override suspend fun execute(input: PrivateText): Outcome<EditorActionReply> {
        if (used || closed) return Outcome.Failed(FailureCode.INVALID_REQUEST)
        used = true
        return turn(AgentTurn.Question(input, approved.replies, context, mode))
    }

    private suspend fun turn(request: AgentTurn): Outcome<EditorActionReply> {
        val input = request.text
        val expected = (request as? AgentTurn.FollowUp)?.conversation
        if (closed || exchange != null || input.value.isBlank() || input.value.codePointCount(0, input.value.length) > MAX_QUESTION)
            return Outcome.Failed(FailureCode.INVALID_REQUEST)
        if (!grant.isCurrent()) return Outcome.Failed(FailureCode.PROVIDER_CHANGED)
        progress.value = null
        disposition = RunDisposition.NOT_SUBMITTED
        return try {
            withTimeout(approved.timeout.millis) {
                val chatMode = (request as? AgentTurn.Question)?.mode ?: AgentConversationMode.CONTINUE
                val connection = when (val opened = connector.open(approved.candidate.endpoint, approved.timeout.millis, chatMode)) {
                    is Outcome.Failed -> return@withTimeout opened
                    is Outcome.Success -> opened.value.also { exchange = it }
                }
                // Closing revokes this action even when an adapter returns in
                // a still-active caller. The late-acquired exchange is ours to
                // release, but can never receive the private request.
                if (closed) {
                    connection.release()
                    exchange = null
                    return@withTimeout Outcome.Failed(FailureCode.INVALID_REQUEST)
                }
                if (connection.advertised != approved.candidate) return@withTimeout Outcome.Failed(FailureCode.PROVIDER_CHANGED)
                route.value = RouteExposure(InferenceExposure.APPROVED_DELEGATE, approved.name.value)
                currentCoroutineContext().ensureActive()
                if (closed) return@withTimeout Outcome.Failed(FailureCode.INVALID_REQUEST)
                if (!grant.isCurrent()) return@withTimeout Outcome.Failed(FailureCode.PROVIDER_CHANGED)
                disposition = RunDisposition.UNCONFIRMED
                val answer = connection.ask(request, grant.isCurrent) { if (!closed) progress.value = it }
                currentCoroutineContext().ensureActive()
                if (closed) return@withTimeout Outcome.Failed(FailureCode.INVALID_REQUEST)
                when (answer) {
                    is AgentTurnResult.Failed -> {
                        disposition = answer.disposition
                        if (answer.code == FailureCode.REMOTE_STATE_UNKNOWN && disposition == RunDisposition.UNCONFIRMED)
                            unknownOutcome() else Outcome.Failed(answer.code)
                    }
                    is AgentTurnResult.Completed -> {
                        disposition = RunDisposition.TERMINAL
                        val reply = answer.reply
                        if (expected != null && reply.conversation != expected)
                            return@withTimeout Outcome.Failed(FailureCode.AGENT_CONVERSATION_UNAVAILABLE)
                        if (grant.isCurrent()) decode(reply, connection) else Outcome.Failed(FailureCode.PROVIDER_CHANGED)
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (possiblySubmitted()) unknownOutcome() else Outcome.Failed(FailureCode.DEADLINE_EXCEEDED)
        }
    }

    private fun possiblySubmitted() =
        disposition == RunDisposition.UNCONFIRMED && exchange?.submissionPossible != false

    private fun unknownOutcome(): Outcome.Failed = when (progress.value) {
        AgentDelivery.QUEUED, AgentDelivery.DIRECT_PEER_SEEN, AgentDelivery.DIRECT_PEER_UNSEEN ->
            Outcome.Failed(FailureCode.DESKTOP_RECEIPT_UNCONFIRMED)
        else -> Outcome.Failed(FailureCode.REMOTE_STATE_UNKNOWN)
    }

    private suspend fun decode(reply: AgentReply, connection: AgentExchange): Outcome<EditorActionReply> {
        if (closed) return Outcome.Failed(FailureCode.INVALID_REQUEST)
        return when (val parsed = ParsedAgentAnswer.parse(reply.text)) {
            is ParsedAgentAnswer.Text -> Outcome.Success(EditorActionReply.Answer(parsed.value))
            ParsedAgentAnswer.Invalid -> Outcome.Failed(FailureCode.INVALID_OUTPUT)
            is ParsedAgentAnswer.Question -> {
                val exact = reply.conversation
                if (!parsed.value.offersInsertion && exact == null) return Outcome.Failed(FailureCode.INVALID_OUTPUT)
                // A completed turn must release its worker before waiting on the
                // person. The choice can open a new one-shot exchange afterwards.
                connection.release()
                exchange = null
                if (closed) return Outcome.Failed(FailureCode.INVALID_REQUEST)
                if (!grant.isCurrent()) return Outcome.Failed(FailureCode.PROVIDER_CHANGED)
                val ticket = Any()
                pendingQuestion = ticket
                Outcome.Success(EditorActionReply.Question(parsed.value) { option ->
                    // The session checks its operation/editor ticket too, but
                    // the action must not revive an older question if another
                    // consumer retains this continuation or closes the action.
                    if (closed || pendingQuestion !== ticket || option !in parsed.value.options) Outcome.Failed(FailureCode.INVALID_REQUEST)
                    else {
                        pendingQuestion = null
                        if (!grant.isCurrent()) Outcome.Failed(FailureCode.PROVIDER_CHANGED)
                        else if (parsed.value.offersInsertion) Outcome.Success(EditorActionReply.Answer(PrivateText(option)))
                        else turn(AgentTurn.FollowUp(PrivateText("My choice: $option"), requireNotNull(exact), context))
                    }
                })
            }
        }
    }

    override suspend fun close(): InferenceClosure {
        closed = true
        pendingQuestion = null
        val uncertain = possiblySubmitted()
        exchange?.release()
        exchange = null
        return if (uncertain) InferenceClosure.REMOTE_STOP_UNCONFIRMED else InferenceClosure.RELEASED
    }
}

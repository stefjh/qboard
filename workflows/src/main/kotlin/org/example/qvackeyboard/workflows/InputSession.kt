package org.example.qvackeyboard.workflows

import kotlinx.coroutines.flow.StateFlow
import org.example.qvackeyboard.core.*

enum class SessionStage { RECORDING, TRANSCRIBING, PROCESSING, COMMITTING, CANCELLING }
enum class FailedStage { CAPTURE, TRANSCRIPTION, INSTRUCTION, GENERATION, COMMIT }
enum class RecoveryAction { RETRY, INSERT_ORIGINAL, CANCEL }
enum class CancellationReason { USER, EDITOR_INVALIDATED, IME_HIDDEN, OWNER_DESTROYED }

sealed interface SessionProblem {
    data class Failed(val code: FailureCode) : SessionProblem
    data class InvalidCommand(val reason: CommandProblem) : SessionProblem
    data class CommitFailed(val outcome: CommitOutcome) : SessionProblem
}

sealed interface Completion {
    data object Inserted : Completion
    data class Cancelled(val reason: CancellationReason) : Completion
    data class Failed(val stage: FailedStage, val problem: SessionProblem) : Completion
}

/** Presentation state contains no transcript, audio or preset text. A pending model question is ephemeral. */
sealed interface SessionState {
    data object Idle : SessionState
    data class Active(val operation: OperationId, val stage: SessionStage, val delivery: AgentDelivery? = null) : SessionState
    data class RecoveryRequired(
        val operation: OperationId,
        val ticket: Long,
        val stage: FailedStage,
        val problem: SessionProblem,
        val actions: Set<RecoveryAction>,
    ) : SessionState
    data class QuestionRequired(val operation: OperationId, val ticket: Long, val question: ActionQuestion) : SessionState
    data class Completed(val operation: OperationId, val completion: Completion,
        val remoteStopUnconfirmed: Boolean = false) : SessionState
    data class CleanupBlocked(val operation: OperationId) : SessionState
}

/** The coordinator is the only authority for cancellation; rejected UI submissions own no operation. */
fun SessionState.pendingOperation(): OperationId? = when (this) {
    is SessionState.Active -> operation
    is SessionState.RecoveryRequired -> operation
    is SessionState.QuestionRequired -> operation
    is SessionState.CleanupBlocked -> operation
    SessionState.Idle, is SessionState.Completed -> null
}

sealed interface Admission {
    data object Accepted : Admission
    data object Busy : Admission
    data class Refused(val code: FailureCode) : Admission
}

enum class ActionAdmission { ACCEPTED, STALE_OPERATION, NOT_ALLOWED }

/** Local acquisition settings shared by normal voice input and explicit actions. */
data class VoiceInputPlan(val language: LanguagePreference, val speech: ModelSelection, val limits: ProcessingLimits)
data class VoiceActionRequest(val operation: OperationId, val target: EditorTarget, val input: VoiceInputPlan)

enum class AgentDelivery { PREPARING, QUEUED, DIRECT_PEER_SEEN, DIRECT_PEER_UNSEEN, RESPONDING, APPROVAL_REQUESTED, SUBMITTING }

interface EditorAction : OperationResources {
    val delivery: StateFlow<AgentDelivery?>? get() = null
    suspend fun execute(input: PrivateText): Outcome<EditorActionReply>
}

sealed interface EditorActionReply {
    data class Answer(val text: PrivateText) : EditorActionReply
    class Question(val question: ActionQuestion, private val continueWith: suspend (String) -> Outcome<EditorActionReply>) : EditorActionReply {
        internal suspend fun answer(choice: Int) = continueWith(question.options[choice])
    }
}

/**
 * One active operation, including recovery/cleanup. Admission returns without waiting for inference.
 * Its child jobs belong to the owner; close/invalidation cancel and await resource cleanup.
 * StateFlow publishes metadata snapshots, not an event log; slow collectors may skip states.
 * Every async completion is correlated to its operation AND a fresh private attempt identity.
 */
interface InputSession {
    suspend fun startVoice(request: InputRequest): Admission
    suspend fun submitText(request: InputRequest, text: PrivateText): Admission
    suspend fun startVoiceAction(request: VoiceActionRequest, recognizer: SpeechRecognizer, action: EditorAction): Admission
    suspend fun stopRecording(operation: OperationId): ActionAdmission
    suspend fun recover(operation: OperationId, ticket: Long, action: RecoveryAction): ActionAdmission
    /** Explicit source choice applies only to this retained translation attempt. */
    suspend fun resolveLanguage(operation: OperationId, ticket: Long, language: String): ActionAdmission = ActionAdmission.NOT_ALLOWED
    suspend fun answerQuestion(operation: OperationId, ticket: Long, choice: Int): ActionAdmission
    suspend fun cancel(operation: OperationId, reason: CancellationReason): ActionAdmission
    val state: StateFlow<SessionState>
    val exposure: StateFlow<OperationExposure?>
    suspend fun close()
}

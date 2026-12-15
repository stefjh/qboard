package org.example.qvackeyboard.keyboard

import android.content.Context
import org.example.qvackeyboard.R
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

/** Copy explains the problem; only InputSession's offered actions authorize recovery. No backend text. */
internal object ProblemPresentation {
    fun problem(state: SessionState, editorAvailable: Boolean): SessionProblem? {
        if (!editorAvailable) return null
        return when (state) {
            is SessionState.RecoveryRequired -> state.problem
            is SessionState.Completed -> (state.completion as? Completion.Failed)?.problem
            is SessionState.CleanupBlocked -> SessionProblem.Failed(FailureCode.RUNTIME_STUCK)
            else -> null
        }
    }
    fun diagnosticCode(problem: SessionProblem): String = when (problem) {
        is SessionProblem.Failed -> problem.code.name
        is SessionProblem.InvalidCommand -> problem.reason.name
        is SessionProblem.CommitFailed -> problem.outcome.name
    }
    fun message(context: Context, problem: SessionProblem): String = when (problem) {
        is SessionProblem.InvalidCommand -> when (problem.reason) {
            CommandProblem.INCOMPLETE -> context.getString(R.string.problem_command_incomplete, LeadingCommandResolver.CLOSE_MARKER)
            CommandProblem.EMPTY_INSTRUCTION -> context.getString(R.string.problem_command_instruction,
                LeadingCommandResolver.OPEN_MARKER, LeadingCommandResolver.CLOSE_MARKER)
            CommandProblem.EMPTY_INPUT -> context.getString(R.string.problem_command_input, LeadingCommandResolver.CLOSE_MARKER)
            CommandProblem.INVALID_PARAMETERS -> context.getString(R.string.parameter_required)
        }
        is SessionProblem.CommitFailed -> context.getString(when (problem.outcome) {
            CommitOutcome.UNKNOWN -> R.string.problem_commit_unknown
            CommitOutcome.TARGET_INVALID -> R.string.problem_commit_target
            CommitOutcome.REJECTED -> R.string.problem_commit_rejected
            CommitOutcome.INSERTED -> R.string.problem_commit_changed
        })
        is SessionProblem.Failed -> context.getString(message(problem.code))
    }

    fun message(code: FailureCode): Int =
        when (code) {
            FailureCode.TEXT_REVIEW_DISMISSED -> R.string.text_review_dismissed
            FailureCode.PERMISSION_DENIED -> R.string.problem_permission
            FailureCode.RESTRICTED_EDITOR -> R.string.keyboard_restricted
            FailureCode.MODEL_MISSING -> R.string.problem_model_missing
            FailureCode.MODEL_INVALID, FailureCode.MODEL_SOURCE_REJECTED -> R.string.problem_model_invalid
            FailureCode.UNSUPPORTED_CAPABILITY, FailureCode.LANGUAGE_UNSUPPORTED -> R.string.problem_unsupported
            FailureCode.LANGUAGE_UNCERTAIN -> R.string.language_uncertain
            FailureCode.TRANSLATION_SENTENCE_TOO_LONG -> R.string.translation_sentence_too_long
            FailureCode.INPUT_TOO_LARGE -> R.string.problem_input_large
            FailureCode.AUDIO_UNAVAILABLE -> R.string.problem_audio
            FailureCode.RECORDING_LIMIT_REACHED -> R.string.agent_recording_limit
            FailureCode.INSUFFICIENT_STORAGE, FailureCode.STORAGE_FAILED -> R.string.problem_storage
            FailureCode.OUT_OF_MEMORY -> R.string.problem_memory
            FailureCode.DEADLINE_EXCEEDED, FailureCode.MODEL_LOAD_TIMEOUT, FailureCode.GENERATION_TIMEOUT -> R.string.problem_timeout
            FailureCode.WORKER_DIED -> R.string.problem_worker
            FailureCode.RUNTIME_BUSY -> R.string.problem_busy
            FailureCode.RUNTIME_STUCK -> R.string.keyboard_cleanup_blocked
            FailureCode.INVALID_OUTPUT -> R.string.problem_output
            FailureCode.INVALID_REQUEST -> R.string.problem_request
            FailureCode.PROVIDER_CHANGED -> R.string.provider_configuration_changed
            FailureCode.PROVIDER_OFFLINE -> R.string.provider_offline
            FailureCode.TLS_FAILED -> R.string.provider_tls_failed
            FailureCode.HOST_LOOKUP_FAILED -> R.string.provider_dns_failed
            FailureCode.CONNECTION_FAILED -> R.string.provider_connection_failed
            FailureCode.NETWORK_TIMEOUT -> R.string.provider_network_timeout
            FailureCode.DELEGATION_POLICY_REJECTED -> R.string.provider_delegate_policy
            FailureCode.DESKTOP_RUN_ENDED -> R.string.agent_desktop_ended
            FailureCode.AGENT_CHAT_REFERENCE_UNSAVED -> R.string.agent_chat_reference_unsaved
            FailureCode.AGENT_CONVERSATION_UNAVAILABLE -> R.string.agent_conversation_unavailable
            FailureCode.QUESTION_EXPIRED -> R.string.agent_question_expired
            FailureCode.WORKSPACE_INVITE_REQUIRED -> R.string.agent_workspace_invite_required
            FailureCode.ACCOUNT_DEVICE_SOURCE_UNCONFIRMED -> R.string.agent_device_source_pending
            FailureCode.ACCOUNT_DEVICE_JOIN_UNCONFIRMED -> R.string.agent_device_join_pending
            FailureCode.ACCOUNT_DEVICE_PROJECT_PENDING -> R.string.agent_device_project_pending
            FailureCode.WORKSPACE_NOT_READY -> R.string.agent_workspace_not_ready
            FailureCode.WORKSPACE_WORKER_START_FAILED -> R.string.agent_workspace_worker_failed
            FailureCode.WORKSPACE_ADMISSION_TIMEOUT -> R.string.agent_workspace_admission_timeout
            FailureCode.WORKSPACE_AGENT_NOT_READY -> R.string.agent_workspace_agent_not_ready
            FailureCode.WORKSPACE_CHECK_TIMEOUT -> R.string.agent_workspace_check_timeout
            FailureCode.WORKSPACE_PROJECT_PEER_UNCONFIRMED -> R.string.agent_project_peer_unconfirmed
            FailureCode.WORKSPACE_PROJECT_GRANT_UNSEEN -> R.string.agent_project_grant_unseen
            FailureCode.WORKSPACE_PROJECT_OWNER_MISSING -> R.string.agent_project_owner_missing
            FailureCode.WORKSPACE_PROJECT_WRITE_PENDING -> R.string.agent_project_write_pending
            FailureCode.WORKSPACE_PROJECT_REQUIRED -> R.string.agent_project_required
            FailureCode.WORKSPACE_PROJECT_AMBIGUOUS -> R.string.agent_project_ambiguous
            FailureCode.AGENT_NOT_UNIQUE -> R.string.agent_workspace_not_unique
            FailureCode.NATIVE_WORKSPACE_EXISTS -> R.string.agent_workspace_exists
            FailureCode.NETWORK_PERMISSION_DENIED -> R.string.provider_network_permission
            FailureCode.AUTHENTICATION_FAILED -> R.string.provider_authentication
            FailureCode.REMOTE_PROTOCOL_FAILED -> R.string.provider_protocol
            FailureCode.DESKTOP_RECEIPT_UNCONFIRMED -> R.string.agent_desktop_no_receipt
            FailureCode.REMOTE_STATE_UNKNOWN -> R.string.provider_request_unknown
            FailureCode.DOWNLOAD_FAILED, FailureCode.DOWNLOAD_PROTOCOL_FAILED, FailureCode.DOWNLOAD_CACHE_MISSING -> R.string.problem_download
            FailureCode.WORKER_START_FAILED, FailureCode.WORKER_IDENTITY_UNAVAILABLE,
            FailureCode.SDK_CONFIGURATION_FAILED, FailureCode.ADAPTER_FAILED -> R.string.problem_runtime
        }
}

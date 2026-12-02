package org.example.qvackeyboard.settings.panels

import org.example.qvackeyboard.keyboard.ProblemPresentation
import org.example.qvackeyboard.R
import org.example.qvackeyboard.core.FailureCode
import org.example.qvackeyboard.workflows.SessionProblem

/** Pairing failures need workspace recovery steps, never retired server/VPN setup. */
internal object WorkspaceSetupPresentation {
    fun message(code: FailureCode): Int = when (code) {
        FailureCode.DELEGATION_POLICY_REJECTED -> R.string.agent_native_policy_unconfirmed
        FailureCode.PROVIDER_CHANGED -> R.string.agent_native_changed
        FailureCode.PROVIDER_OFFLINE, FailureCode.CONNECTION_FAILED,
        FailureCode.HOST_LOOKUP_FAILED, FailureCode.TLS_FAILED -> R.string.agent_workspace_offline
        FailureCode.NETWORK_PERMISSION_DENIED -> R.string.agent_workspace_network_denied
        FailureCode.NETWORK_TIMEOUT -> R.string.agent_workspace_check_timeout
        FailureCode.AUTHENTICATION_FAILED -> R.string.agent_workspace_access_failed
        FailureCode.REMOTE_PROTOCOL_FAILED, FailureCode.INVALID_OUTPUT -> R.string.agent_workspace_check_failed
        else -> ProblemPresentation.message(SessionProblem.Failed(code))
    }
}

package org.example.qvackeyboard.wiring

import org.example.qvackeyboard.pairing.InvitationKind
import org.example.qvackeyboard.workflows.OutboundTextAuthorizer
import android.content.Context
import android.content.Intent
import org.example.qvackeyboard.peer.PeerAgentConnector
import org.example.qvackeyboard.workspaceqr.QrScanFormat
import org.example.qvackeyboard.workspaceqr.WorkspaceQr
import org.example.qvackeyboard.workflows.AgentConnector
import org.example.qvackeyboard.workflows.WorkspaceEnrollment

// Camera shape filtering is not approval: the guest's Core codec checks the
// exact workspace and member scope before joining anything.
internal fun createWorkspaceConnection(context: Context, review: OutboundTextAuthorizer): WorkspaceConnection {
    val adapter = PeerAgentConnector(context, review)
    return object : WorkspaceConnection {
        override val agent: AgentConnector = adapter
        override val enrollment: WorkspaceEnrollment = adapter
        override val invitationScanner = object : WorkspaceInvitationScanner {
            override fun createIntent(kind: InvitationKind) = WorkspaceQr.scanner(context,
                QrScanFormat(kind.prefix, MAX_INVITATION_LENGTH))
            override fun readResult(result: Intent?) = WorkspaceQr.take(result)
        }
    }
}

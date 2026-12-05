package org.example.qvackeyboard.wiring

import org.example.qvackeyboard.pairing.InvitationKind
import android.content.Intent
import org.example.qvackeyboard.workflows.AgentConnector
import org.example.qvackeyboard.workflows.WorkspaceEnrollment

/** Workspace admission and agent execution are separate from text-provider selection. */
internal interface WorkspaceConnection {
    val agent: AgentConnector
    val enrollment: WorkspaceEnrollment
    val invitationScanner: WorkspaceInvitationScanner
}

/** Android navigation and one-use scan handoff never become enrollment or agent authority. */
internal interface WorkspaceInvitationScanner {
    fun createIntent(kind: InvitationKind): Intent
    fun readResult(result: Intent?): String?
}

internal const val MAX_INVITATION_LENGTH = 16_384

internal val InvitationKind.prefix: String get() = when (this) {
    InvitationKind.WORKSPACE -> "qvac://workspace/"
    InvitationKind.ACCOUNT_DEVICE -> "qvac://device/"
}

/** Ephemeral QR contents. A value never grants authority or includes its secret in toString. */
internal class ScannedInvitation private constructor(val kind: InvitationKind, val text: String) {
    companion object {
        fun from(kind: InvitationKind, text: String?): ScannedInvitation? {
            if (text == null || text.length !in (kind.prefix.length + 1)..MAX_INVITATION_LENGTH ||
                !text.startsWith(kind.prefix, ignoreCase = true)) return null
            return ScannedInvitation(kind, text)
        }
    }
}

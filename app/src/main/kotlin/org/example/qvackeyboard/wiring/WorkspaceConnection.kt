package org.example.qvackeyboard.wiring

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

/** Request codes also identify results delivered after Android recreates Settings. */
internal enum class InvitationKind(val prefix: String, val requestCode: Int) {
    WORKSPACE("qvac://workspace/", 43),
    ACCOUNT_DEVICE("qvac://device/", 44);

    companion object {
        const val MAX_LENGTH = 16_384
        fun fromRequestCode(code: Int) = entries.singleOrNull { it.requestCode == code }
    }
}

/** Ephemeral QR contents. A value never grants authority or includes its secret in toString. */
internal class ScannedInvitation private constructor(val kind: InvitationKind, val text: String) {
    companion object {
        fun from(kind: InvitationKind, text: String?): ScannedInvitation? {
            if (text == null || text.length !in (kind.prefix.length + 1)..InvitationKind.MAX_LENGTH ||
                !text.startsWith(kind.prefix, ignoreCase = true)) return null
            return ScannedInvitation(kind, text)
        }
    }
}

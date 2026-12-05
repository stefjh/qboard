package org.example.qvackeyboard.pairing

import org.example.qvackeyboard.core.Outcome
import org.example.qvackeyboard.workflows.WorkspaceReview

internal enum class InvitationKind { WORKSPACE, ACCOUNT_DEVICE }

/** Each handle remains bound to one redemption when Settings is recreated. */
internal interface PairingOperation {
    val kind: InvitationKind
    suspend fun await(): Outcome<WorkspaceReview>
    suspend fun stop()
    fun forget()
}

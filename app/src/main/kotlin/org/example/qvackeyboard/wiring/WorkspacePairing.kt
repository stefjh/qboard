package org.example.qvackeyboard.wiring

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import org.example.qvackeyboard.core.Outcome
import org.example.qvackeyboard.workflows.WorkspaceReview
import org.example.qvackeyboard.workflows.WorkspaceReviewSource

/** Main-thread owner of single-use QR redemption. A recreated page observes the same operation. */
internal class WorkspacePairing(private val enrollment: WorkspaceReviewSource, private val scope: CoroutineScope) {
    class Operation(val kind: InvitationKind, val result: Deferred<Outcome<WorkspaceReview>>)
    var current: Operation? = null
        private set

    fun start(invitation: ScannedInvitation): Boolean {
        if (current?.result?.isCompleted == false) return false
        val result = scope.async(start = CoroutineStart.LAZY) {
            when (invitation.kind) {
                InvitationKind.WORKSPACE -> enrollment.join(invitation.text)
                InvitationKind.ACCOUNT_DEVICE -> enrollment.pairDevice(invitation.text)
            }
        }
        current = Operation(invitation.kind, result)
        result.start()
        return true
    }

    fun discard() {
        current?.result?.cancel()
        current = null
    }

    fun forget(expected: Operation?) {
        if (current === expected && expected?.result?.isCompleted == true) current = null
    }
}

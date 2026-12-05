package org.example.qvackeyboard.wiring

import org.example.qvackeyboard.pairing.InvitationKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.async
import org.example.qvackeyboard.pairing.PairingOperation
import org.example.qvackeyboard.core.Outcome
import org.example.qvackeyboard.workflows.WorkspaceReview
import org.example.qvackeyboard.workflows.WorkspaceReviewSource

/** Main-thread owner of single-use QR redemption. A recreated page observes the same operation. */
internal class WorkspacePairing(private val enrollment: WorkspaceReviewSource, private val scope: CoroutineScope) {
    private inner class Active(override val kind: InvitationKind, val job: Deferred<Outcome<WorkspaceReview>>) : PairingOperation {
        override suspend fun await() = job.await()
        override suspend fun stop() = job.cancelAndJoin()
        override fun forget() {
            if (active === this && job.isCompleted) active = null
        }
    }

    private var active: Active? = null
    val current: PairingOperation? get() = active

    fun start(invitation: ScannedInvitation): Boolean {
        if (active?.job?.isCompleted == false) return false
        val result = scope.async(start = CoroutineStart.LAZY) {
            when (invitation.kind) {
                InvitationKind.WORKSPACE -> enrollment.join(invitation.text)
                InvitationKind.ACCOUNT_DEVICE -> enrollment.pairDevice(invitation.text)
            }
        }
        active = Active(invitation.kind, result)
        result.start()
        return true
    }

    fun discard() {
        active?.job?.cancel()
        active = null
    }
}

package org.example.qvackeyboard.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.settings.state.AgentSetupController
import org.example.qvackeyboard.workflows.*
import org.example.qvackeyboard.wiring.WorkspacePairing
import org.example.qvackeyboard.wiring.InvitationKind

/** A fresh view can await the application operation without owning its job or
 * retaining its QR. Only the explicit Stop action cancels that operation. */
internal fun workspaceSetupController(
    owner: CoroutineScope,
    settings: AgentApprovalRepository,
    enrollment: WorkspaceReviewSource,
    disconnect: suspend () -> Outcome<WorkspaceRemoval>,
    pairing: WorkspacePairing,
    name: ApprovalName,
    hasScanNotice: Boolean,
): AgentSetupController {
    val operation = pairing.current
    return AgentSetupController(owner, settings, enrollment::inspect, disconnect, name, enrollment::discardIncompleteDevice,
        redeem = operation?.result?.let { it::await },
        hasScanNotice = hasScanNotice,
        linkDevice = operation?.kind == InvitationKind.ACCOUNT_DEVICE,
        stopPairing = { operation?.result?.cancelAndJoin() },
        releaseReview = { pairing.forget(operation) },
    )
}

package org.example.qvackeyboard.settings

import kotlinx.coroutines.CoroutineScope
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.settings.state.AgentSetupController
import org.example.qvackeyboard.workflows.*
import org.example.qvackeyboard.pairing.PairingOperation
import org.example.qvackeyboard.pairing.InvitationKind

/** A fresh view can await the application operation without owning its job or
 * retaining its QR. Only the explicit Stop action cancels that operation. */
internal fun workspaceSetupController(
    owner: CoroutineScope,
    settings: AgentApprovalRepository,
    enrollment: WorkspaceReviewSource,
    disconnect: suspend () -> Outcome<WorkspaceRemoval>,
    operation: PairingOperation?,
    name: ApprovalName,
    hasScanNotice: Boolean,
): AgentSetupController {
    return AgentSetupController(owner, settings, enrollment::inspect, disconnect, name, enrollment::discardIncompleteDevice,
        redeem = operation?.let { it::await },
        hasScanNotice = hasScanNotice,
        linkDevice = operation?.kind == InvitationKind.ACCOUNT_DEVICE,
        stopPairing = { operation?.stop() },
        releaseReview = { operation?.forget() },
    )
}

package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.ApprovalName
import org.example.qvackeyboard.core.Outcome

/** Consent applies to the membership that supplied this candidate, even after re-pairing with the same agent. */
interface WorkspaceReview {
    val inspection: WorkspaceInspection
    val candidate: AgentCandidate get() = inspection.candidate
    suspend fun approve(name: ApprovalName): Outcome<Unit>
}

interface WorkspaceReviewSource {
    suspend fun inspect(): Outcome<WorkspaceReview>
    suspend fun discardIncompleteDevice(): Outcome<Unit>
    suspend fun join(invitation: String): Outcome<WorkspaceReview>
    suspend fun pairDevice(invitation: String): Outcome<WorkspaceReview>
}

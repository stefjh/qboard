package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.Outcome

/** Audience metadata is for the approval screen. The saved policy digest binds the identities. */
data class WorkspaceInspection(val candidate: AgentCandidate, val otherMembers: Int? = null) {
    init { require(otherMembers == null || otherMembers in 0..127) }
}

/** Workspace membership is independent of camera presentation and permission to submit a transcript. */
interface WorkspaceEnrollment {
    suspend fun inspect(): Outcome<WorkspaceInspection>
    suspend fun join(invitation: String): Outcome<WorkspaceInspection>
    suspend fun pairDevice(invitation: String, target: AgentCandidate): Outcome<WorkspaceInspection>
    suspend fun discardDeviceReplica(): Outcome<Unit>
    suspend fun leave(): Outcome<WorkspaceRemoval>
}

/** Both outcomes confirm local erasure. Only an observed member departure acknowledges remote leave. */
enum class WorkspaceRemoval { LOCAL_ONLY, MEMBER_LEAVE_ACKNOWLEDGED }

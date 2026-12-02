package org.example.qvackeyboard.workflows

import kotlinx.coroutines.flow.StateFlow
import org.example.qvackeyboard.core.*

data class AgentApprovalState(val revision: Long = 0, val saved: Outcome<ApprovedAgent?>? = null,
    val deviceLinkRetryTarget: AgentCandidate? = null)

/** A saved grant is issued only after confirmed persistence; enrollment alone grants no input transfer. */
interface AgentApprovalRepository {
    val state: StateFlow<AgentApprovalState>
    fun approved(): ApprovedAgent?
    suspend fun load()
    fun preferencesFor(expected: ApprovedAgent): AgentPreferenceWriter
}

fun interface AgentPreferenceWriter {
    suspend fun save(timeout: RequestTimeoutSeconds, replies: AgentReplyPreferences): Outcome<Unit>
}

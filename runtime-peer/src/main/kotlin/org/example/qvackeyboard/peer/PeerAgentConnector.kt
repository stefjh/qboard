package org.example.qvackeyboard.peer

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withTimeout
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

/** Binds each approved exchange to the authenticated workspace identity. */
class PeerAgentConnector(private val context: Context, private val review: OutboundTextAuthorizer) : AgentConnector, WorkspaceEnrollment {
    private val prompt by lazy {
        val frames = context.assets.open("qboard-prompt-frames.json").bufferedReader().use { it.readText() }
        DesktopPrompt(frames)
    }

    override suspend fun open(endpoint: EndpointId, budgetMillis: Long, mode: AgentConversationMode): Outcome<AgentExchange> =
        connect(endpoint, budgetMillis, mode)

    override suspend fun inspect(): Outcome<WorkspaceInspection> = nativeRequest(PeerPurpose.NATIVE_CHECK, null, 65_000) {
        PeerProtocol.workspaceInspection(it)
    }

    override suspend fun join(invitation: String): Outcome<WorkspaceInspection> = nativeRequest(PeerPurpose.NATIVE_JOIN, invitation, 120_000) {
        PeerProtocol.workspaceInspection(it)
    }

    override suspend fun pairDevice(invitation: String, target: AgentCandidate): Outcome<WorkspaceInspection> =
        nativeRequest(PeerPurpose.NATIVE_DEVICE, invitation, 120_000, target, decode = PeerProtocol::workspaceInspection)

    override suspend fun leave(): Outcome<WorkspaceRemoval> =
        nativeRequest(PeerPurpose.NATIVE_LEAVE, null, 35_000, decode = PeerProtocol::removal)

    override suspend fun discardDeviceReplica(): Outcome<Unit> = nativeRequest(
        PeerPurpose.NATIVE_LEAVE, null, 35_000, request = { PeerProtocol.localLeaveFrame("discard-device") },
    ) { PeerProtocol.nativeStatus(it, "device-discarded") }

    private suspend fun <T> nativeRequest(purpose: PeerPurpose, invite: String?, budget: Long, target: AgentCandidate? = null,
        request: () -> String = { PeerProtocol.nativeRequest(purpose, invite, target) }, decode: (String) -> T): Outcome<T> {
        val link = WorkspaceWorkerLink(context)
        val operation = purpose.guestMode.replace('-', '_').uppercase(java.util.Locale.ROOT)
        var ready = false
        Log.i("QBoardWorkspace", "${operation}_STARTED")
        val result = try { withTimeout(budget) {
            // No Core or network work runs before this handshake, so it has a
            // short, separate deadline from workspace admission/replication.
            withTimeout(10_000) { PeerProtocol.nativeStatus(link.start(budget, purpose), "ready") }
            ready = true
            Log.i("QBoardWorkspace", "${operation}_WORKER_READY")
            Outcome.Success(decode(link.execute(request())))
        } } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Outcome.Failed(when {
                !ready -> FailureCode.WORKSPACE_WORKER_START_FAILED
                purpose in setOf(PeerPurpose.NATIVE_JOIN, PeerPurpose.NATIVE_DEVICE) -> FailureCode.WORKSPACE_ADMISSION_TIMEOUT
                else -> FailureCode.WORKSPACE_CHECK_TIMEOUT
            })
        } catch (cancelled: CancellationException) {
            Log.i("QBoardWorkspace", "${operation}_CANCELLED"); throw cancelled
        }
        catch (failure: PeerWireFailure) { Outcome.Failed(failure.code) }
        catch (_: Exception) { Outcome.Failed(if (ready) FailureCode.REMOTE_PROTOCOL_FAILED else FailureCode.WORKSPACE_WORKER_START_FAILED) }
        finally { link.close() }
        when (result) {
            is Outcome.Success -> Log.i("QBoardWorkspace", "${operation}_COMPLETED")
            is Outcome.Failed -> Log.w("QBoardWorkspace", "${operation}_FAILED ${result.code.name}")
        }
        return result
    }

    private suspend fun connect(endpoint: EndpointId, budget: Long, mode: AgentConversationMode): Outcome<AgentExchange> {
        val link = WorkspaceWorkerLink(context)
        try {
            val exchange = openOwnedPeer(link::close, budget) { remainingBudget ->
                // Starting the guest and confirming the saved workspace precede any transcript transfer.
                // Reserve the longer, user-configurable wait for the actual desktop task.
                val hello = withTimeoutOrNull(minOf(35_000L, remainingBudget())) {
                    link.start(budget, if (mode == AgentConversationMode.FRESH) PeerPurpose.NATIVE_FRESH else PeerPurpose.NATIVE_AGENT)
                } ?: throw PeerWireFailure(FailureCode.WORKSPACE_CHECK_TIMEOUT)
                val (metadata, savedChat) = PeerProtocol.agentGreeting(hello)
                if (metadata.endpoint != endpoint) return@openOwnedPeer null
                ReviewedPeerExchange(metadata, savedChat, review, prompt, Dispatchers.Main.immediate, remainingBudget,
                    close = link::close,
                    send = { packet, progress ->
                        val reply = link.execute(packet, progress)
                        PeerProtocol.agentAnswer(reply) { code, sdkCode ->
                            val detail = sdkCode?.let { " CORE_CODE=$it" }.orEmpty()
                            Log.w("QBoardWorkspace", "DRAFT_FAILED ${code.name}$detail")
                        }
                    })
            } ?: return Outcome.Failed(FailureCode.PROVIDER_CHANGED)
            return Outcome.Success(exchange)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: PeerWireFailure) { return Outcome.Failed(failure.code) }
        catch (_: IllegalArgumentException) { return Outcome.Failed(FailureCode.REMOTE_PROTOCOL_FAILED) }
        catch (_: Exception) { return Outcome.Failed(FailureCode.PROVIDER_OFFLINE) }
    }
}

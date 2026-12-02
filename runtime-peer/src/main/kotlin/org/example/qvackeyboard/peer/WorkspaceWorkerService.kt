package org.example.qvackeyboard.peer

import org.example.qvackeyboard.workflows.AgentDelivery
import org.example.qvackeyboard.workflows.WorkspaceRemoval
import android.Manifest
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.produceIn
import to.holepunch.bare.kit.Ipc
import to.holepunch.bare.kit.Worklet
import kotlinx.serialization.json.*

/** A non-exported, separately hosted worker. One caller owns one stream; no phone HTTP server. */
class WorkspaceWorkerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val messenger = Messenger(Handler(Looper.getMainLooper(), ::receive))
    private class Owned(val id: Int, val recipient: Messenger, val input: CompletableDeferred<String>, val job: Job)
    private var owned: Owned? = null
    override fun onBind(intent: Intent): IBinder = messenger.binder
    override fun onUnbind(intent: Intent): Boolean { owned?.job?.cancel(); return false }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun receive(message: Message): Boolean {
        if (message.sendingUid != Process.myUid()) return true
        val recipient = message.replyTo ?: return true
        val current = owned
        if (message.what != PeerProtocol.START) {
            if (current?.id != message.arg1 || current.recipient.binder != recipient.binder) return true
            when (message.what) {
                PeerProtocol.CANCEL -> current.job.cancel()
                PeerProtocol.EXECUTE -> {
                    val body = message.data.getString(PeerProtocol.BODY)?.takeIf {
                        it.toByteArray(Charsets.UTF_8).size <= PeerProtocol.MAX_FRAME
                    }
                    if (body == null || !current.input.complete(body)) {
                        reply(recipient, current.id, failed("INVALID_REQUEST")); current.job.cancel()
                    }
                }
                else -> { reply(recipient, current.id, failed("INVALID_REQUEST")); current.job.cancel() }
            }
            return true
        }
        if (current?.job?.isCompleted == false) { reply(recipient, message.arg1, failed("RUNTIME_BUSY")); return true }
        val budget = message.data.getLong(PeerProtocol.BUDGET)
        val purpose = PeerPurpose.entries.singleOrNull { it.wire == message.data.getString(PeerProtocol.PURPOSE) }
        if (purpose == null || budget !in 1..PeerProtocol.MAX_BUDGET_MILLIS) {
            reply(recipient, message.arg1, failed("INVALID_REQUEST")); return true
        }
        if (purpose != PeerPurpose.NATIVE_LEAVE && !networkAllowed()) {
            reply(recipient, message.arg1, failed("NETWORK_PERMISSION_DENIED")); return true
        }
        val id = message.arg1
        val input = CompletableDeferred<String>()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val death = IBinder.DeathRecipient { Handler(Looper.getMainLooper()).post { owned?.takeIf { it.id == id }?.job?.cancel() } }
            try {
                recipient.binder.linkToDeath(death, 0)
                withTimeout(budget) {
                    run(budget, purpose, input, { reply(recipient, id, it) }) { stage ->
                        android.util.Log.i("QBoardWorkspace", "DRAFT_${stage.name}")
                        reply(recipient, id, stage.name, PeerProtocol.PROGRESS)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { reply(recipient, id, failed("PROVIDER_OFFLINE")) }
            finally { try { recipient.binder.unlinkToDeath(death, 0) } catch (_: java.util.NoSuchElementException) { }
                if (owned?.id == id) owned = null }
        }
        owned = Owned(id, recipient, input, job); job.start()
        return true
    }

    private fun networkAllowed() = checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED

    private suspend fun run(budget: Long, purpose: PeerPurpose, input: Deferred<String>, send: (String) -> Unit,
        progress: (AgentDelivery) -> Unit) {
        val pairing = WorkspacePairingFiles(noBackupFilesDir.toPath())
        val empty = try {
            withContext(Dispatchers.IO) { pairing.finishPendingErase(); pairing.absent() }
        } catch (_: IOException) { send(failed("STORAGE_FAILED")); return }
        // A saved-workspace check must never bootstrap a fresh Core identity.
        if (empty && (purpose == PeerPurpose.NATIVE_CHECK || purpose.isAgentTurn)) {
            send(failed("WORKSPACE_INVITE_REQUIRED"))
            return
        }
        if (purpose == PeerPurpose.NATIVE_LEAVE) {
            // No erase intent exists until the caller explicitly sends the leave command.
            send(PeerProtocol.localLeaveFrame("ready"))
            val body = input.await()
            if (body == PeerProtocol.localLeaveFrame("discard-device")) {
                try {
                    withContext(Dispatchers.IO) { pairing.discardDevice() }
                    send(PeerProtocol.localLeaveFrame("device-discarded"))
                } catch (_: IOException) { send(failed("STORAGE_FAILED")) }
                return
            }
            if (body != PeerProtocol.nativeRequest(purpose)) { send(failed("INVALID_REQUEST")); return }
            val confirmed = try {
                pairing.forget {
                    networkAllowed() && withTimeoutOrNull(minOf(budget, 15_000L)) {
                        try {
                            val receipt = exchangeGuest(pairing, purpose, budget, progress) { hello ->
                                PeerProtocol.nativeStatus(hello, "ready")
                                body
                            }
                            PeerProtocol.removal(receipt) == WorkspaceRemoval.MEMBER_LEAVE_ACKNOWLEDGED
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { false }
                    } == true
                }
            } catch (_: IOException) { send(failed("STORAGE_FAILED")); return }
            send(PeerProtocol.localLeaveFrame("left", confirmed))
            return
        }
        send(exchangeGuest(pairing, purpose, budget, progress) { hello ->
            send(hello)
            input.await()
        })
    }

    /** The IPC coroutine owns its reader and shuts down the worklet before returning its receipt. */
    private suspend fun exchangeGuest(pairing: WorkspacePairingFiles, purpose: PeerPurpose, budget: Long,
        progress: (AgentDelivery) -> Unit, request: suspend (String) -> String): String =
        Worklet(this).use { worker ->
            val asset = "qboard-native-agent.bundle"
            // This is the direct Bare.IPC channel, not the stow protocol
            // used by the inference SDK. The guest wire format is unchanged.
            Ipc(worker).use ipc@{ channel ->
                worker.start(asset, arguments = listOf(pairing.member.toString(), purpose.guestMode, budget.toString()))
                // One collector with backpressure. Its owned lifetime also
                // covers the bounded cancel exchange after the request job ends.
                val reader = SupervisorJob()
                val incoming = channel.data.buffer(Channel.RENDEZVOUS).produceIn(CoroutineScope(Dispatchers.Default + reader))
                var ready = false; var submitted = false; var written = false; var terminal = false
                try {
                    val hello = Json.parseToJsonElement(readWorkspaceFrame(incoming::receive)).jsonObject
                    if (hello["type"]?.jsonPrimitive?.content !in setOf("hello", "ready")) return@ipc hello.toString()
                    ready = true
                    val body = request(hello.toString())
                    submitted = true
                    channel.write(workspaceFrame(body))
                    written = true
                    val answer = if (!purpose.isAgentTurn) readWorkspaceFrame(incoming::receive) else {
                        val seen = mutableSetOf<AgentDelivery>()
                        readWorkspaceResponse(incoming::receive) { frame ->
                            val stage = PeerProtocol.agentProgress(frame)
                            if (stage != null) {
                                require(seen.add(stage))
                                progress(stage)
                            }
                            stage == null
                        }
                    }
                    terminal = true
                    answer
                } finally {
                    withContext(NonCancellable) {
                        try {
                            if (!terminal && (written || ready && !submitted)) try { withTimeout(1500) {
                                channel.write(workspaceFrame(PeerProtocol.cancelFrame()))
                                if (!submitted) readWorkspaceFrame(incoming::receive) else delay(50)
                            } } catch (_: Exception) { /* Best effort; never claim the desktop stopped. */ }
                        } finally {
                            incoming.cancel()
                            try { channel.close() } finally { reader.cancelAndJoin() }
                        }
                    }
                }
            }
        }

    private fun failed(code: String) = "{\"v\":${PeerProtocol.VERSION},\"type\":\"failed\",\"code\":\"$code\"}"
    private fun reply(target: Messenger, id: Int, body: String, kind: Int = PeerProtocol.REPLY) {
        try { target.send(Message.obtain(null, kind).apply { arg1 = id; data = Bundle().apply { putString(PeerProtocol.BODY, body) } }) }
        catch (_: RemoteException) { owned?.takeIf { it.id == id }?.job?.cancel() }
    }
}

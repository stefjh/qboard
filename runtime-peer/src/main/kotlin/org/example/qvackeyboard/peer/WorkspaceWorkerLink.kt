package org.example.qvackeyboard.peer

import org.example.qvackeyboard.workflows.AgentDelivery
import android.content.*
import android.os.*
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

/** Public adapter facade. All native work remains in the private worker service. */
internal class WorkspaceWorkerLink(private val context: () -> Context) {
    constructor(context: Context) : this({ context })
    companion object { private val ids = AtomicInteger() }
    private val id = ids.incrementAndGet()
    private var registered = false
    private var progress: ((AgentDelivery) -> Unit)? = null
    private var closed = false
    private var broken = false
    private var endpoint: Messenger? = null
    private var binding: CancellableContinuation<Unit>? = null
    private var pending: CancellableContinuation<String>? = null
    private val replies by lazy { Messenger(Handler(Looper.getMainLooper()) { message ->
        if (closed || broken || message.sendingUid != android.os.Process.myUid() || message.arg1 != id) return@Handler true
        if (message.what == PeerProtocol.PROGRESS && pending?.isActive == true) {
            val stage = message.data.getString(PeerProtocol.BODY)
            AgentDelivery.entries.firstOrNull { it.name == stage }?.let { progress?.invoke(it) }
        }
        if (message.what == PeerProtocol.REPLY) {
            val waiting = pending; pending = null
            val value = message.data.getString(PeerProtocol.BODY)
            if (waiting?.isActive == true) {
                if (value == null || value.toByteArray(Charsets.UTF_8).size > PeerProtocol.MAX_FRAME)
                    waiting.resumeWithException(IOException("Invalid peer frame"))
                else waiting.resume(value)
            }
        }
        true
    }) }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (closed || broken) return
            endpoint = Messenger(binder)
            binding?.takeIf { it.isActive }?.resume(Unit); binding = null
        }
        override fun onServiceDisconnected(name: ComponentName) = died()
        override fun onBindingDied(name: ComponentName) = died()
        override fun onNullBinding(name: ComponentName) = died()
    }
    private fun died() {
        broken = true; endpoint = null
        binding?.takeIf { it.isActive }?.resumeWithException(IOException("Peer worker unavailable")); binding = null
        pending?.takeIf { it.isActive }?.resumeWithException(IOException("Peer worker unavailable")); pending = null
    }
    suspend fun start(budget: Long, purpose: PeerPurpose): String = withContext(Dispatchers.Main.immediate) {
        require(budget in 1..PeerProtocol.MAX_BUDGET_MILLIS)
        suspendCancellableCoroutine<Unit> { waiting ->
            binding = waiting
            val host = context()
            registered = host.bindService(Intent(host, WorkspaceWorkerService::class.java), connection, Context.BIND_AUTO_CREATE)
            if (!registered) { binding = null; waiting.resumeWithException(IOException("Peer worker not bound")) }
        }
        call(PeerProtocol.START, Bundle().apply {
            putLong(PeerProtocol.BUDGET, budget)
            putString(PeerProtocol.PURPOSE, purpose.wire)
        })
    }
    suspend fun execute(body: String, onProgress: ((AgentDelivery) -> Unit)? = null): String = withContext(Dispatchers.Main.immediate) {
        progress = onProgress
        try { call(PeerProtocol.EXECUTE, Bundle().apply { putString(PeerProtocol.BODY, body) }) }
        finally { progress = null }
    }
    private suspend fun call(command: Int, data: Bundle): String = suspendCancellableCoroutine { waiting ->
        check(!closed && !broken && pending == null)
        pending = waiting
        try { checkNotNull(endpoint).send(Message.obtain(null, command).apply { arg1 = id; replyTo = replies; this.data = data }) }
        catch (_: Exception) { pending = null; waiting.resumeWithException(IOException("Peer worker send failed")) }
    }
    private fun sendCancel() {
        try { endpoint?.send(Message.obtain(null, PeerProtocol.CANCEL).apply { arg1 = id; replyTo = replies }) }
        catch (_: RemoteException) { /* Local insertion is already revoked; remote stop remains unknown. */ }
    }
    suspend fun close() = withContext(NonCancellable + Dispatchers.Main.immediate) {
        if (!closed) {
            // A bare cancel() here would resolve to CoroutineScope.cancel and
            // replace even a successful reply with a CancellationException.
            sendCancel(); closed = true
            pending?.cancel(); pending = null; binding?.cancel(); binding = null
            endpoint = null
            if (registered) { context().unbindService(connection); registered = false }
        }
    }
}

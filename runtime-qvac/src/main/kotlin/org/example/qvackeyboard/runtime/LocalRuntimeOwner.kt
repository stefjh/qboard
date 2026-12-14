package org.example.qvackeyboard.runtime

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.example.qvackeyboard.core.*

/** Shared local lifecycle; future text generation must reuse this owner, not start another worker. */
internal fun interface RuntimeConnection {
    suspend fun shutdown()
    fun isAlive(): Boolean = true
}

internal data class SpeechLoadKey(val model: ApprovedSpeechModel, val language: String?)
internal class SpeechKeepAlive(
    val scope: CoroutineScope,
    val elapsedMillis: () -> Long,
    val canRetain: () -> Boolean,
    val durationMillis: Long = 120_000L,
)

internal class LocalRuntimeOwner<C : RuntimeConnection>(
    private val factory: suspend (claimPartial: (RuntimeConnection) -> Unit) -> C,
    private val keepAlive: SpeechKeepAlive? = null,
    private val reportEviction: (SpeechEviction) -> Unit = {},
) {
    private val lock = Any()
    private val mutableState = MutableStateFlow(LocalRuntimeState.IDLE)
    val state = mutableState.asStateFlow()

    private sealed interface Ownership
    private data object Idle : Ownership
    private class Warm<C : RuntimeConnection>(val connection: C, val key: SpeechLoadKey, val modelId: String,
        val deadline: Long) : Ownership {
        var expiry: Job? = null
    }
    private class Running(val token: Any, val job: Job?, var resource: RuntimeConnection?) : Ownership {
        var eviction: SpeechEviction? = null
    }
    private class Cleaning(val resource: RuntimeConnection, val eviction: SpeechEviction?) : Ownership {
        var waiter: CompletableDeferred<Unit>? = null
    }
    private class Reserved(val waiter: CompletableDeferred<Unit>) : Ownership
    private class Blocked(val resource: RuntimeConnection) : Ownership

    private var ownership: Ownership = Idle
    private var cancelling = false

    /** Acquire lazily: rejected/missing models must not start a native worker. */
    inner class Lease internal constructor(private val job: Job?) {
        private val token = Any()
        private var previous: Warm<C>? = null
        private var opened: C? = null
        private var loadedSpeech: Pair<SpeechLoadKey, String>? = null

        private fun running(): Running = (ownership as Running).also { check(it.token === token) }

        @Suppress("UNCHECKED_CAST")
        internal fun start(): FailureCode? {
            if (cancelling) return FailureCode.RUNTIME_BUSY
            when (val current = ownership) {
                is Blocked -> return FailureCode.RUNTIME_STUCK
                Idle -> ownership = Running(token, job, null)
                is Warm<*> -> {
                    previous = current as Warm<C>
                    current.expiry?.cancel()
                    ownership = Running(token, job, current.connection)
                }
                else -> return FailureCode.RUNTIME_BUSY
            }
            return null
        }

        internal fun claim(resource: RuntimeConnection) = synchronized(lock) {
            val current = running()
            check(current.resource == null)
            current.resource = resource
        }

        internal suspend fun connection(): C {
            opened?.let { return it }
            synchronized(lock) { mutableState.value = LocalRuntimeState.LOADING }
            return factory(::claim).also {
                synchronized(lock) { running().resource = it }
                opened = it
            }
        }

        internal suspend fun speech(
            key: SpeechLoadKey, onReuse: () -> Unit = {}, open: suspend (suspend () -> C) -> C, load: suspend (C) -> String,
        ): Pair<C, String> {
            val retained = previous
            val policy = keepAlive
            if (retained != null && policy != null && retained.key == key &&
                policy.elapsedMillis() < retained.deadline && canRetain(policy, retained.connection)
            ) {
                val reused = synchronized(lock) {
                    if (running().eviction != null) false else {
                        previous = null
                        opened = retained.connection
                        loadedSpeech = key to retained.modelId
                        true
                    }
                }
                if (reused) {
                    onReuse()
                    return retained.connection to retained.modelId
                }
            }
            discardPrevious()
            val connection = open(::connection)
            return (connection to load(connection)).also { loadedSpeech = key to it.second }
        }

        internal suspend fun discardPrevious() {
            val retained = previous ?: return
            previous = null
            stopOwned(retained.connection)
        }

        /** Keep the request lease while fencing off SDK writers from an earlier process. */
        internal suspend fun stopConnection() {
            val connection = checkNotNull(opened)
            opened = null
            loadedSpeech = null
            stopOwned(connection)
        }

        private suspend fun stopOwned(resource: RuntimeConnection) {
            synchronized(lock) {
                check(running().resource === resource)
                mutableState.value = LocalRuntimeState.UNLOADING
            }
            withContext(NonCancellable) {
                var terminated = false
                try {
                    resource.shutdown()
                    terminated = true
                } finally {
                    synchronized(lock) {
                        if (terminated) running().resource = null
                        else publish(Blocked(resource), LocalRuntimeState.BLOCKED)
                    }
                }
            }
        }

        internal fun processing() = synchronized(lock) {
            running()
            mutableState.value = LocalRuntimeState.PROCESSING
        }

        internal suspend fun finish(retain: Boolean): Boolean {
            val candidate = if (retain) retentionCandidate() else null
            val cleanup = synchronized(lock) {
                if (ownership is Blocked) return false
                val current = running()
                if (candidate != null && current.eviction == null && !cancelling) {
                    candidate.expiry = expiryJob(candidate)
                    publish(candidate, LocalRuntimeState.IDLE)
                    null
                } else {
                    prepareCleanup(current.resource, current.eviction.takeUnless { cancelling })
                }
            }
            candidate?.expiry?.start()
            return cleanup == null || clean(cleanup)
        }

        private fun retentionCandidate(): Warm<C>? {
            val policy = keepAlive ?: return null
            val connection = opened ?: return null
            val (key, id) = loadedSpeech ?: return null
            if (!canRetain(policy, connection)) return null
            return Warm(connection, key, id, policy.elapsedMillis() + policy.durationMillis)
        }
    }

    private fun publish(next: Ownership, status: LocalRuntimeState) {
        ownership = next
        mutableState.value = status
    }

    private suspend fun admit(lease: Lease): FailureCode? {
        val waiter = synchronized(lock) {
            val current = ownership
            if (cancelling || current !is Cleaning || current.eviction == null || current.waiter != null) {
                return lease.start()
            }
            CompletableDeferred<Unit>().also { current.waiter = it }
        }
        try {
            waiter.await()
            currentCoroutineContext().ensureActive()
            return synchronized(lock) {
                if ((ownership as? Reserved)?.waiter === waiter) publish(Idle, LocalRuntimeState.IDLE)
                lease.start()
            }
        } finally {
            synchronized(lock) {
                when (val current = ownership) {
                    is Cleaning -> if (current.waiter === waiter) current.waiter = null
                    is Reserved -> if (current.waiter === waiter) publish(Idle, LocalRuntimeState.IDLE)
                    else -> Unit
                }
            }
        }
    }

    suspend fun <T> execute(speech: Boolean = false, block: suspend (Lease) -> Outcome<T>): Outcome<T> {
        val lease = Lease(currentCoroutineContext()[Job])
        admit(lease)?.let { return Outcome.Failed(it) }
        var result: Outcome<T>
        var retain = false
        val terminated: Boolean
        try {
            if (!speech) lease.discardPrevious()
            result = block(lease)
            currentCoroutineContext().ensureActive()
            retain = speech && result is Outcome.Success
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            result = Outcome.Failed(FailureCode.DEADLINE_EXCEEDED)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: RuntimeStepFailure) { result = Outcome.Failed(failure.code) }
        catch (_: Exception) { result = Outcome.Failed(FailureCode.ADAPTER_FAILED) }
        finally { terminated = withContext(NonCancellable) { lease.finish(retain) } }
        return if (terminated) result else Outcome.Failed(FailureCode.RUNTIME_STUCK)
    }

    private fun canRetain(policy: SpeechKeepAlive, connection: C): Boolean = try {
        policy.canRetain() && connection.isAlive()
    } catch (_: Exception) {
        false
    }

    private fun expiryJob(retained: Warm<C>): Job {
        val policy = checkNotNull(keepAlive)
        return policy.scope.launch(start = CoroutineStart.LAZY) {
            delay(policy.durationMillis)
            withContext(NonCancellable) {
                val cleanup = synchronized(lock) {
                    if (ownership !== retained) return@withContext
                    prepareCleanup(retained.connection, SpeechEviction.TIMEOUT)
                }
                cleanup?.let { clean(it) }
            }
        }
    }

    fun evictWarmSpeech(reason: SpeechEviction = SpeechEviction.CONFIGURATION) {
        val scope = keepAlive?.scope ?: return
        val cleanup = synchronized(lock) {
            when (val current = ownership) {
                is Running -> {
                    if (current.eviction == null) current.eviction = reason
                    null
                }
                is Warm<*> -> {
                    current.expiry?.cancel()
                    prepareCleanup(current.connection, reason)
                }
                else -> null
            }
        }
        if (cleanup != null) scope.launch(start = CoroutineStart.UNDISPATCHED) { clean(cleanup) }
    }

    suspend fun cancelAndUnload(): Outcome<Unit> {
        val job = synchronized(lock) {
            if (cancelling) return Outcome.Failed(FailureCode.RUNTIME_BUSY)
            cancelling = true
            (ownership as? Running)?.job
        }
        return try {
            job?.cancelAndJoin()
            unload(explicitCancellation = true)
        } finally { synchronized(lock) { cancelling = false } }
    }

    suspend fun unload(): Outcome<Unit> = unload(explicitCancellation = false)

    private suspend fun unload(explicitCancellation: Boolean): Outcome<Unit> {
        val cleanup = synchronized(lock) {
            if (cancelling && !explicitCancellation) return Outcome.Failed(FailureCode.RUNTIME_BUSY)
            val resource = when (val current = ownership) {
                Idle -> return Outcome.Success(Unit)
                is Warm<*> -> {
                    current.expiry?.cancel()
                    current.connection
                }
                is Blocked -> current.resource
                else -> return Outcome.Failed(FailureCode.RUNTIME_BUSY)
            }
            checkNotNull(prepareCleanup(resource))
        }
        return if (clean(cleanup)) Outcome.Success(Unit) else Outcome.Failed(FailureCode.RUNTIME_STUCK)
    }

    private fun prepareCleanup(resource: RuntimeConnection?, eviction: SpeechEviction? = null): Cleaning? {
        if (resource == null) {
            publish(Idle, LocalRuntimeState.IDLE)
            return null
        }
        return Cleaning(resource, eviction).also { publish(it, LocalRuntimeState.UNLOADING) }
    }

    /** Keep ownership across failures until an explicit unload confirms termination. */
    private suspend fun clean(cleanup: Cleaning): Boolean = withContext(NonCancellable) {
        var terminated = false
        try {
            cleanup.eviction?.let { reason ->
                try { reportEviction(reason) } catch (_: Exception) { /* Observability cannot stop shutdown. */ }
            }
            cleanup.resource.shutdown()
            terminated = true
        } catch (_: Exception) {
            // Publish the blocked resource below, including on an unconfirmed disconnect.
        } finally {
            val waiter = synchronized(lock) {
                check(ownership === cleanup)
                val waiter = cleanup.waiter
                when {
                    !terminated -> publish(Blocked(cleanup.resource), LocalRuntimeState.BLOCKED)
                    waiter != null -> publish(Reserved(waiter), LocalRuntimeState.UNLOADING)
                    else -> publish(Idle, LocalRuntimeState.IDLE)
                }
                waiter
            }
            waiter?.complete(Unit)
        }
        terminated
    }
}

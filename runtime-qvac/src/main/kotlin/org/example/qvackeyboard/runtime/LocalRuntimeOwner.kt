package org.example.qvackeyboard.runtime

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import org.example.qvackeyboard.core.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Shared local lifecycle; future text generation must reuse this owner, not start another worker. */
internal fun interface RuntimeConnection { suspend fun shutdown() }

internal class LocalRuntimeOwner<C : RuntimeConnection>(
    private val factory: suspend (claimPartial: (RuntimeConnection) -> Unit) -> C,
) {
    private val lock = Mutex()
    private val mutableState = MutableStateFlow(LocalRuntimeState.IDLE)
    val state = mutableState.asStateFlow()
    private val unloadingRequested = AtomicBoolean(false)
    private val running = AtomicReference<Job?>(null)
    private var owned: RuntimeConnection? = null

    /** Acquire lazily: rejected/missing models must not start a native worker. */
    inner class Lease internal constructor() {
        private var valid = true
        private var opened: C? = null
        internal fun invalidate() { valid = false }
        /** Imports also own blocking resources, even though they must never open an SDK worker. */
        internal fun claim(resource: RuntimeConnection) {
            check(valid && owned == null)
            owned = resource
        }
        internal suspend fun connection(): C {
            check(valid)
            opened?.let { return it }
            check(owned == null)
            mutableState.value = LocalRuntimeState.LOADING
            val connection = factory { partial ->
                // Adopt immediately after obtaining a worker, before configuring it.
                // A failed or cancelled factory cannot leave the owner appearing idle.
                check(valid && owned == null)
                owned = partial
            }
            owned = connection
            opened = connection
            return connection
        }
        internal fun processing() { check(valid); mutableState.value = LocalRuntimeState.PROCESSING }
    }

    suspend fun <T> execute(block: suspend (Lease) -> Outcome<T>): Outcome<T> {
        if (unloadingRequested.get() || !lock.tryLock()) return Outcome.Failed(FailureCode.RUNTIME_BUSY)
        // Refusal is not consent to retry a failed shutdown. Only explicit unload
        // may recover an unconfirmed worker; do not enter the cleanup-finally below.
        if (state.value == LocalRuntimeState.BLOCKED) {
            lock.unlock()
            return Outcome.Failed(FailureCode.RUNTIME_STUCK)
        }
        running.set(currentCoroutineContext()[Job])
        var result: Outcome<T>
        val cleanupBlocked: Boolean
        val lease = Lease()
        try {
            result = block(lease)
            currentCoroutineContext().ensureActive()
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            result = Outcome.Failed(FailureCode.DEADLINE_EXCEEDED)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: RuntimeStepFailure) { result = Outcome.Failed(failure.code) }
        catch (_: Exception) { result = Outcome.Failed(FailureCode.ADAPTER_FAILED) }
        finally {
            lease.invalidate()
            try {
                withContext(NonCancellable) { cleanup() }
                cleanupBlocked = state.value == LocalRuntimeState.BLOCKED
            }
            finally {
                // Even an unexpected fatal shutdown must not retain the execution
                // lock or make a still-owned connection eligible for another load.
                running.set(null)
                lock.unlock()
            }
        }
        return if (cleanupBlocked) Outcome.Failed(FailureCode.RUNTIME_STUCK) else result
    }

    suspend fun cancelAndUnload(): Outcome<Unit> {
        if (!unloadingRequested.compareAndSet(false, true)) return Outcome.Failed(FailureCode.RUNTIME_BUSY)
        return try { running.get()?.cancelAndJoin(); unload() }
        finally { unloadingRequested.set(false) }
    }

    suspend fun unload(): Outcome<Unit> {
        if (!lock.tryLock()) return Outcome.Failed(FailureCode.RUNTIME_BUSY)
        return try {
            withContext(NonCancellable) { cleanup() }
            if (state.value == LocalRuntimeState.BLOCKED) Outcome.Failed(FailureCode.RUNTIME_STUCK) else Outcome.Success(Unit)
        } finally { lock.unlock() }
    }

    /** Native cleanup acknowledgment is mandatory; a disconnected transport alone is insufficient. */
    private suspend fun cleanup() {
        val connection = owned ?: run {
            if (state.value != LocalRuntimeState.BLOCKED) mutableState.value = LocalRuntimeState.IDLE
            return
        }
        mutableState.value = LocalRuntimeState.UNLOADING
        try {
            connection.shutdown()
            owned = null
            mutableState.value = LocalRuntimeState.IDLE
        } catch (_: Exception) { mutableState.value = LocalRuntimeState.BLOCKED }
        finally {
            // A failed shutdown, including a fatal throwable, never relinquishes
            // ownership. Both normal execution and explicit unload use this rule.
            if (owned != null) mutableState.value = LocalRuntimeState.BLOCKED
        }
    }
}

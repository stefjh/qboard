package org.example.qvackeyboard.runtime

import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.ModelImportSource

/** A provider may ignore interruption, and even closing it may block. Keep both threads owned
 * until they acknowledge exit; cancellation alone must never admit a second model operation. */
internal class OwnedModelImport(
    private val source: ModelImportSource,
    private val cleanupMillis: Long,
    private val copy: (InputStream, OwnedModelImport) -> Outcome<Unit>,
    private val finished: () -> Unit,
) : RuntimeConnection {
    private val gate = Any()
    private val started = AtomicBoolean()
    private enum class State { COPYING, CANCELLED, PUBLISHING }
    private val state = AtomicReference(State.COPYING)
    private val result = CompletableDeferred<Outcome<Unit>>()
    private val workerDone = CompletableDeferred<Unit>()
    private class Closing {
        val done = CompletableDeferred<Unit>()
        // Thread completion is insufficient: only a normal close return confirms release.
        @Volatile var failed = true
        lateinit var thread: Thread
    }
    private var closing: Closing? = null
    private val worker = Thread({
        val outcome = try {
            checkActive()
            source.open().use { input -> checkActive(); copy(input, this) }
        } catch (_: Exception) { Outcome.Failed(FailureCode.STORAGE_FAILED) }
        finally {
            closeSource()
            finished()
            workerDone.complete(Unit)
        }
        result.complete(outcome)
    }, "QBoard-model-import").apply { isDaemon = true }

    init { require(cleanupMillis > 0) }

    suspend fun execute(): Outcome<Unit> {
        if (started.compareAndSet(false, true)) worker.start()
        return try { result.await() }
        catch (cancelled: CancellationException) { requestStop(); throw cancelled }
    }

    fun checkActive() {
        if (state.get() == State.CANCELLED || Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }

    /** Cancellation and publication share a linearization point; a read returning late cannot install. */
    fun commit(write: () -> Unit) {
        checkActive()
        if (!state.compareAndSet(State.COPYING, State.PUBLISHING)) throw InterruptedIOException()
        write()
    }

    private fun requestStop() {
        // No lock spans filesystem IO: even a stuck rename cannot block Android main.
        state.compareAndSet(State.COPYING, State.CANCELLED)
        if (started.compareAndSet(false, true)) {
            finished()
            workerDone.complete(Unit)
            result.complete(Outcome.Failed(FailureCode.STORAGE_FAILED))
        } else worker.interrupt()
        closeSource()
    }

    /** Never call a document provider's cancellation/close on the caller or copy thread. */
    private fun closeSource(retryFailed: Boolean = false): Closing = synchronized(gate) {
        closing?.takeUnless { retryFailed && it.done.isCompleted && it.failed }?.let { return@synchronized it }
        Closing().also { attempt ->
            closing = attempt
            attempt.thread = Thread({
                try { source.close(); attempt.failed = false }
                catch (_: Throwable) { /* A provider's fatal failure is unconfirmed cleanup, never a private trace. */ }
                finally { attempt.done.complete(Unit) }
            }, "QBoard-model-source-close").apply { isDaemon = true; start() }
        }
    }

    override suspend fun shutdown() {
        requestStop()
        val attempt = closeSource(retryFailed = true)
        withTimeout(cleanupMillis) {
            workerDone.await()
            attempt.done.await()
            // Deferred completion happens just before a thread returns. Confirm actual exit too.
            while (worker.isAlive || attempt.thread.isAlive) delay(5)
        }
        if (attempt.failed) throw RuntimeStepFailure(FailureCode.STORAGE_FAILED)
    }
}

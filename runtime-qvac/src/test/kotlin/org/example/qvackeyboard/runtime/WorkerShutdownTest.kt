package org.example.qvackeyboard.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

class WorkerShutdownTest {
    @Test
    fun processExitPrecedesClientDisposal() = runBlocking {
        withTimeout(5_000) {
            val stopped = CompletableDeferred<Unit>()
            val allowDisposal = CompletableDeferred<Unit>()
            var detached = false
            val shutdown = WorkerShutdown({ detached = true }) {
                check(detached)
                stopped.complete(Unit)
            }
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                shutdown.stop { allowDisposal.await() }
            }
            check(stopped.isCompleted)
            allowDisposal.complete(Unit)
            job.join()
        }
    }

    @Test
    fun unconfirmedExitKeepsClientOwnedForRetry() = runBlocking {
        val attempts = mutableListOf<String>()
        val shutdown = WorkerShutdown({ attempts.add("detach") }) {
            attempts.add("confirm")
            if (attempts.size == 2) error("Exit unconfirmed")
        }
        check(runCatching { shutdown.stop { error("Client must remain owned") } }.isFailure)
        check(attempts == listOf("detach", "confirm"))
        shutdown.stop { attempts.add("dispose") }
        check(attempts == listOf("detach", "confirm", "detach", "confirm", "dispose"))
    }
}

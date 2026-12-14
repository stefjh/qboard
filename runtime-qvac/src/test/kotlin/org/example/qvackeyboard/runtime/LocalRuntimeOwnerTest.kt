package org.example.qvackeyboard.runtime

import kotlinx.coroutines.*
import org.example.qvackeyboard.core.*
import org.junit.Test

class LocalRuntimeOwnerTest {
    private val key = SpeechLoadKey(
        ApprovedSpeechModel(
            ModelId("test-model"), "Test model",
            ModelArtifact(1, "a".repeat(64), "https://example.invalid", ".gguf"),
            QvacModelBinding("parakeet-transcription", "TEST"), setOf("es"), 2,
        ),
        "es",
    )

    private class Worker : RuntimeConnection {
        var closed = false
        var shutdown: suspend () -> Unit = {}
        override suspend fun shutdown() {
            shutdown.invoke()
            closed = true
        }
    }

    private class Fixture(scope: CoroutineScope) {
        var now = 0L
        var beforeRetain = {}
        val workers = mutableListOf<Worker>()
        val owner = LocalRuntimeOwner(
            factory = { claim ->
                check(workers.all { it.closed })
                Worker().also { claim(it); workers.add(it) }
            },
            keepAlive = SpeechKeepAlive(scope, { now }, { beforeRetain(); true }),
        )
    }

    private suspend fun Fixture.dictate(): Outcome<Unit> = owner.execute(speech = true) { lease ->
        lease.speech(key, open = { it() }) { "model" }
        Outcome.Success(Unit)
    }

    @Test
    fun evictionDuringRetentionWaitsForShutdownAndReservesNextRequest() = runBlocking {
        withTimeout(5_000) {
            val fixture = Fixture(this)
            val stopping = CompletableDeferred<Unit>()
            val allowShutdown = CompletableDeferred<Unit>()
            fixture.beforeRetain = {
                fixture.workers.single().shutdown = {
                    stopping.complete(Unit)
                    allowShutdown.await()
                }
                fixture.owner.evictWarmSpeech()
            }
            val first = async(start = CoroutineStart.UNDISPATCHED) { fixture.dictate() }
            stopping.await()
            val cancelled = async(start = CoroutineStart.UNDISPATCHED) { fixture.owner.execute { Outcome.Success(Unit) } }
            cancelled.cancelAndJoin()
            val next = async(start = CoroutineStart.UNDISPATCHED) {
                fixture.owner.execute {
                    check(fixture.workers.single().closed)
                    Outcome.Success(Unit)
                }
            }
            check(!next.isCompleted)
            check(fixture.owner.execute { Outcome.Success(Unit) } == Outcome.Failed(FailureCode.RUNTIME_BUSY))
            allowShutdown.complete(Unit)
            first.join()
            check(first.await() == Outcome.Success(Unit))
            check(next.await() == Outcome.Success(Unit))
            check(fixture.owner.state.value == LocalRuntimeState.IDLE)
        }
    }

    @Test
    fun expiredWorkerIsReplacedOnlyAfterConfirmedShutdown() = runBlocking {
        val fixture = Fixture(this)
        try {
            check(fixture.dictate() == Outcome.Success(Unit))
            fixture.now = 119_999
            check(fixture.dictate() == Outcome.Success(Unit))
            check(fixture.workers.size == 1)
            fixture.now += 120_000
            check(fixture.dictate() == Outcome.Success(Unit))
            check(fixture.workers.size == 2 && fixture.workers.first().closed)
        } finally { fixture.owner.unload() }
    }

    @Test
    fun failedCleanupBlocksRequestsUntilExplicitUnload() = runBlocking {
        val fixture = Fixture(this)
        check(fixture.dictate() == Outcome.Success(Unit))
        val worker = fixture.workers.single()
        worker.shutdown = { error("Unconfirmed cleanup") }
        fixture.owner.evictWarmSpeech()
        check(fixture.owner.state.value == LocalRuntimeState.BLOCKED)
        check(fixture.dictate() == Outcome.Failed(FailureCode.RUNTIME_STUCK))
        worker.shutdown = {}
        check(fixture.owner.unload() == Outcome.Success(Unit))
        check(worker.closed && fixture.owner.state.value == LocalRuntimeState.IDLE)
    }
}

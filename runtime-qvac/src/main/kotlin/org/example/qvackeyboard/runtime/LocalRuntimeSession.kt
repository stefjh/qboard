package org.example.qvackeyboard.runtime

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.LocalRuntimeControl

/** One admission and cleanup owner shared by inference and explicit acquisition.
 * Splitting capability implementations must never create independent workers. */
internal class LocalRuntimeSession(factory: LocalConnectionFactory, private val diagnostics: RuntimeDiagnostics,
    keepAlive: SpeechKeepAlive?) : LocalRuntimeControl {
    private val owner = LocalRuntimeOwner(factory::open, keepAlive) { trace(it.stage) }
    override val state get() = owner.state
    private val mutableActivity = MutableStateFlow<InferenceActivity?>(null)
    override val activity = mutableActivity.asStateFlow()
    fun trace(stage: RuntimeStage, elapsedMillis: Long = 0) {
        try { diagnostics.record(stage, elapsedMillis) }
        catch (_: Exception) { /* Diagnostics cannot interrupt cleanup or inference. */ }
    }

    suspend fun <T> execute(speech: Boolean = false, block: suspend (LocalRuntimeOwner<LocalInferenceConnection>.Lease) -> Outcome<T>): Outcome<T> =
        owner.execute(speech) { lease ->
            mutableActivity.value = null
            block(lease)
        }

    fun activity(capability: Capability, phase: InferencePhase, modelName: String) {
        mutableActivity.value = InferenceActivity(capability, phase, modelName)
    }

    /** Own timeout only. Parent cancellation still propagates and awaits native cleanup. */
    suspend fun <T : Any> stage(start: RuntimeStage, ready: RuntimeStage, failed: RuntimeStage,
        timeoutMillis: Long, timeoutCode: FailureCode, block: suspend () -> T): T {
        return measure(start, ready, failed) {
            withTimeoutOrNull(timeoutMillis) { block() } ?: throw RuntimeStepFailure(timeoutCode)
        }
    }

    suspend fun <T> measure(start: RuntimeStage, ready: RuntimeStage, failed: RuntimeStage,
        block: suspend () -> T): T {
        val began = System.nanoTime()
        fun timed(stage: RuntimeStage) = trace(stage, (System.nanoTime() - began) / 1_000_000)
        timed(start)
        try {
            val result = block()
            timed(ready)
            return result
        } catch (failure: Throwable) { timed(failed); throw failure }
    }

    override fun evictWarmSpeech() = evictWarmSpeech(SpeechEviction.CONFIGURATION)

    internal fun evictWarmSpeech(reason: SpeechEviction) = owner.evictWarmSpeech(reason)

    override suspend fun cancelAndUnload(): Outcome<Unit> = owner.cancelAndUnload()
}

package org.example.qvackeyboard.runtime

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.LocalRuntimeControl

/** One admission and cleanup owner shared by inference and explicit acquisition.
 * Splitting capability implementations must never create independent workers. */
internal class LocalRuntimeSession(factory: LocalConnectionFactory, private val diagnostics: RuntimeDiagnostics) : LocalRuntimeControl {
    private val owner = LocalRuntimeOwner(factory::open)
    override val state get() = owner.state
    private val mutableActivity = MutableStateFlow<InferenceActivity?>(null)
    override val activity = mutableActivity.asStateFlow()

    suspend fun <T> execute(block: suspend (LocalRuntimeOwner<LocalInferenceConnection>.Lease) -> Outcome<T>): Outcome<T> =
        owner.execute { lease ->
            mutableActivity.value = null
            block(lease)
        }

    fun activity(capability: Capability, phase: InferencePhase, modelName: String) {
        mutableActivity.value = InferenceActivity(capability, phase, modelName)
    }

    /** Own timeout only. Parent cancellation still propagates and awaits native cleanup. */
    suspend fun <T : Any> stage(start: RuntimeStage, ready: RuntimeStage, failed: RuntimeStage,
        timeoutMillis: Long, timeoutCode: FailureCode, block: suspend () -> T): T {
        val began = System.nanoTime()
        fun trace(stage: RuntimeStage) {
            try { diagnostics.record(stage, (System.nanoTime() - began) / 1_000_000) }
            catch (_: Exception) { /* Diagnostics cannot interrupt cleanup or inference. */ }
        }
        trace(start)
        try {
            val result = withTimeoutOrNull(timeoutMillis) { block() } ?: throw RuntimeStepFailure(timeoutCode)
            trace(ready)
            return result
        } catch (failure: Throwable) { trace(failed); throw failure }
    }

    override suspend fun cancelAndUnload(): Outcome<Unit> = owner.cancelAndUnload()
}

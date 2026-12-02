package org.example.qvackeyboard.workflows

import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import org.example.qvackeyboard.core.*

/** Capture borrows the session's operation and stop signal. The session owns release on every exit. */
internal class VoiceRecording(private val audio: AudioCapture, private val diagnostics: WorkflowDiagnostics) {
    suspend fun record(operation: OperationId, limits: ProcessingLimits, stop: Deferred<Unit>,
                       explicitStop: Boolean, onStopped: suspend () -> Unit): Outcome<RecordedAudio> {
        when (val start = withPortTimeout(limits.loadTimeoutMillis) { audio.start(RecordingRequest(operation, limits.maxRecordingMillis)) }) {
            is Outcome.Failed -> return start
            is Outcome.Success -> Unit
        }
        val outcome = coroutineScope {
            val failure = async(start = CoroutineStart.UNDISPATCHED) {
                try { audio.awaitFailure(operation) }
                catch (cancelled: CancellationException) {
                    // A broken adapter can throw cancellation without its caller
                    // being cancelled. That is capture failure, not owner shutdown.
                    currentCoroutineContext().ensureActive()
                    diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
                    FailureCode.ADAPTER_FAILED
                } catch (_: Exception) {
                    diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
                    FailureCode.ADAPTER_FAILED
                }
            }
            try {
                withTimeoutOrNull(limits.maxRecordingMillis) {
                    select<Outcome<Unit>> {
                        // Prefer an already known device failure over an early Stop.
                        failure.onAwait { Outcome.Failed(it) }
                        stop.onAwait { Outcome.Success(Unit) }
                    }
                } ?: if (explicitStop) Outcome.Failed(FailureCode.RECORDING_LIMIT_REACHED) else Outcome.Success(Unit)
            } finally {
                // Health belongs to capture only; a later callback cannot cancel
                // transcription, recovery, or a new operation with the same label.
                failure.cancelAndJoin()
            }
        }
        // Dictation can finish at the cap. For an explicit action, the Stop
        // gesture authorizes submission; a clock cannot authorize it instead.
        if (outcome is Outcome.Failed) return outcome
        onStopped()
        val recording = when (val result = withPortTimeout(limits.loadTimeoutMillis) { audio.stop(operation) }) {
            is Outcome.Failed -> return result
            is Outcome.Success -> result.value
        }
        if (recording.durationMillis < 0 || recording.durationMillis > limits.maxRecordingMillis ||
            recording.format.sampleRateHz <= 0 || recording.format.channelCount <= 0 ||
            recording.format.bitsPerSample <= 0) return Outcome.Failed(FailureCode.AUDIO_UNAVAILABLE)
        return Outcome.Success(recording)
    }
}

internal suspend fun <T> withPortTimeout(timeoutMillis: Long, block: suspend () -> Outcome<T>): Outcome<T> = try {
    withTimeout(timeoutMillis) { block() }
} catch (_: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    Outcome.Failed(FailureCode.DEADLINE_EXCEEDED)
}

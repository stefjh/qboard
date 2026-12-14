package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*
import kotlinx.coroutines.awaitCancellation

/**
 * Single owned capture. stop transfers the recording to the session; cancel discards capture.
 * release is idempotent and releases only the named operation's audio, including failed stop.
 * Implementations clean orphaned files on startup. No content is logged or saved as history.
 */
interface AudioCapture {
    suspend fun start(request: RecordingRequest): Outcome<Unit>
    suspend fun stop(operation: OperationId): Outcome<RecordedAudio>
    suspend fun cancel(operation: OperationId)
    suspend fun release(operation: OperationId)

    /** Wait cancellably for a terminal failure of this exact capture, including one
     * that happened before observation. Never acquire audio or report another epoch's
     * failure. The session ends this wait before stop/transcription; normal stop,
     * cancel and reaching the byte cap are not failures. Synchronous-only adapters
     * may retain the default, which waits until the caller cancels observation. */
    suspend fun awaitFailure(operation: OperationId): FailureCode = awaitCancellation()
}

/** Microphone ownership needs a duration and an operation, never a prompt or editor. */
data class RecordingRequest(val operation: OperationId, val maxDurationMillis: Long)

/** Suspension belongs to the caller's cancellable job; cancellation is never converted to Failed. */
interface SpeechRecognizer {
    suspend fun transcribe(request: TranscriptionRequest): Outcome<PrivateText>
}

/**
 * Enforce model-context/output-token bounds; return validated final text only, never
 * reasoning, tool calls or SDK envelopes. Load/preparation and generation have
 * separate request deadlines; enforce both inside the adapter before cleanup. Recommended selection is fixed per operation
 * by the future runtime execution plan, including during an explicit retry.
 */
interface TextGenerator {
    suspend fun generate(request: GenerationRequest): Outcome<PrivateText>
}

/**
 * Recheck the original target and consume an operation's insertion eligibility atomically.
 * Never append a newline, press Enter/Send or replay after UNKNOWN. Host acceptance is not saving.
 */
interface EditorWriter {
    /** Selected-text operations must not overwrite an edited selection. An adapter
     * without selection readback cannot safely apply their answer. */
    suspend fun replaceSelection(operation: OperationId, target: EditorTarget, expected: PrivateText,
        replacement: PrivateText): CommitOutcome = CommitOutcome.REJECTED

    suspend fun commit(
        operation: OperationId,
        target: EditorTarget,
        text: PrivateText,
    ): CommitOutcome
}

interface EditorOutput : EditorWriter {
    /** Reply writes share the same editor lease and require their own insertion decision. */
    val externalReplies: EditorWriter? get() = null

    /** Revoke the original operation capability even if a writer is suspended for review. */
    fun revoke(operation: OperationId)
}

sealed interface PresetWriteOutcome {
    data class Saved(val preset: PromptPreset) : PresetWriteOutcome
    data object Deleted : PresetWriteOutcome
    data object RevisionConflict : PresetWriteOutcome
    data class Failed(val code: FailureCode) : PresetWriteOutcome
}

/** Explicit configuration writes only; null expectedRevision means create, not overwrite. */
interface PresetRepository {
    suspend fun list(): Outcome<List<PromptPreset>>
    suspend fun get(id: PresetId): Outcome<PromptPreset?>
    suspend fun save(preset: PromptPreset, expectedRevision: Long?): PresetWriteOutcome
    suspend fun delete(id: PresetId, expectedRevision: Long): PresetWriteOutcome
}

/** Metadata-only sink; implementations must not block or throw. No exception payloads. */
fun interface WorkflowDiagnostics {
    fun dictationDelivered(timing: DictationTiming) = Unit

    fun record(code: WorkflowDiagnostic)
}

data class DictationTiming(
    val operation: OperationId,
    val model: ModelSelection,
    val language: LanguagePreference.Explicit,
    val audioMillis: Long,
    val stopToInsertionMillis: Long,
)

enum class WorkflowDiagnostic {
    ADAPTER_FAILED, STALE_RESULT, CLEANUP_BLOCKED, INVALID_ACTION, REFUSED_REQUEST,
    ROUTE_PASS_THROUGH, ROUTE_PROMPT, ROUTE_TRANSLATION, MODIFIER_STARTED,
    TRANSLATION_CONFIRM_SOURCE, TRANSLATION_CONFIRMED_SAME_LANGUAGE,
    TRANSLATION_DISPATCHED, TRANSLATION_OUTPUT_IDENTICAL,
    TRANSLATION_SOURCE_FROM_SPEECH,
}

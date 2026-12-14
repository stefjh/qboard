package org.example.qvackeyboard.workflows

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import org.example.qvackeyboard.core.*

/**
 * One child job owns each operation from acquisition through recovery and cleanup.
 * No detached inference callbacks: retry starts only after the previous suspend call finishes.
 * Locks protect admission/state only, never microphone, inference, insertion or cleanup.
 */
@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
class DefaultInputSession(
    owner: CoroutineScope,
    private val audio: AudioCapture,
    private val bindings: InferenceBindingFactory,
    private val editor: EditorOutput,
    private val diagnostics: WorkflowDiagnostics,
    private val cleanupWarningMillis: Long,
    private val onUnconfirmedDesktopWork: () -> Unit = {},
) : InputSession {
    /** Local convenience overload retains one authoritative binding path. */
    constructor(owner: CoroutineScope, audio: AudioCapture, recognizer: SpeechRecognizer, processor: ProcessText,
        editor: EditorOutput, diagnostics: WorkflowDiagnostics, cleanupWarningMillis: Long) :
        this(owner, audio, InferenceBindingFactory {
            val unavailable = it.inference.text as? TextRoutePlan.Unavailable
            if (unavailable != null && InferenceRequirements.of(it.preset, it.parameters, it.modifiers.isNotEmpty()).text)
                Outcome.Failed(unavailable.code)
            else Outcome.Success(FixedInferenceBinding(recognizer, processor))
        }, editor, diagnostics, cleanupWarningMillis)
    private val lifetime = SupervisorJob(requireNotNull(owner.coroutineContext[Job]))
    private val scope = CoroutineScope(owner.coroutineContext + lifetime)
    private val capture = VoiceRecording(audio, diagnostics)
    private val lock = Any()
    private val mutableState = MutableStateFlow<SessionState>(SessionState.Idle)
    override val state: StateFlow<SessionState> = mutableState.asStateFlow()
    private val mutableExposure = MutableStateFlow<OperationExposure?>(null)
    override val exposure = mutableExposure.asStateFlow()
    private var active: Operation? = null
    private var closed = false

    init { require(cleanupWarningMillis > 0) }

    private class Voice(val input: VoiceInputPlan, val recognizer: SpeechRecognizer, val explicitStop: Boolean)

    private sealed interface Work {
        val resources: OperationResources
        val voice: Voice?
        class Input(val request: InputRequest, override val resources: OperationInference, suppliedText: Boolean) : Work {
            override val voice = if (suppliedText) null else Voice(
                VoiceInputPlan(request.language, request.inference.speech, request.limits), resources.recognizer, explicitStop = false)
        }
        class Action(override val resources: EditorAction, override val voice: Voice) : Work
    }

    private sealed interface EditorWrite {
        suspend fun commit(editor: EditorWriter, id: OperationId, target: EditorTarget, text: PrivateText): CommitOutcome

        data object Insert : EditorWrite {
            override suspend fun commit(editor: EditorWriter, id: OperationId, target: EditorTarget, text: PrivateText) =
                editor.commit(id, target, text)
        }

        class ReplaceSelection(private val expected: PrivateText) : EditorWrite {
            override suspend fun commit(editor: EditorWriter, id: OperationId, target: EditorTarget, text: PrivateText) =
                editor.replaceSelection(id, target, expected, text)
        }
    }

    private class Operation(val id: OperationId, val target: EditorTarget, var supplied: PrivateText?, val work: Work) {
        // Every selected-text submission, including recovery, uses the same checked write.
        var write: EditorWrite = supplied?.let { EditorWrite.ReplaceSelection(it) } ?: EditorWrite.Insert
            private set
        fun clearInput() { supplied = null; write = EditorWrite.Insert }
        val voice get() = work.voice
        val admitted = CompletableDeferred<Unit>()
        val stop = CompletableDeferred<Long>()
        val recovery = Channel<RecoveryAction>(1)
        val choices = Channel<Int>(1)
        lateinit var job: Job
        var reason: CancellationReason? = null
        var monitor: Job? = null
        var exposureObserver: Job? = null
        var stage = FailedStage.CAPTURE
        var sourceOverride: String? = null
        var processing: TextProcessing? = null
        var attempt = 0L
        var acknowledgedInsertion = false
        var dictationAudioMillis: Long? = null
    }

    override suspend fun startVoice(request: InputRequest): Admission = admitInput(request, null)
    override suspend fun submitText(request: InputRequest, text: PrivateText): Admission = admitInput(request, text)

    private fun admitInput(request: InputRequest, text: PrivateText?): Admission =
        admit(request.operation, request.target, request.limits.maxInputCodePoints, text) {
            if (text == null && request.language !is LanguagePreference.Explicit) Outcome.Failed(FailureCode.LANGUAGE_UNSUPPORTED)
            else if (!valid(request)) Outcome.Failed(FailureCode.INVALID_REQUEST) else {
                val captured = request.detached()
                when (val result = bindings.bind(captured)) {
                    is Outcome.Failed -> result
                    is Outcome.Success -> Outcome.Success(Work.Input(captured, result.value, suppliedText = text != null))
                }
            }
        }

    override suspend fun startVoiceAction(request: VoiceActionRequest, recognizer: SpeechRecognizer, action: EditorAction): Admission =
        admit(request.operation, request.target, request.input.limits.maxInputCodePoints, null) {
            if (request.input.language !is LanguagePreference.Explicit) Outcome.Failed(FailureCode.LANGUAGE_UNSUPPORTED)
            else if (!valid(request.input.limits)) Outcome.Failed(FailureCode.INVALID_REQUEST)
            else Outcome.Success(Work.Action(action, Voice(request.input, recognizer, explicitStop = true)))
        }

    private fun admit(id: OperationId, target: EditorTarget, maxInput: Int, text: PrivateText?,
        prepare: () -> Outcome<Work>): Admission {
        val operation = synchronized(lock) {
            if (closed || !lifetime.isActive || !id.isFresh || id.value.isBlank() || target.value.isBlank() || maxInput < 1) {
                diagnostics.record(WorkflowDiagnostic.REFUSED_REQUEST)
                return Admission.Refused(FailureCode.INVALID_REQUEST)
            }
            if (active != null) return Admission.Busy
            if (text != null && text.value.codePointCount(0, text.value.length) > maxInput) {
                return Admission.Refused(FailureCode.INPUT_TOO_LARGE)
            }
            val bound = try { prepare() } catch (_: Exception) {
                diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
                return Admission.Refused(FailureCode.INVALID_REQUEST)
            }
            val work = when (bound) {
                is Outcome.Success -> bound.value
                is Outcome.Failed -> return Admission.Refused(bound.code)
            }
            val op = Operation(id, target, text, work)
            if (!id.tryAdmit()) {
                diagnostics.record(WorkflowDiagnostic.REFUSED_REQUEST)
                return Admission.Refused(FailureCode.INVALID_REQUEST)
            }
            active = op
            mutableExposure.value = null
            mutableState.value = SessionState.Active(id,
                if (op.voice != null) SessionStage.RECORDING else SessionStage.PROCESSING)
            // ATOMIC guarantees finally runs even when cancellation precedes dispatch.
            // The gate prevents any adapter work before admission leaves this lock.
            op.job = scope.launch(start = CoroutineStart.ATOMIC) { execute(op) }
            op
        }
        operation.admitted.complete(Unit)
        return Admission.Accepted
    }

    override suspend fun stopRecording(operation: OperationId): ActionAdmission = synchronized(lock) {
        val op = active ?: return ActionAdmission.STALE_OPERATION
        if (op.id != operation) return ActionAdmission.STALE_OPERATION
        if (op.reason != null || mutableState.value != SessionState.Active(operation, SessionStage.RECORDING) ||
            !op.stop.complete(System.nanoTime())) return ActionAdmission.NOT_ALLOWED
        ActionAdmission.ACCEPTED
    }

    override suspend fun recover(operation: OperationId, ticket: Long, action: RecoveryAction): ActionAdmission {
        if (action == RecoveryAction.CANCEL) return cancel(operation, CancellationReason.USER, ticket)
        return synchronized(lock) {
            val op = active ?: return ActionAdmission.STALE_OPERATION
            if (op.id != operation) return ActionAdmission.STALE_OPERATION
            val recovery = mutableState.value as? SessionState.RecoveryRequired
            val next = recovery?.takeIf { it.ticket == ticket }?.resumeStage(action)
            if (op.reason != null || next == null) {
                diagnostics.record(WorkflowDiagnostic.INVALID_ACTION)
                return ActionAdmission.NOT_ALLOWED
            }
            mutableState.value = SessionState.Active(operation, next)
            check(op.recovery.trySend(action).isSuccess)
            ActionAdmission.ACCEPTED
        }
    }

    override suspend fun resolveLanguage(operation: OperationId, ticket: Long, language: String): ActionAdmission = synchronized(lock) {
        val op = active ?: return ActionAdmission.STALE_OPERATION
        if (op.id != operation) return ActionAdmission.STALE_OPERATION
        val recovery = mutableState.value as? SessionState.RecoveryRequired ?: return ActionAdmission.NOT_ALLOWED
        val preset = (op.work as? Work.Input)?.request?.preset ?: return ActionAdmission.NOT_ALLOWED
        if (op.reason != null || recovery.ticket != ticket || recovery.problem != SessionProblem.Failed(FailureCode.LANGUAGE_UNCERTAIN) ||
            PresetParameters.translationSources(preset).none { it.value == language }) return ActionAdmission.NOT_ALLOWED
        op.sourceOverride = language
        mutableState.value = SessionState.Active(operation, SessionStage.PROCESSING)
        check(op.recovery.trySend(RecoveryAction.RETRY).isSuccess)
        ActionAdmission.ACCEPTED
    }

    override suspend fun answerQuestion(operation: OperationId, ticket: Long, choice: Int): ActionAdmission = synchronized(lock) {
        val op = active ?: return ActionAdmission.STALE_OPERATION
        if (op.id !== operation) return ActionAdmission.STALE_OPERATION
        val pending = mutableState.value as? SessionState.QuestionRequired ?: return ActionAdmission.NOT_ALLOWED
        if (op.reason != null || pending.ticket != ticket || choice !in pending.question.options.indices) return ActionAdmission.NOT_ALLOWED
        mutableState.value = SessionState.Active(operation, SessionStage.PROCESSING)
        check(op.choices.trySend(choice).isSuccess)
        ActionAdmission.ACCEPTED
    }

    override suspend fun cancel(operation: OperationId, reason: CancellationReason) = cancel(operation, reason, null)

    private suspend fun cancel(operation: OperationId, reason: CancellationReason, recoveryTicket: Long?): ActionAdmission {
        val op = synchronized(lock) {
            val current = active ?: return ActionAdmission.STALE_OPERATION
            if (current.id != operation) return ActionAdmission.STALE_OPERATION
            if (recoveryTicket != null) {
                val prompt = mutableState.value as? SessionState.RecoveryRequired
                if (prompt?.ticket != recoveryTicket || RecoveryAction.CANCEL !in prompt.actions) return ActionAdmission.NOT_ALLOWED
            }
            // No job remains to acknowledge cancellation after failed final cleanup.
            // Preserve the actionable blocked state instead of publishing CANCELLING forever.
            if (current.reason != null || current.job.isCompleted) return ActionAdmission.NOT_ALLOWED
            current.reason = reason
            // Cancellation does not undo evidence that cleanup is already unconfirmed.
            if (mutableState.value !is SessionState.CleanupBlocked)
                mutableState.value = SessionState.Active(operation, SessionStage.CANCELLING)
            current
        }
        if (!revoke(op)) {
            synchronized(lock) {
                if (active === op) mutableState.value = SessionState.CleanupBlocked(operation)
            }
        }
        op.job.cancel()
        monitor(op)
        return ActionAdmission.ACCEPTED
    }

    override suspend fun close() {
        val op = synchronized(lock) { closed = true; active }
        if (op != null) {
            cancel(op.id, CancellationReason.OWNER_DESTROYED)
            op.job.join()
        }
        lifetime.cancel()
    }

    private suspend fun execute(op: Operation) {
        var completion: Completion = Completion.Failed(
            FailedStage.CAPTURE, SessionProblem.Failed(FailureCode.ADAPTER_FAILED),
        )
        try {
            op.admitted.await()
            guard(op)
            observeExposure(op)
            completion = processOperation(op)
        } catch (cancelled: CancellationException) {
            completion = Completion.Cancelled(synchronized(lock) { op.reason }
                ?: CancellationReason.OWNER_DESTROYED)
        } catch (failure: PortFailure) {
            completion = Completion.Failed(op.stage, SessionProblem.Failed(failure.code))
        } catch (_: Exception) {
            diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
            completion = Completion.Failed(op.stage, SessionProblem.Failed(FailureCode.ADAPTER_FAILED))
        } finally {
            withContext(NonCancellable) { finishOperation(op, completion) }
        }
    }

    private suspend fun processOperation(op: Operation): Completion {
        val voice = op.voice
        val input = if (voice != null) {
            acquireText(op, voice)
        } else {
            requireNotNull(op.supplied).also { op.supplied = null }
        }
        return when (val work = op.work) {
            is Work.Action -> {
                if (input.value.codePointCount(0, input.value.length) > work.voice.input.limits.maxInputCodePoints) {
                    throw PortFailure(FailureCode.INPUT_TOO_LARGE)
                }
                runAction(op, work.resources, input)
            }
            is Work.Input -> {
                val origin = if (voice != null) InputOrigin.SPEECH else InputOrigin.EXPLICIT_TEXT
                runInput(op, work, input, origin)
            }
        }
    }

    private suspend fun runInput(
        op: Operation,
        work: Work.Input,
        original: PrivateText,
        origin: InputOrigin,
    ): Completion {
        op.stage = FailedStage.GENERATION
        val processing = work.resources.processor.prepare(original, work.request, origin)
        op.processing = processing
        while (true) {
            publish(op, SessionStage.PROCESSING)
            val attempt = nextAttempt(op)
            val processed = processing.run(op.sourceOverride)
            guard(op, attempt)
            when (processed) {
                is ProcessingOutcome.Ready -> return commit(op, processed.text)
                is ProcessingOutcome.Rejected -> return Completion.Failed(
                    FailedStage.INSTRUCTION, SessionProblem.Failed(processed.code),
                )
                is ProcessingOutcome.InvalidCommand -> recoverFrom(
                    op, FailedStage.INSTRUCTION, SessionProblem.InvalidCommand(processed.reason),
                )
                is ProcessingOutcome.Failed -> {
                    when (recoverFrom(op, FailedStage.GENERATION, SessionProblem.Failed(processed.code))) {
                        RecoveryAction.RETRY -> continue
                        RecoveryAction.INSERT_ORIGINAL -> return commit(op, original)
                        RecoveryAction.CANCEL -> error("Cancellation is handled by the operation job")
                    }
                }
            }
        }
    }

    private suspend fun finishOperation(op: Operation, completion: Completion) {
        op.clearInput()
        monitor(op)
        var cleaned = revoke(op)
        op.exposureObserver?.cancelAndJoin()
        op.exposureObserver = null
        try {
            op.processing?.close()
        } catch (_: Exception) {
            cleaned = false
            diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
        } finally {
            op.processing = null
        }
        val closure = try {
            op.work.resources.close()
        } catch (_: Exception) {
            diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
            InferenceClosure.BLOCKED
        }
        if (closure == InferenceClosure.REMOTE_STOP_UNCONFIRMED) {
            try { onUnconfirmedDesktopWork() } catch (_: Exception) {
                diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
            }
        }
        if (closure == InferenceClosure.BLOCKED) cleaned = false
        if (op.voice != null) {
            try {
                audio.cancel(op.id)
            } catch (_: Exception) {
                cleaned = false
            }
            try {
                audio.release(op.id)
            } catch (_: Exception) {
                cleaned = false
            }
        }
        op.recovery.close()
        op.choices.close()
        op.monitor?.cancel()

        synchronized(lock) {
            if (active === op) {
                if (cleaned) {
                    val reason = op.reason
                    val final = when {
                        op.acknowledgedInsertion -> Completion.Inserted
                        reason != null -> Completion.Cancelled(reason)
                        else -> completion
                    }
                    mutableState.value = SessionState.Completed(
                        op.id, final, closure == InferenceClosure.REMOTE_STOP_UNCONFIRMED,
                    )
                    active = null
                    mutableExposure.value = null
                } else {
                    mutableState.value = SessionState.CleanupBlocked(op.id)
                }
            }
        }
        if (!cleaned) diagnostics.record(WorkflowDiagnostic.CLEANUP_BLOCKED)
    }

    private suspend fun runAction(op: Operation, action: EditorAction, input: PrivateText): Completion {
        op.stage = FailedStage.GENERATION
        var execute: suspend () -> Outcome<EditorActionReply> = { action.execute(input) }
        var prompts = 0
        while (true) {
            publish(op, SessionStage.PROCESSING)
            val attempt = nextAttempt(op)
            val progress = action.delivery
            val result = if (progress == null) execute() else coroutineScope {
                val observer = launch(start = CoroutineStart.UNDISPATCHED) {
                    progress.collect { delivery ->
                        synchronized(lock) {
                            val current = mutableState.value as? SessionState.Active
                            if (active === op && op.reason == null && current?.stage == SessionStage.PROCESSING)
                                mutableState.value = current.copy(delivery = delivery)
                        }
                    }
                }
                try { execute() } finally { observer.cancel() }
            }
            guard(op, attempt)
            when (result) {
                is Outcome.Failed -> return Completion.Failed(op.stage, SessionProblem.Failed(result.code))
                is Outcome.Success -> when (val reply = result.value) {
                    is EditorActionReply.Answer -> return commit(op, reply.text)
                    is EditorActionReply.Question -> {
                        if (++prompts > 3) throw PortFailure(FailureCode.INVALID_OUTPUT)
                        synchronized(lock) {
                            checkCurrent(op)
                            mutableState.value = SessionState.QuestionRequired(op.id, attempt, reply.question)
                        }
                        val choice = withTimeoutOrNull(120_000) { op.choices.receive() }
                            ?: throw PortFailure(FailureCode.QUESTION_EXPIRED)
                        guard(op, attempt)
                        execute = { reply.answer(choice) }
                    }
                }
            }
        }
    }

    private fun observeExposure(op: Operation) {
        fun publish(route: RouteExposure) = synchronized(lock) {
            if (active === op && op.reason == null) mutableExposure.value = OperationExposure(op.id, route)
        }
        op.exposureObserver = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { op.work.resources.exposure.collect { publish(it) } }
            catch (cancelled: CancellationException) {
                // A broken metadata flow may throw cancellation without cancelling
                // its owner. That must not leave an earlier green observation visible.
                if (currentCoroutineContext().isActive) {
                    diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
                    publish(RouteExposure(InferenceExposure.UNAVAILABLE))
                }
                throw cancelled
            }
            catch (_: Exception) {
                diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
                publish(RouteExposure(InferenceExposure.UNAVAILABLE))
            }
        }
    }

    private suspend fun acquireText(op: Operation, voice: Voice): PrivateText {
        val input = voice.input
        val limits = input.limits
        op.stage = FailedStage.CAPTURE
        val captured = capture.record(op.id, limits, op.stop, voice.explicitStop) {
            publish(op, SessionStage.TRANSCRIBING)
        }
        val recording = when (captured) {
            is Outcome.Success -> captured.value
            is Outcome.Failed -> throw PortFailure(captured.code)
        }
        op.stage = FailedStage.TRANSCRIPTION
        op.dictationAudioMillis = recording.durationMillis
        while (true) {
            val attempt = nextAttempt(op)
            val result = withPortTimeout(limits.transcriptionTimeoutMillis) {
                voice.recognizer.transcribe(TranscriptionRequest(op.id.reference, recording, input.language, input.speech, limits))
            }
            guard(op, attempt)
            val failure = when (result) {
                is Outcome.Failed -> result.code
                is Outcome.Success -> if (result.value.value.isBlank()) FailureCode.INVALID_OUTPUT else null
            }
            if (result is Outcome.Success && failure == null) {
                monitor(op)
                audio.release(op.id)
                synchronized(lock) { op.monitor?.cancel(); op.monitor = null }
                return result.value
            }
            val code = requireNotNull(failure)
            // Exclude the user's time spent deciding whether to retry.
            op.dictationAudioMillis = null
            when (code) {
                FailureCode.WORKER_DIED, FailureCode.WORKER_START_FAILED, FailureCode.RUNTIME_BUSY,
                FailureCode.MODEL_LOAD_TIMEOUT, FailureCode.GENERATION_TIMEOUT, FailureCode.DEADLINE_EXCEEDED,
                FailureCode.OUT_OF_MEMORY, FailureCode.ADAPTER_FAILED -> {
                    withTimeoutOrNull(120_000L) {
                        recoverFrom(op, FailedStage.TRANSCRIPTION, SessionProblem.Failed(code))
                    } ?: throw PortFailure(code)
                }
                else -> throw PortFailure(code)
            }
            publish(op, SessionStage.TRANSCRIBING)
        }
    }

    private suspend fun recordDictationDelivery(op: Operation) {
        val work = op.work as? Work.Input ?: return
        if (work.voice == null || !op.stop.isCompleted) return
        val audioMillis = op.dictationAudioMillis ?: return
        val request = work.request
        val language = request.language as? LanguagePreference.Explicit ?: return
        if (InferenceRequirements.of(request.preset, request.parameters, request.modifiers.isNotEmpty()).text) return
        try {
            diagnostics.dictationDelivered(DictationTiming(op.id, request.inference.speech, language,
                audioMillis, (System.nanoTime() - op.stop.await()) / 1_000_000))
        } catch (_: Exception) { /* Optional timing cannot change a confirmed insertion. */ }
    }

    private suspend fun commit(op: Operation, text: PrivateText): Completion {
        guard(op)
        if (text.value.isBlank()) return Completion.Failed(FailedStage.COMMIT,
            SessionProblem.Failed(FailureCode.INVALID_OUTPUT))
        op.stage = FailedStage.COMMIT
        publish(op, SessionStage.COMMITTING)
        guard(op)
        val result = try {
            val output = if (op.work is Work.Action) editor.externalReplies else editor
            if (output == null) CommitOutcome.REJECTED else op.write.commit(output, op.id, op.target, text)
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            // A port may have written before throwing. Never offer inference retry
            // or original-input insertion for an unconfirmed host acknowledgment.
            diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
            CommitOutcome.UNKNOWN
        }
        // Preserve the positive host acknowledgment even if its selection update
        // invalidated the lease or cancellation arrived while the host was returning.
        // Cleanup cannot undo that acceptance; pre-write guards and the editor own admission.
        if (result == CommitOutcome.INSERTED) {
            op.acknowledgedInsertion = true
            recordDictationDelivery(op)
            return Completion.Inserted
        }
        guard(op)
        return Completion.Failed(FailedStage.COMMIT, SessionProblem.CommitFailed(result))
    }

    private suspend fun recoverFrom(
        op: Operation, stage: FailedStage, problem: SessionProblem,
    ): RecoveryAction {
        guard(op)
        synchronized(lock) {
            checkCurrent(op)
            mutableState.value = SessionState.RecoveryRequired(op.id, ++op.attempt, stage, problem, stage.recoveryActions())
        }
        return op.recovery.receive().also { guard(op) }
    }

    private suspend fun publish(op: Operation, stage: SessionStage) {
        guard(op)
        synchronized(lock) { checkCurrent(op); mutableState.value = SessionState.Active(op.id, stage) }
    }

    private fun nextAttempt(op: Operation): Long = synchronized(lock) { checkCurrent(op); ++op.attempt }

    private suspend fun guard(op: Operation, attempt: Long = op.attempt) {
        currentCoroutineContext().ensureActive()
        synchronized(lock) {
            checkCurrent(op)
            if (op.attempt != attempt) {
                diagnostics.record(WorkflowDiagnostic.STALE_RESULT)
                throw CancellationException("Obsolete attempt")
            }
        }
    }

    private fun checkCurrent(op: Operation) {
        if (active !== op || op.reason != null) throw CancellationException("Operation invalidated")
    }

    private fun monitor(op: Operation) {
        synchronized(lock) {
            if (active !== op || op.monitor != null) return
            op.monitor = scope.launch {
                delay(cleanupWarningMillis)
                val blocked = synchronized(lock) {
                    if (active !== op) false else {
                        mutableState.value = SessionState.CleanupBlocked(op.id)
                        true
                    }
                }
                if (blocked) diagnostics.record(WorkflowDiagnostic.CLEANUP_BLOCKED)
            }
        }
    }

    // A faulty port must not leak its exception payload or prevent audio cleanup.
    private fun revoke(op: Operation): Boolean = try {
        op.id.revokeInsertion()
        editor.revoke(op.id)
        true
    } catch (_: Exception) {
        diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
        false
    }

    private class PortFailure(val code: FailureCode) : Exception()

    private fun valid(request: InputRequest): Boolean {
        return request.operation.value.isNotBlank() && request.target.value.isNotBlank() &&
            request.preset.id.value.isNotBlank() && request.preset.revision > 0 && valid(request.limits)
    }
    private fun valid(limits: ProcessingLimits): Boolean = limits.maxRecordingMillis > 0 && limits.maxInputCodePoints > 0 &&
        limits.maxOutputTokens > 0 && limits.loadTimeoutMillis > 0 && limits.transcriptionTimeoutMillis > 0 && limits.generationTimeoutMillis > 0
}

package org.example.qvackeyboard.workflows

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.example.qvackeyboard.core.*

/** One stage interpreter for every action; model/SDK types stay behind capability ports. */
class DefaultProcessText(
    resolver: InstructionResolver,
    private val generator: TextGenerator,
    private val diagnostics: WorkflowDiagnostics,
    private val translation: TranslationWorkflow? = null,
) : ProcessText {
    private val planner = TextPipelinePlanner(resolver)

    override fun prepare(text: PrivateText, request: InputRequest, origin: InputOrigin): TextProcessing {
        val captured = request.detached()
        return Execution(planner.prepare(text, captured, origin), captured)
    }

    private inner class Execution(prepared: PipelinePreparation, request: InputRequest) : TextProcessing {
        private val lock = Mutex()
        private var prepared: PipelinePreparation? = prepared
        private var request: InputRequest? = request
        private var sourceLanguage: String? = null

        override suspend fun run(sourceOverride: String?): ProcessingOutcome {
            if (!lock.tryLock()) return ProcessingOutcome.Rejected(FailureCode.INVALID_REQUEST)
            return try {
                currentCoroutineContext().ensureActive()
                val request = request ?: return ProcessingOutcome.Rejected(FailureCode.INVALID_REQUEST)
                val plan = when (val value = prepared) {
                    is PipelinePreparation.Planned -> value.plan
                    is PipelinePreparation.Refused -> return value.outcome
                    null -> return ProcessingOutcome.Rejected(FailureCode.INVALID_REQUEST)
                }
                if (sourceOverride != null && (sourceOverride !in plan.sourceChoices ||
                    sourceLanguage != null && sourceLanguage != sourceOverride))
                    return ProcessingOutcome.Rejected(FailureCode.INVALID_REQUEST)
                // Retry starts with captured input, never a previous attempt's
                // polished/pivot/translated text. Only validated language metadata persists.
                var text = plan.input
                diagnostics.record(plan.route)
                for (step in plan.steps) {
                    currentCoroutineContext().ensureActive()
                    val invalid = invalidText(text, request.limits)
                    if (invalid != null) return invalid
                    when (step) {
                        is TextStep.ResolveSource -> if (sourceLanguage == null) {
                            val source = sourceOverride ?: step.source
                            val outcome = translation?.resolveSource(source, step.target, plan.input, request, step.speechLanguageHint)
                                ?: Outcome.Failed(FailureCode.UNSUPPORTED_CAPABILITY)
                            currentCoroutineContext().ensureActive()
                            when (outcome) {
                                is Outcome.Success -> sourceLanguage = outcome.value
                                is Outcome.Failed -> return failure(outcome.code)
                            }
                        }
                        is TextStep.Prompt -> {
                            if (step.modifier) {
                                diagnostics.record(WorkflowDiagnostic.MODIFIER_STARTED)
                                diagnostics.record(WorkflowDiagnostic.ROUTE_PROMPT)
                            }
                            val instruction = if (step.preserveSource) {
                                val source = sourceLanguage ?: return ProcessingOutcome.Rejected(FailureCode.INVALID_REQUEST)
                                PrivateText(step.instruction.value + "\n\nThe source language code is $source. " +
                                    "Keep the output in that source language; do not translate. Preserve meaning, proper names, " +
                                    "numbers and facts. Do not invent details. Return only the revised text.")
                            } else step.instruction
                            val size = instruction.value.codePointCount(0, instruction.value.length).toLong() +
                                text.value.codePointCount(0, text.value.length)
                            if (size > request.limits.maxInputCodePoints)
                                return ProcessingOutcome.Rejected(FailureCode.INPUT_TOO_LARGE)
                            when (val outcome = generate(text, instruction, request)) {
                                is Outcome.Success -> text = outcome.value
                                is Outcome.Failed -> return failure(outcome.code)
                            }
                        }
                        is TextStep.Translate -> {
                            val source = sourceLanguage ?: return ProcessingOutcome.Rejected(FailureCode.INVALID_REQUEST)
                            when (val outcome = translation?.translate(text, source, step.target, request)
                                ?: Outcome.Failed(FailureCode.UNSUPPORTED_CAPABILITY)) {
                                is Outcome.Success -> text = outcome.value
                                is Outcome.Failed -> return failure(outcome.code)
                            }
                        }
                    }
                    currentCoroutineContext().ensureActive()
                }
                invalidText(text, request.limits) ?: ProcessingOutcome.Ready(text)
            } finally { lock.unlock() }
        }

        override fun close() {
            check(lock.tryLock()) { "Processing still active" }
            try { prepared = null; request = null; sourceLanguage = null }
            finally { lock.unlock() }
        }
    }

    private fun invalidText(text: PrivateText, limits: ProcessingLimits): ProcessingOutcome? = when {
        text.value.isBlank() -> ProcessingOutcome.Failed(FailureCode.INVALID_OUTPUT)
        text.value.codePointCount(0, text.value.length) > limits.maxInputCodePoints -> ProcessingOutcome.Rejected(FailureCode.INPUT_TOO_LARGE)
        else -> null
    }

    private fun failure(code: FailureCode): ProcessingOutcome =
        when (code) {
            FailureCode.INPUT_TOO_LARGE, FailureCode.TRANSLATION_SENTENCE_TOO_LONG -> ProcessingOutcome.Rejected(code)
            else -> ProcessingOutcome.Failed(code)
        }

    private suspend fun generate(text: PrivateText, instruction: PrivateText, request: InputRequest): Outcome<PrivateText> {
        val route = when (val selected = request.inference.text) {
            is TextRoutePlan.Unavailable -> return Outcome.Failed(selected.code)
            is TextRoutePlan.Available -> selected
        }
        return try {
            // The adapter owns separate load/decode deadlines; reserve bounded cleanup overhead.
            withTimeout(Math.addExact(route.timeoutMillis(request.limits), 10_000L)) {
                generator.generate(GenerationRequest(request.operation.reference, instruction, text, route.model, request.limits))
            }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Outcome.Failed(FailureCode.DEADLINE_EXCEEDED)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            diagnostics.record(WorkflowDiagnostic.ADAPTER_FAILED)
            Outcome.Failed(FailureCode.ADAPTER_FAILED)
        }
    }
}

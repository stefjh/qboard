package org.example.qvackeyboard.runtime

import kotlinx.coroutines.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.TextGenerator

/** Text-specific budget and output validation, independent of speech and downloads. */
internal class LocalTextGenerator(
    private val catalog: List<ApprovedTextModel>,
    private val models: LocalModelStore,
    private val runtime: LocalRuntimeSession,
    private val qualification: ModelQualification,
) : TextGenerator {
    override suspend fun generate(request: GenerationRequest): Outcome<PrivateText> = runtime.execute { lease ->
        val model = when (val selection = request.model) {
            ModelSelection.Recommended -> catalog.firstOrNull()
            is ModelSelection.Selected -> catalog.singleOrNull { it.id == selection.model }
        } ?: return@execute Outcome.Failed(FailureCode.MODEL_MISSING)
        val qualified = qualification.check(model)
        if (qualified is Outcome.Failed) return@execute qualified
        if (!TextGenerationPolicy.fits(request, model)) return@execute Outcome.Failed(FailureCode.INPUT_TOO_LARGE)
        val file = models.verifiedFile(model.artifact) ?: return@execute Outcome.Failed(FailureCode.MODEL_MISSING)
        runtime.activity(Capability.TEXT_GENERATION, InferencePhase.LOADING, model.name)
        val (connection, id) = runtime.stage(RuntimeStage.TEXT_LOAD_STARTED, RuntimeStage.TEXT_LOAD_READY,
            RuntimeStage.TEXT_LOAD_FAILED, request.limits.loadTimeoutMillis, FailureCode.MODEL_LOAD_TIMEOUT) {
            val connection = lease.connection()
            connection to connection.loadText(file, model)
        }
        currentCoroutineContext().ensureActive()
        lease.processing()
        runtime.activity(Capability.TEXT_GENERATION, InferencePhase.RUNNING, model.name)
        val generated = runtime.stage(RuntimeStage.TEXT_GENERATION_STARTED, RuntimeStage.TEXT_GENERATION_READY,
            RuntimeStage.TEXT_GENERATION_FAILED, request.limits.generationTimeoutMillis, FailureCode.GENERATION_TIMEOUT) {
            connection.generate(id, request)
        }
        TextGenerationPolicy.validate(generated, request.limits.maxOutputTokens)
    }
}

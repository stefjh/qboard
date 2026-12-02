package org.example.qvackeyboard.runtime

import kotlinx.coroutines.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.TextTranslator
import java.io.File

/** Model-pack routing and translation stay outside the generic workflow and other capabilities. */
internal class LocalTextTranslator(
    private val catalog: List<ApprovedTranslationModel>,
    private val models: LocalModelStore,
    private val runtime: LocalRuntimeSession,
) : TextTranslator {
    override val languages get() = catalog.flatMap { it.languages }.toSet()
    override fun supports(source: String, target: String): Boolean = translationPack(source, target) != null

    override fun timeoutMillis(source: String, target: String, limits: ProcessingLimits): Long {
        val pack = requireNotNull(translationPack(source, target))
        return Math.multiplyExact(Math.addExact(limits.localTextTimeoutMillis, 10_000L),
            TranslationRoute.plan(source, target, pack.languages).size.toLong())
    }

    private fun translationPack(source: String, target: String) =
        catalog.firstOrNull { source in it.languages && target in it.languages }

    /** Reuse the same owner per stage; English pivots stay in memory, and every stage is unloaded. */
    override suspend fun translate(request: TranslationRequest): Outcome<PrivateText> {
        val model = translationPack(request.source, request.target)
            ?: return Outcome.Failed(FailureCode.LANGUAGE_UNSUPPORTED)
        var input = request.input
        for (stage in TranslationRoute.plan(request.source, request.target, model.languages)) {
            currentCoroutineContext().ensureActive()
            val stageInput = input
            try { EuroNanoProtocol.input(stageInput, stage) }
            catch (failure: RuntimeStepFailure) { return Outcome.Failed(failure.code) }
            val outcome = runtime.execute { lease ->
                val files = verifiedDirection(model, stage)
                    ?: return@execute Outcome.Failed(FailureCode.MODEL_MISSING)
                runtime.activity(Capability.TRANSLATION, InferencePhase.LOADING, model.name)
                val (connection, id) = runtime.stage(RuntimeStage.TRANSLATION_LOAD_STARTED, RuntimeStage.TRANSLATION_LOAD_READY,
                    RuntimeStage.TRANSLATION_LOAD_FAILED, request.limits.loadTimeoutMillis, FailureCode.MODEL_LOAD_TIMEOUT) {
                    val connection = lease.connection()
                    connection to connection.loadTranslation(files.weights, files.vocab, stage, request.limits.maxOutputTokens)
                }
                lease.processing()
                runtime.activity(Capability.TRANSLATION, InferencePhase.RUNNING, model.name)
                val output = runtime.stage(RuntimeStage.TRANSLATION_STARTED, RuntimeStage.TRANSLATION_READY,
                    RuntimeStage.TRANSLATION_FAILED, request.limits.generationTimeoutMillis, FailureCode.GENERATION_TIMEOUT) {
                    connection.translate(id, stageInput, stage)
                }
                TranslationOutputPolicy.validate(output, request.limits.maxOutputTokens)
            }
            when (outcome) { is Outcome.Failed -> return outcome; is Outcome.Success -> input = outcome.value }
        }
        return Outcome.Success(input)
    }

    private data class TranslationFiles(val weights: File, val vocab: File)

    private suspend fun verifiedDirection(model: ApprovedTranslationModel, stage: TranslationStage): TranslationFiles? {
        val direction = if (stage.source == "en") "en" else "xx"
        val weights = models.verifiedFile(model.files.getValue("$direction-model")) ?: return null
        val vocab = models.verifiedFile(model.files.getValue("$direction-vocab")) ?: return null
        return TranslationFiles(weights, vocab)
    }
}

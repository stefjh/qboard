package org.example.qvackeyboard.wiring

import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

/** Ordinary text stays local. Workspace actions have a separate explicit consent boundary. */
internal class TextInferenceProviders(
    private val local: LocalCapabilities,
    private val selectedLocalText: () -> ModelId,
) {
    fun plan(speech: ModelSelection, limits: ProcessingLimits): Outcome<InferencePlan> = try {
        Outcome.Success(InferencePlan.capture(speech,
            TextRoutePlan.Local(ModelSelection.Selected(selectedLocalText())), limits))
    } catch (_: Exception) { Outcome.Failed(FailureCode.MODEL_MISSING) }

    fun bindings(diagnostics: WorkflowDiagnostics) = InferenceBindingFactory { request ->
        val captured = request.inference.text
        val model = ((captured as? TextRoutePlan.Local)?.model as? ModelSelection.Selected)?.model
        val available = model != null && local.models.catalog(Capability.TEXT_GENERATION).any { it.id == model }
        val failure = (captured as? TextRoutePlan.Unavailable)?.code ?: FailureCode.MODEL_MISSING
        if (!available && InferenceRequirements.of(request.preset, request.parameters, request.modifiers.isNotEmpty()).text)
            Outcome.Failed(failure)
        else {
            val generator = if (available) local.text else object : TextGenerator {
                override suspend fun generate(request: GenerationRequest): Outcome<PrivateText> = Outcome.Failed(failure)
            }
            val processor = DefaultProcessText(LeadingCommandResolver(), generator, diagnostics,
                TranslationWorkflow(GenerativeLanguageDetector(generator), local.translation, diagnostics))
            Outcome.Success(FixedInferenceBinding(local.speech, processor, RouteExposure(InferenceExposure.ON_DEVICE)))
        }
    }
}

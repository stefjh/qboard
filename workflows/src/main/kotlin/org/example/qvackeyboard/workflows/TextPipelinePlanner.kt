package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*

/** Stage descriptions, not callbacks, scripts or named product modes. No input leaves workflows. */
internal sealed interface TextStep {
    data class ResolveSource(val source: String, val target: String, val speechLanguageHint: String? = null) : TextStep
    data class Prompt(val instruction: PrivateText, val modifier: Boolean, val preserveSource: Boolean) : TextStep
    data class Translate(val target: String) : TextStep
}

internal data class TextPipeline(val input: PrivateText, val steps: List<TextStep>,
    val route: WorkflowDiagnostic, val sourceChoices: Set<String>)
internal sealed interface PipelinePreparation {
    data class Planned(val plan: TextPipeline) : PipelinePreparation
    data class Refused(val outcome: ProcessingOutcome) : PipelinePreparation
}

/** Resolve commands exactly once and validate the whole bounded plan before any model call. */
internal class TextPipelinePlanner(private val resolver: InstructionResolver) {
    fun prepare(text: PrivateText, request: InputRequest, origin: InputOrigin = InputOrigin.EXPLICIT_TEXT): PipelinePreparation {
        fun refuse(outcome: ProcessingOutcome) = PipelinePreparation.Refused(outcome)
        if (text.value.isBlank()) return refuse(ProcessingOutcome.Rejected(FailureCode.INVALID_OUTPUT))
        if (text.value.codePointCount(0, text.value.length) > request.limits.maxInputCodePoints)
            return refuse(ProcessingOutcome.Rejected(FailureCode.INPUT_TOO_LARGE))
        if (request.modifiers.size > 4 || request.modifiers.any { it.preset.processing !is PresetProcessing.Transform })
            return refuse(ProcessingOutcome.Rejected(FailureCode.INVALID_REQUEST))
        val resolution = resolver.resolve(text, request.preset, request.parameters)
        if (resolution is InstructionResolution.InvalidCommand)
            return refuse(ProcessingOutcome.InvalidCommand(resolution.reason))
        val prompts = mutableListOf<TextStep.Prompt>()
        for (stage in request.modifiers) {
            // Generated input never re-enters leading-command detection. Expand the
            // modifier's declared parameters now, not during a later mutable retry.
            when (val resolved = PresetInstructionResolver.resolve(text, stage.preset, stage.parameters)) {
                is InstructionResolution.Transform -> prompts.add(TextStep.Prompt(resolved.instruction, true,
                    resolution is InstructionResolution.Translate))
                is InstructionResolution.InvalidCommand -> return refuse(ProcessingOutcome.InvalidCommand(resolved.reason))
                else -> return refuse(ProcessingOutcome.Rejected(FailureCode.INVALID_REQUEST))
            }
        }
        val steps = mutableListOf<TextStep>()
        val input: PrivateText
        val route: WorkflowDiagnostic
        var sourceChoices = emptySet<String>()
        when (resolution) {
            is InstructionResolution.PassThrough -> {
                input = resolution.text; route = WorkflowDiagnostic.ROUTE_PASS_THROUGH
                steps.addAll(prompts)
            }
            is InstructionResolution.Transform -> {
                input = resolution.input; route = WorkflowDiagnostic.ROUTE_PROMPT
                steps.add(TextStep.Prompt(resolution.instruction, false, false))
                steps.addAll(prompts)
            }
            is InstructionResolution.Translate -> {
                input = resolution.input; route = WorkflowDiagnostic.ROUTE_TRANSLATION
                val speechHint = if (origin == InputOrigin.SPEECH) (request.language as? LanguagePreference.Explicit)?.languageTag else null
                steps.add(TextStep.ResolveSource(resolution.source, resolution.target, speechHint))
                steps.addAll(prompts)
                steps.add(TextStep.Translate(resolution.target))
                if (request.preset.processing !is PresetProcessing.Translate)
                    return refuse(ProcessingOutcome.Rejected(FailureCode.INVALID_REQUEST))
                sourceChoices = PresetParameters.translationSources(request.preset).map { it.value }.toSet()
            }
            is InstructionResolution.InvalidCommand -> error("Invalid command handled before planning")
        }
        return PipelinePreparation.Planned(TextPipeline(input, steps.toList(), route, sourceChoices))
    }
}

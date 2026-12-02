package org.example.qvackeyboard.core

@JvmInline value class ModelId(val value: String)

/** Opaque epoch issued by the editor adapter; never an Android connection or recipient identity. */
@JvmInline value class EditorTarget(val value: String)

sealed interface LanguagePreference {
    data object Auto : LanguagePreference
    data object Mixed : LanguagePreference
    data class Explicit(val languageTag: String) : LanguagePreference
}

sealed interface ModelSelection {
    data object Recommended : ModelSelection
    data class Selected(val model: ModelId) : ModelSelection
}

/** A failed route has neither a provider nor a model to accidentally dispatch to. */
sealed interface TextRoutePlan {
    sealed interface Available : TextRoutePlan {
        val model: ModelSelection
        fun timeoutMillis(limits: ProcessingLimits): Long = limits.localTextTimeoutMillis
    }
    data class Local(override val model: ModelSelection) : Available
    data class Unavailable(val code: FailureCode) : TextRoutePlan
}

data class InferenceSelection(val speech: ModelSelection, val text: TextRoutePlan) {
    constructor(speech: ModelSelection, localText: ModelSelection) : this(speech, TextRoutePlan.Local(localText))
}

/** Validated policy supplied by composition; no unmeasured device limits hidden as defaults. */
data class ProcessingLimits(
    val maxRecordingMillis: Long,
    val maxInputCodePoints: Int,
    val maxOutputTokens: Int,
    val loadTimeoutMillis: Long,
    val transcriptionTimeoutMillis: Long,
    val generationTimeoutMillis: Long,
) {
    val localTextTimeoutMillis get() = Math.addExact(loadTimeoutMillis, generationTimeoutMillis)
}

/** One composition snapshot: selecting a provider cannot capture its limits from another revision. */
class InferencePlan private constructor(val selection: InferenceSelection, val limits: ProcessingLimits) {
    companion object {
        fun capture(speech: ModelSelection, text: TextRoutePlan, limits: ProcessingLimits) = InferencePlan(
            InferenceSelection(speech, text), limits)
    }
}

data class PromptStage(val preset: PromptPreset, val parameters: Map<String, String> = emptyMap())

/** Acquisition fact supplied by the session, not inferred from a speech preference or text contents. */
enum class InputOrigin { SPEECH, EXPLICIT_TEXT }

/** Copy at submission. Saving preferences later cannot retarget or change this operation. */
data class InputRequest(
    val operation: OperationId,
    val target: EditorTarget,
    val preset: PromptPreset,
    val language: LanguagePreference,
    val inference: InferenceSelection,
    val limits: ProcessingLimits,
    val parameters: Map<String, String> = emptyMap(),
    val modifiers: List<PromptStage> = emptyList(),
)

/** All callers share one defensive snapshot boundary; operation authority keeps its original identity. */
fun InputRequest.detached(): InputRequest = copy(preset = preset.detached(), parameters = parameters.toMap(),
    modifiers = modifiers.map { it.copy(preset = it.preset.detached(), parameters = it.parameters.toMap()) })

/** No path, URI, audio buffer or microphone access crosses into the domain. */
@JvmInline value class AudioId(val value: String)

data class AudioFormat(val sampleRateHz: Int, val channelCount: Int, val bitsPerSample: Int)
data class RecordedAudio(val id: AudioId, val format: AudioFormat, val durationMillis: Long)

data class TranscriptionRequest(
    val operation: OperationReference,
    val audio: RecordedAudio,
    val language: LanguagePreference,
    val model: ModelSelection,
    val limits: ProcessingLimits,
)

data class TranslationRequest(
    val operation: OperationReference, val input: PrivateText, val source: String, val target: String,
    val limits: ProcessingLimits,
)

data class GenerationRequest(
    val operation: OperationReference,
    val instruction: PrivateText,
    val input: PrivateText,
    val model: ModelSelection,
    val limits: ProcessingLimits,
    val temperature: Double = 0.2,
)

sealed interface InstructionResolution {
    data class PassThrough(val text: PrivateText) : InstructionResolution
    data class Transform(val instruction: PrivateText, val input: PrivateText) : InstructionResolution
    data class Translate(val source: String, val target: String, val input: PrivateText) : InstructionResolution
    data class InvalidCommand(val reason: CommandProblem) : InstructionResolution
}

enum class CommandProblem { INCOMPLETE, EMPTY_INSTRUCTION, EMPTY_INPUT, INVALID_PARAMETERS }
enum class Capability { TRANSCRIPTION, TEXT_GENERATION, TRANSLATION }

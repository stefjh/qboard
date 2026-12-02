package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*

/** Pure resolution; leading spoken commands override even a pass-through preset. No I/O. */
interface InstructionResolver {
    fun resolve(text: PrivateText, preset: PromptPreset, parameters: Map<String, String> = emptyMap()): InstructionResolution
}

sealed interface ProcessingOutcome {
    data class Ready(val text: PrivateText) : ProcessingOutcome
    data class InvalidCommand(val reason: CommandProblem) : ProcessingOutcome
    /** Rejected input/policy must not become insertable via the original-text recovery action. */
    data class Rejected(val code: FailureCode) : ProcessingOutcome
    data class Failed(val code: FailureCode) : ProcessingOutcome
}

/** Prepare once per acquired input. The session owns the execution through retries and cleanup. */
interface ProcessText {
    fun prepare(text: PrivateText, request: InputRequest, origin: InputOrigin = InputOrigin.EXPLICIT_TEXT): TextProcessing
}

/** Sequential attempts only. Retains a plan/original input and bounded facts, never a native worker. */
interface TextProcessing {
    suspend fun run(sourceOverride: String? = null): ProcessingOutcome
    /** Call after run returns/cancels; release private references on every terminal path. */
    fun close()
}

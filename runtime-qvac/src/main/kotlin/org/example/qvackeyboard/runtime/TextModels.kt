package org.example.qvackeyboard.runtime

import org.example.qvackeyboard.core.*

/** Text weights use the same verified artifact store/acquisition path as speech. */
internal data class ApprovedTextModel(
    override val id: ModelId, override val name: String,
    val artifact: ModelArtifact, val binding: QvacModelBinding,
    override val description: String,
    val contextTokens: Int, val threads: Int,
    override val license: LocalModelLicense? = null,
) : ApprovedModel {
    override val artifacts get() = listOf(artifact)
    override val importArtifact get() = artifact
}

/** SDK completion envelopes never become editor text. */
internal data class GeneratedText(val text: PrivateText, val stopReason: String?, val toolCalls: Int, val generatedTokens: Double?)

internal object TextGenerationPolicy {
    // The pinned Qwen byte-level tokenizer cannot exceed one token per UTF-8 byte.
    // Reserve 512 further tokens for the two-message chat template and delimiters.
    // This deliberately rejects some fitting inputs rather than silently truncating.
    fun fits(request: GenerationRequest, model: ApprovedTextModel): Boolean {
        val bytes = request.instruction.value.toByteArray(Charsets.UTF_8).size.toLong() +
            request.input.value.toByteArray(Charsets.UTF_8).size
        return request.instruction.value.isNotBlank() && request.input.value.isNotBlank() &&
            request.limits.maxOutputTokens in 1..512 && model.contextTokens in 1024..4096 &&
            bytes + 512 + request.limits.maxOutputTokens <= model.contextTokens
    }

    fun validate(result: GeneratedText, limit: Int): Outcome<PrivateText> {
        return org.example.qvackeyboard.workflows.FinalTextPolicy.validate(result.text, limit,
            result.generatedTokens, result.stopReason == "eos", result.toolCalls != 0)
    }
}

/** Pinned QVAC 0.22 emits a success Done with no reason for ordinary EOS.
 * A missing reason alone proves nothing: require the terminal event, no error,
 * and native decode statistics below the output limit before normalizing it. */
internal object PinnedCompletionContract {
    fun stopReason(reason: String?, cleanTerminal: Boolean, generatedTokens: Double?, limit: Int): String? {
        if (!cleanTerminal || limit <= 0 || generatedTokens == null || !generatedTokens.isFinite() ||
            generatedTokens < 0 || generatedTokens % 1.0 != 0.0 || generatedTokens >= limit) return null
        return if (reason == null || reason == "eos") "eos" else reason
    }
}

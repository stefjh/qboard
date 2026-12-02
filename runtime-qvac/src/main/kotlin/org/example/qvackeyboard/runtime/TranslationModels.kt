package org.example.qvackeyboard.runtime

import org.example.qvackeyboard.core.*

/** A selectable pack owns several individually verified artifacts; no partial pack is ready. */
internal data class ApprovedTranslationModel(
    override val id: ModelId, override val name: String, override val description: String,
    val languages: Set<String>, val files: Map<String, ModelArtifact>,
    override val license: LocalModelLicense? = null,
) : ApprovedModel {
    init { require(files.isNotEmpty()) }
    override val artifacts get() = files.values.toList()
}
internal data class TranslationStage(val source: String, val target: String)
internal object TranslationRoute {
    fun plan(source: String, target: String, languages: Set<String>): List<TranslationStage> {
        require(source in languages && target in languages)
        return when {
            source == target -> emptyList()
            source == "en" || target == "en" -> listOf(TranslationStage(source, target))
            else -> listOf(TranslationStage(source, "en"), TranslationStage("en", target))
        }
    }
}
internal data class NativeTranslation(val text: PrivateText, val terminalCount: Int, val tokens: Double?)
internal object TranslationOutputPolicy {
    fun validate(value: NativeTranslation, limit: Int): Outcome<PrivateText> {
        val count = value.tokens
        return if (value.terminalCount != 1 || value.text.value.isBlank() || value.text.value.length > 32_000 ||
            count == null || !count.isFinite() || count < 0 || count % 1.0 != 0.0 || count >= limit ||
            "<|" in value.text.value || "##" in value.text.value) Outcome.Failed(FailureCode.INVALID_OUTPUT)
        else Outcome.Success(value.text)
    }
}

/** Pinned vendor compatibility stays here, never in preset/UI routing. The addon
 * adds Firefox's >>por<< for en:pt, which corrupts EuroNano's ##PT convention.
 * Its native Bergamot loader uses only weights/vocabs, not these language labels.
 * Neutral labels disable that JS prefix; the verified model tag selects output.
 */
internal object EuroNanoProtocol {
    fun nativeDirection(stage: TranslationStage): TranslationStage =
        if (stage.source == "en") TranslationStage("en", "en") else stage
    /** Bergamot splits paragraphs into sentences before encoding. Each sentence
     * needs its own target tag. Bound UTF-8 bytes conservatively below the native
     * hard-coded 128-token split, since this SDK exposes no tokenizer for NMT.
     * Refuse excess rather than let a second untagged native fragment change language.
     */
    fun input(text: PrivateText, stage: TranslationStage): PrivateText {
        if (stage.source != "en") return text
        val tagged = text.value.split('\n').joinToString("\n") { line ->
            val iterator = java.text.BreakIterator.getSentenceInstance(java.util.Locale.ENGLISH)
            iterator.setText(line)
            val result = StringBuilder()
            var start = iterator.first()
            var end = iterator.next()
            while (end != java.text.BreakIterator.DONE) {
                val sentence = line.substring(start, end)
                if (sentence.isNotBlank()) {
                    if (sentence.toByteArray(Charsets.UTF_8).size > 120) throw RuntimeStepFailure(FailureCode.TRANSLATION_SENTENCE_TOO_LONG)
                    result.append("##${stage.target.uppercase(java.util.Locale.ROOT)} ")
                }
                result.append(sentence)
                start = end; end = iterator.next()
            }
            result.toString()
        }
        return PrivateText(tagged)
    }
}

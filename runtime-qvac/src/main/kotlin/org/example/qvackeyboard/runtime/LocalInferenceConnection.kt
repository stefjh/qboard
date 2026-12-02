package org.example.qvackeyboard.runtime

import java.io.File
import org.example.qvackeyboard.core.DownloadProgress
import org.example.qvackeyboard.core.GenerationRequest
import org.example.qvackeyboard.core.PrivateText

/** Operations implemented by the pinned SDK worker. SDK types stay inside its adapter. */
internal interface LocalInferenceConnection : RuntimeConnection {
    suspend fun load(file: File, model: ApprovedSpeechModel, language: String): String
    suspend fun download(model: ModelArtifact, progress: (DownloadProgress) -> Unit): File
    suspend fun loadText(file: File, model: ApprovedTextModel): String
    suspend fun generate(modelId: String, request: GenerationRequest): GeneratedText
    suspend fun loadTranslation(model: File, vocab: File, stage: TranslationStage, limit: Int): String
    suspend fun translate(modelId: String, input: PrivateText, stage: TranslationStage): NativeTranslation
    suspend fun transcribe(modelId: String, audio: ByteArray): PrivateText
}
internal fun interface LocalConnectionFactory {
    suspend fun open(claimPartial: (RuntimeConnection) -> Unit): LocalInferenceConnection
}

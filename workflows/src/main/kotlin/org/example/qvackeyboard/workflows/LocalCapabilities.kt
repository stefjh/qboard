package org.example.qvackeyboard.workflows

import kotlinx.coroutines.flow.StateFlow
import org.example.qvackeyboard.core.*
import java.io.InputStream

enum class ModelInstallation { MISSING, INTEGRITY_MISMATCH, INCOMPATIBLE, VERIFIED }

interface LocalModelManagement {
    /** In-memory, preferred-first snapshot; does not verify weights or start the engine. */
    fun catalog(capability: Capability): List<LocalModelDescriptor>
    /** Unavailable storage must fail visibly; it is not evidence that a model is simply missing. */
    suspend fun verification(id: ModelId): ModelInstallation
    /** Cheap inventory for the keyboard. Inference still verifies each artifact before loading it. */
    suspend fun isPresent(id: ModelId): Boolean
    suspend fun storedBytes(): Long
    suspend fun download(id: ModelId, progress: (ModelDownloadStatus) -> Unit): Outcome<Unit>
    suspend fun import(id: ModelId, source: ModelImportSource): Outcome<Unit>
}

/** One inert, one-use source. Android URIs and provider handles stay in the platform adapter.
 * close may race a blocked open/read: it must cancel acquisition and close handles acquired late.
 * Closing can itself block; the runtime owns its thread and requires cleanup acknowledgement. */
interface ModelImportSource : AutoCloseable {
    fun open(): InputStream
    override fun close()
}

/** Model installation and runtime residency are independent. */
interface LocalRuntimeControl {
    val state: StateFlow<LocalRuntimeState>
    val activity: StateFlow<InferenceActivity?>
    /** Release idle speech residency without cancelling current inference. */
    fun evictWarmSpeech() = Unit
    suspend fun cancelAndUnload(): Outcome<Unit>
}

/** Private bytes from the owning recording store. The caller owns erasing the returned buffer. */
fun interface RecordedAudioReader {
    suspend fun read(recording: RecordedAudio): Outcome<ByteArray>
}

/** Assembly publishes narrow ports. They may share a worker without exposing its type. */
class LocalCapabilities(
    val speech: SpeechRecognizer,
    val text: TextGenerator,
    val translation: TextTranslator,
    val models: LocalModelManagement,
    val status: LocalRuntimeControl,
)

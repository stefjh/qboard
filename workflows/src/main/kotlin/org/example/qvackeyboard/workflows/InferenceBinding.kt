package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf

/**
 * Bind existing in-memory configuration only. No IO, worker acquisition or secret
 * decryption: admission calls this under its short ownership lock. The returned
 * scope owns a fixed provider/model choice across every stage and explicit retry.
 */
fun interface InferenceBindingFactory {
    fun bind(request: InputRequest): Outcome<OperationInference>
}

enum class InferenceClosure { RELEASED, REMOTE_STOP_UNCONFIRMED, BLOCKED }

/** Remote request ownership is distinct from local worker/model ownership. */
interface OperationResources {
    /** Metadata only. Session owns collection; this must never start inference or network work. */
    val exposure: Flow<RouteExposure> get() = emptyFlow()
    suspend fun close(): InferenceClosure
}

interface OperationInference : OperationResources {
    val recognizer: SpeechRecognizer
    val processor: ProcessText
}

class FixedInferenceBinding(
    override val recognizer: SpeechRecognizer,
    override val processor: ProcessText,
    route: RouteExposure? = null,
) : OperationInference {
    override val exposure = route?.let { flowOf(it) } ?: emptyFlow()
    override suspend fun close() = InferenceClosure.RELEASED
}

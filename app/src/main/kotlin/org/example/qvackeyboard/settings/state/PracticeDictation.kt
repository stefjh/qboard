package org.example.qvackeyboard.settings.state

import java.util.UUID
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.example.qvackeyboard.core.OperationId
import org.example.qvackeyboard.workflows.DictationTiming

/** The Settings field and the IME share this process-local route. It carries no text. */
internal class PracticeDictation {
    private var current: Session? = null
    private var pending: OperationId? = null

    inner class Session internal constructor() : AutoCloseable {
        val editorOptions = "qboard.practice.${UUID.randomUUID()}"
        private val deliveries = MutableSharedFlow<DictationTiming>(extraBufferCapacity = 1)
        val timings = deliveries.asSharedFlow()

        internal fun publish(timing: DictationTiming) { deliveries.tryEmit(timing) }

        override fun close() = synchronized(this@PracticeDictation) {
            if (current === this) {
                current = null
                pending = null
            }
        }
    }

    @Synchronized fun open(): Session {
        pending = null
        return Session().also { current = it }
    }

    @Synchronized fun admitted(editorOptions: String?, operation: OperationId) {
        pending = operation.takeIf { editorOptions != null && editorOptions == current?.editorOptions }
    }

    @Synchronized fun delivered(timing: DictationTiming) {
        if (pending == timing.operation) {
            pending = null
            current?.publish(timing)
        }
    }
}

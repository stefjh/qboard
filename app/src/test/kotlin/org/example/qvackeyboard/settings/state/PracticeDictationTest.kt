package org.example.qvackeyboard.settings.state

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.example.qvackeyboard.core.LanguagePreference
import org.example.qvackeyboard.core.ModelSelection
import org.example.qvackeyboard.core.OperationId
import org.example.qvackeyboard.workflows.DictationTiming
import org.junit.Test

class PracticeDictationTest {
    @Test
    fun onlyDeliveryForCurrentPracticeFieldAndOperationIsAccepted() = runBlocking {
        val practice = PracticeDictation()
        val previous = practice.open()
        val session = practice.open()
        val deliveries = Channel<DictationTiming>(Channel.UNLIMITED)
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            session.timings.collect { deliveries.send(it) }
        }
        try {
            val operation = OperationId("practice")
            val timing = DictationTiming(operation, ModelSelection.Recommended,
                LanguagePreference.Explicit("es"), 2_500, 3_000)
            practice.admitted(previous.editorOptions, operation)
            practice.delivered(timing)
            yield()
            check(deliveries.tryReceive().isFailure)

            practice.admitted(session.editorOptions, operation)
            practice.delivered(timing.copy(operation = OperationId("another operation")))
            yield()
            check(deliveries.tryReceive().isFailure)

            previous.close()
            practice.delivered(timing)
            check(withTimeout(1_000) { deliveries.receive() } == timing)
            practice.delivered(timing)
            session.close()
            practice.admitted(session.editorOptions, operation)
            practice.delivered(timing)
            yield()
            check(deliveries.tryReceive().isFailure)
        } finally {
            session.close()
            collector.cancelAndJoin()
        }
    }
}

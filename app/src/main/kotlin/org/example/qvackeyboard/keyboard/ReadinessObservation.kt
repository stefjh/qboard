package org.example.qvackeyboard.keyboard

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.example.qvackeyboard.workflows.InferenceRequirements

/** Only the latest visible keyboard and preset can publish asynchronous model checks. */
internal class ReadinessObservation(private val scope: CoroutineScope, private val render: () -> Unit) {
    var value = KeyboardReadiness()
        private set
    var generation = 0L
        private set
    private var job: Job? = null

    fun invalidate() {
        generation++
        job?.cancel()
    }

    fun refresh(required: InferenceRequirements,
                check: suspend ((KeyboardReadiness) -> Boolean) -> Unit) {
        invalidate()
        val started = generation
        value = KeyboardReadiness(required)
        render()
        job = scope.launch {
            try {
                check { next ->
                    if (generation != started) false else {
                        value = next
                        render()
                        true
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == started) {
                    value = value.failPending()
                    render()
                }
            }
        }
    }
}

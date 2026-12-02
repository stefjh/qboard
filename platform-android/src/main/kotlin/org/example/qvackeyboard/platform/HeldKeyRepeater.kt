package org.example.qvackeyboard.platform

import kotlinx.coroutines.*

/** Owns only repeat timing. The UI supplies an editor-epoch-checked action and
 * cancels on release, pointer exit, editor replacement or keyboard hiding. */
class HeldKeyRepeater(private val scope: CoroutineScope) {
    private var job: Job? = null
    fun start(initialDelayMillis: Long, intervalMillis: Long, action: () -> Boolean) {
        require(initialDelayMillis >= 0 && intervalMillis > 0)
        stop()
        job = scope.launch {
            delay(initialDelayMillis)
            while (isActive && action()) delay(intervalMillis)
        }
    }
    fun stop() { job?.cancel(); job = null }
}

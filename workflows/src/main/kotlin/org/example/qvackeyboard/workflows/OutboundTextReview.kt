package org.example.qvackeyboard.workflows

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest

class ReviewTicket internal constructor(val preview: OutboundText)

class OutboundReviewState internal constructor(val pending: ReviewTicket?, internal val pausedUntil: Long) {
    val isPaused: Boolean get() = pausedUntil != 0L
}

/** A pause waives repeated reading for recipients already confirmed in this window. */
class OutboundTextReview(private val elapsedMillis: () -> Long) {
    private class Wait(val ticket: ReviewTicket, val owner: Job?) {
        val answer = CompletableDeferred<Boolean>()
    }

    private val lock = Any()
    private var until = 0L
    private val recipients = mutableSetOf<TextDestination>()
    private var waiting: Wait? = null
    private val mutable = MutableStateFlow(OutboundReviewState(null, 0))
    internal val state = mutable.asStateFlow()

    suspend fun observe(render: (OutboundReviewState) -> Unit) {
        state.collectLatest { snapshot ->
            val left = snapshot.pausedUntil - elapsedMillis()
            if (!snapshot.isPaused || left > 0) render(snapshot)
            if (snapshot.isPaused) {
                if (left > 0) delay(left)
                refresh()
            }
        }
    }

    suspend fun authorize(preview: OutboundText): Boolean {
        val context = currentCoroutineContext()
        context.ensureActive()
        val wait = synchronized(lock) {
            expire()
            if (waiting != null) return false
            if (canSkip(preview)) return true
            Wait(ReviewTicket(preview), context[Job]).also {
                waiting = it
                publish()
            }
        }
        try {
            return wait.answer.await()
        } finally {
            synchronized(lock) {
                if (waiting === wait) {
                    waiting = null
                    publish()
                }
            }
        }
    }

    private fun canSkip(preview: OutboundText): Boolean =
        until != 0L && preview.destination in recipients && preview.origin == TextOrigin.USER_ACTION &&
            preview.text.value.none(Char::isEscapedInTextReview) &&
            (preview.summary === preview.text || preview.summary.value.none(Char::isEscapedInTextReview))

    fun approve(ticket: ReviewTicket, pause: Boolean) {
        val wait = synchronized(lock) {
            val current = waiting?.takeIf { it.ticket === ticket } ?: return
            // Cancellation can precede the suspended caller's cleanup on its dispatcher.
            if (current.owner?.isActive == false) return
            expire()
            if (pause && until == 0L) until = elapsedMillis() + PAUSE_MILLIS
            val destination = ticket.preview.destination
            if (until != 0L && (destination !is TextDestination.Desktop || destination.chat != null)) {
                recipients.add(destination)
            }
            waiting = null
            publish()
            current
        }
        wait.answer.complete(true)
    }

    fun dismiss(ticket: ReviewTicket) {
        val wait = synchronized(lock) {
            val current = waiting?.takeIf { it.ticket === ticket } ?: return
            waiting = null
            publish()
            current
        }
        wait.answer.complete(false)
    }

    fun dismissPending() { state.value.pending?.let(::dismiss) }

    fun resume() = synchronized(lock) {
        clearPause()
        publish()
    }

    fun refresh() = synchronized(lock) { expire() }

    private fun expire() {
        if (until != 0L && elapsedMillis() >= until) {
            clearPause()
            publish()
        }
    }

    private fun clearPause() {
        until = 0L
        recipients.clear()
    }

    private fun publish() { mutable.value = OutboundReviewState(waiting?.ticket, until) }

    private companion object {
        const val PAUSE_MILLIS = 60 * 60 * 1_000L
    }
}

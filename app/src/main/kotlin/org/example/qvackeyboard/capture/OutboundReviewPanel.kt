package org.example.qvackeyboard.capture

import android.content.Context
import android.os.SystemClock
import android.widget.Chronometer
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import org.example.qvackeyboard.R
import org.example.qvackeyboard.workflows.*

internal class OutboundReviewPanel(
    private val context: Context,
    private val command: (KeyboardCommand.Review) -> Unit,
) {
    private class ConsentLayout(context: Context) : LinearLayout(context) {
        private var blocked = false

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) blocked = false
            if (blocked) return true
            val obscured = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
            if (event.flags and obscured == 0) return super.dispatchTouchEvent(event)

            blocked = true
            // End an existing press even if the overlay disappears before the finger lifts.
            val cancel = MotionEvent.obtain(event)
            try {
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
            } finally { cancel.recycle() }
            return true
        }
    }

    val view: LinearLayout = ConsentLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        val padding = resources.getDimensionPixelSize(R.dimen.keyboard_padding)
        setPadding(padding, padding, padding, padding)
        setBackgroundColor(context.getColor(R.color.keyboard_background))
    }
    private var displayed: ReviewTicket? = null
    private var paused = false

    fun clear() {
        displayed = null
        paused = false
        view.removeAllViews()
        view.visibility = View.GONE
    }

    fun render(state: OutboundReviewState) {
        val ticket = state.pending
        val inWindow = state.isPaused
        if (displayed === ticket && paused == inWindow) return
        clear()
        displayed = ticket
        paused = inWindow
        if (ticket == null && !paused) return
        view.visibility = View.VISIBLE
        if (paused) button(R.string.text_review_resume) { command(KeyboardCommand.ResumeTextReview) }
        if (ticket == null) return

        val pending = ticket.preview
        val destination = pending.destination
        val caption = when (destination) {
            is TextDestination.Editor -> context.getString(R.string.text_review_editor, destination.packageName)
            is TextDestination.Desktop -> {
                val chat = destination.chat?.value ?: context.getString(R.string.text_review_new_chat)
                context.getString(R.string.text_review_desktop, destination.candidate.model.value,
                    destination.candidate.identity.workspace.value, chat, destination.candidate.identity.agent.value)
            }
        }
        label(caption)
        pending.remainingMillis?.let { remaining ->
            view.addView(Chronometer(context).apply {
                setTextColor(context.getColor(R.color.keyboard_text))
                isCountDown = true
                base = SystemClock.elapsedRealtime() + remaining()
                format = context.getString(R.string.text_review_time_left)
                start()
            })
        }
        label(pending.summary.value)
        if (pending.text !== pending.summary) {
            val full = label(pending.text.value).apply { visibility = View.GONE }
            button(R.string.text_review_show_full) {
                val reveal = full.visibility != View.VISIBLE
                full.visibility = if (reveal) View.VISIBLE else View.GONE
                it.setText(if (reveal) R.string.text_review_hide_full else R.string.text_review_show_full)
            }
        }
        val pause = CheckBox(context).apply {
            setTextColor(context.getColor(R.color.keyboard_text))
            setText(R.string.text_review_pause)
            visibility = if (paused) View.GONE else View.VISIBLE
        }
        view.addView(pause)
        button(if (destination is TextDestination.Editor) R.string.text_review_insert else R.string.text_review_send) {
            command(KeyboardCommand.ApproveText(ticket, pause.isChecked))
        }
        button(android.R.string.cancel) { command(KeyboardCommand.DismissText(ticket)) }
    }

    private fun label(value: String) = TextView(context).also {
        // Make direction overrides visible so they cannot disguise reviewed text.
        it.setTextColor(context.getColor(R.color.keyboard_text))
        it.text = buildString {
            for (char in value) {
                if (char.isEscapedInTextReview()) {
                    append("[U+").append(char.code.toString(16).uppercase().padStart(4, '0')).append(']')
                } else append(char)
            }
        }
        view.addView(it)
    }

    private fun button(resource: Int, click: (Button) -> Unit) {
        view.addView(Button(context).apply {
            setText(resource)
            setOnClickListener { click(this) }
        })
    }
}

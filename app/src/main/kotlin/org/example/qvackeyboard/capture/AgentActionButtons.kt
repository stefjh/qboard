package org.example.qvackeyboard.capture

import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import org.example.qvackeyboard.R
import org.example.qvackeyboard.workflows.AgentConversationMode

/** Both gestures share the current editor and admission state. Only the mode differs. */
internal class AgentActionButtons(private val ask: Button, choose: (AgentConversationMode) -> Unit) {
    private val fresh = Button(ask.context, null, 0, R.style.KeyboardToolbarButton).apply {
        setText(R.string.agent_new_chat)
        textSize = 11f
        minimumHeight = ask.minimumHeight
        visibility = View.GONE
        contentDescription = context.getString(R.string.agent_new_chat_help)
        tooltipText = contentDescription
        setOnClickListener { choose(AgentConversationMode.FRESH) }
    }
    init {
        ask.setOnClickListener { choose(AgentConversationMode.CONTINUE) }
        val column = ask.parent as LinearLayout
        column.addView(fresh, column.indexOfChild(ask) + 1, LinearLayout.LayoutParams(ask.layoutParams))
    }
    fun render(approved: Boolean, busy: Boolean, voiceEnabled: Boolean) {
        ask.visibility = View.VISIBLE
        ask.setText(if (approved) R.string.agent_ask else R.string.agent_connect)
        ask.isEnabled = if (approved) voiceEnabled else !busy
        fresh.visibility = if (approved && !busy) View.VISIBLE else View.GONE
        fresh.isEnabled = voiceEnabled
    }
}

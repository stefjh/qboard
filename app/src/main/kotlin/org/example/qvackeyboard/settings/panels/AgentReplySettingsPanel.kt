package org.example.qvackeyboard.settings.panels

import android.content.Context
import android.text.InputType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.example.qvackeyboard.R
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.settings.state.AgentPreferencesDraft
import org.example.qvackeyboard.workflows.AgentReplyPreferences

/** A projection of the retained draft. Navigation owns save/discard, as on every other editable page. */
internal class AgentReplySettingsPanel(context: Context, scope: CoroutineScope, ui: SettingsWidgets,
    draft: AgentPreferencesDraft, saved: () -> Unit) {
    val view = ui.column()
    init {
        fun label(id: Int) = context.getString(id)
        val status = ui.text("")
        view.addView(ui.text(label(R.string.agent_reply_settings), true))
        view.addView(ui.text(label(R.string.agent_chat_history_note)))
        view.addView(ui.field(label(R.string.agent_custom_instructions), draft.current.instructions,
            AgentReplyPreferences.MAX_INSTRUCTIONS * 2, multiline = true) { input ->
            draft.update { it.copy(instructions = input) }
        }.first)
        view.addView(ui.text(label(R.string.agent_custom_instructions_note)))
        val (waitField, waitInput) = ui.field(label(R.string.agent_wait_seconds), draft.current.seconds, 4) { input ->
            draft.update { it.copy(seconds = input) }
        }
        waitInput.inputType = InputType.TYPE_CLASS_NUMBER
        view.addView(waitField)
        view.addView(ui.text(label(R.string.agent_wait_note)))
        val save = ui.button(label(R.string.agent_save_reply_settings)) {
            scope.launch {
                when (val result = draft.save()) {
                    is Outcome.Success -> saved()
                    is Outcome.Failed -> status.text = label(when (result.code) {
                        FailureCode.INVALID_REQUEST -> R.string.agent_invalid_preferences
                        FailureCode.PROVIDER_CHANGED -> R.string.agent_reply_settings_changed
                        else -> R.string.agent_reply_settings_failed
                    })
                }
            }
        }
        view.addView(status); view.addView(save)
        scope.launch { draft.busy.collect { busy ->
            SettingsWidgets.enabled(view, !busy)
            save.isEnabled = !busy && !draft.uncertain
        } }
    }
}

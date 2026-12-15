package org.example.qvackeyboard.settings.panels

import android.content.Context
import org.example.qvackeyboard.R
import org.example.qvackeyboard.workflows.LeadingCommandResolver

/** Reopenable help, not a second prompt editor or input preview. All examples are public resources. */
internal class InputGuidePanel(context: Context) {
    val view = SettingsWidgets(context).run {
        column().apply {
            addView(text(context.getString(R.string.guide_title), true))
            for ((heading, body) in listOf(
                R.string.guide_action_title to R.string.guide_action_body,
                R.string.guide_input_title to R.string.guide_input_body,
                R.string.guide_command_title to R.string.guide_command_body,
                R.string.guide_language_title to R.string.guide_language_body,
                R.string.guide_polish_title to R.string.guide_polish_body,
                R.string.guide_output_title to R.string.guide_output_body,
            )) {
                addView(text(context.getString(heading), true))
                if (heading == R.string.guide_command_title) {
                    val open = LeadingCommandResolver.OPEN_MARKER
                    val close = LeadingCommandResolver.CLOSE_MARKER
                    addView(text(context.getString(body, open, close)))
                    addView(text(context.getString(R.string.guide_command_example, open, close)))
                    addView(text(context.getString(R.string.guide_command_parts)))
                } else {
                    addView(text(context.getString(body)))
                }
            }
        }
    }
}

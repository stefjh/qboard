package org.example.qvackeyboard.settings.panels

import android.content.Context
import org.example.qvackeyboard.R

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
                addView(text(context.getString(heading), true)); addView(text(context.getString(body)))
                if (heading == R.string.guide_command_title) {
                    addView(text(context.getString(R.string.guide_command_example)))
                    addView(text(context.getString(R.string.guide_command_parts)))
                }
            }
        }
    }
}

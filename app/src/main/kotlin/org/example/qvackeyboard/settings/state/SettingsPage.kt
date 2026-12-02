package org.example.qvackeyboard.settings.state

import org.example.qvackeyboard.R

internal enum class SettingsPage { HOME, PRACTICE, GUIDE, VOICE, AGENT, AGENT_PREFERENCES, ABOUT, ACTIONS, MODIFIERS, EXAMPLES, EDITOR, ADVANCED, MODELS, MODEL }

internal enum class ModelEntry(val returnLabel: Int? = null) {
    LIBRARY, KEYBOARD(R.string.model_return_to_keyboard), SETUP(R.string.setup_continue)
}

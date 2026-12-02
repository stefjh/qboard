package org.example.qvackeyboard.settings.state

/** Android observes permissions; this policy never requests one or opens another screen by itself. */
internal object MicrophonePermissionPolicy {
    enum class Action { GRANTED, REQUEST, EXPLAIN, APP_PERMISSIONS }
    fun action(granted: Boolean, rationale: Boolean, denialObserved: Boolean): Action = when {
        granted -> Action.GRANTED
        rationale -> Action.EXPLAIN
        denialObserved -> Action.APP_PERMISSIONS
        else -> Action.REQUEST
    }
}

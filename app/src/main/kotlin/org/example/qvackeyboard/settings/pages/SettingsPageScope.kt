package org.example.qvackeyboard.settings.pages

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive

/** Posted widget events and coroutine work share the lifetime of the page that created them. */
internal class SettingsPageScope(parent: CoroutineScope) : CoroutineScope {
    override val coroutineContext = parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job])

    fun dispatch(action: () -> Unit) {
        if (isActive) action()
    }
}

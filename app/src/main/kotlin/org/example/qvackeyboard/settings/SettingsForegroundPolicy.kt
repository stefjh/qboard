package org.example.qvackeyboard.settings

/** A background completion cannot recreate a foreground model panel or consume a picker result. */
internal class SettingsForegroundPolicy {
    var started = false
        private set
    private var renderPending = false

    fun renderNow(): Boolean {
        if (!started) { renderPending = true; return false }
        renderPending = false
        return true
    }
    fun start(): Boolean { started = true; return renderPending }
    fun stop() { started = false }
    fun deferRender() { renderPending = true }
    fun canConsume(preferencesLoaded: Boolean) = started && preferencesLoaded && !renderPending
}

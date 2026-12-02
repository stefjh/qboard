package org.example.qvackeyboard.settings

/** Navigation adapts existing drafts without taking over persistence or validation. */
internal class SettingsPageDraft(
    val identity: Any,
    val dirty: () -> Boolean,
    val busy: () -> Boolean,
    val discard: () -> Unit,
    val save: suspend () -> String?,
)

/** External requests and same-screen draft replacement must obey the same discard contract as Back. */
internal object SettingsNavigationPolicy {
    enum class Decision { PROCEED, CONFIRM, BUSY, FINISH_SCHEMA }
    fun decide(fromDraft: Boolean, toDraft: Boolean, replacement: Boolean, dirty: Boolean, busy: Boolean): Decision = when {
        busy -> Decision.BUSY
        fromDraft && (!toDraft || replacement) && dirty -> Decision.CONFIRM
        else -> Decision.PROCEED
    }
}

package org.example.qvackeyboard.settings.panels

internal enum class ModelFileStatus { CHECKING, MISSING, INTEGRITY_MISMATCH, INCOMPATIBLE, VERIFIED, UNAVAILABLE }

internal data class ModelSetupActions(
    val acquire: Boolean = false,
    val select: Boolean = false,
    val returnToKeyboard: Boolean = false,
    val retryCheck: Boolean = false,
)

/** File presence alone cannot make a model usable for the current language. */
internal object ModelSetupPresentation {
    fun actions(status: ModelFileStatus, busy: Boolean, selectable: Boolean,
        compatible: Boolean, current: Boolean): ModelSetupActions {
        if (busy) return ModelSetupActions()
        return ModelSetupActions(
            acquire = status == ModelFileStatus.MISSING || status == ModelFileStatus.INTEGRITY_MISMATCH,
            select = status == ModelFileStatus.VERIFIED && selectable && compatible,
            returnToKeyboard = status == ModelFileStatus.VERIFIED && compatible && current,
            retryCheck = status == ModelFileStatus.UNAVAILABLE,
        )
    }
}

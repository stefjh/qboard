package org.example.qvackeyboard.platform

import android.text.InputType

enum class EditorBlock { PASSWORD, UNSUPPORTED_INPUT, NO_CONNECTION }

/** No-learning forbids personalization/history, not transient local input. All
 * fields already have no history, training or retained request content here. */
object EditorPolicy {
    /** Separate editor absence from sensitivity so a disconnected IME is not
     * presented as a password restriction. Inputs contain no field content. */
    fun blockReason(inputType: Int?, connected: Boolean): EditorBlock? {
        if (!connected || inputType == null) return EditorBlock.NO_CONNECTION
        if (inputType == InputType.TYPE_NULL) return EditorBlock.UNSUPPORTED_INPUT
        val kind = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (kind == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        ) || kind == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return EditorBlock.PASSWORD
        return null
    }
}

package org.example.qvackeyboard.platform

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

class AndroidEditorOutput(private val review: OutboundTextAuthorizer) {
    private val binding = EditorBinding<InputConnection>()
    val bindingBlock: EditorBlock? get() = binding.block
    val rebuildingViews: Boolean get() = binding.rebuilding

    /** New epochs only; a view callback must not implicitly replace an existing target. */
    fun bind(info: EditorInfo?, connection: InputConnection?): EditorTarget? = binding.bind(descriptor(info), connection)
    fun matches(info: EditorInfo?, connection: InputConnection?): Boolean = binding.matches(descriptor(info), connection)
    fun retainsRestart(restarting: Boolean, info: EditorInfo?, connection: InputConnection?): Boolean =
        binding.retainsRestart(restarting, descriptor(info), connection)
    fun retainsAfterRebuild(visible: Boolean, info: EditorInfo?, connection: InputConnection?): Boolean =
        binding.retainsAfterRebuild(visible, descriptor(info), connection)
    fun <T> rebuildViews(block: () -> T): T = binding.rebuildViews(block)
    private fun descriptor(info: EditorInfo?) = info?.let {
        EditorDescriptor(it.packageName, it.fieldId, it.inputType, it.imeOptions, it.initialSelStart, it.initialSelEnd)
    }

    fun invalidate() = binding.invalidate()
    /** Called on Android main after the IME has revoked any pending voice operation. */
    fun pressKey(target: EditorTarget, key: EditorKey): CommitOutcome =
        binding.pressKey(target, key, insert = { connection, text -> connection.commitText(text, 1) }, backspace = { connection ->
            // Let the host handle selected text and graphemes. Always release the key;
            // an uncertain DOWN acknowledgment is not permission to repeat deletion.
            val down = connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            val up = connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
            down && up
        })

    /** Explicit Selection action only. Never fetch surrounding text or clipboard contents. */
    fun selectedText(target: EditorTarget, maxCodePoints: Int): Outcome<PrivateText> {
        var selected: String? = null
        val result = binding.read(target) { selected = it.getSelectedText(0)?.toString() }
        if (!result) return Outcome.Failed(FailureCode.RESTRICTED_EDITOR)
        val value = selected ?: return Outcome.Failed(FailureCode.INVALID_REQUEST)
        if (value.isBlank()) return Outcome.Failed(FailureCode.INVALID_REQUEST)
        if (value.codePointCount(0, value.length) > maxCodePoints) return Outcome.Failed(FailureCode.INPUT_TOO_LARGE)
        return Outcome.Success(PrivateText(value))
    }

    val output: EditorOutput = object : EditorOutput, EditorWriter by Writes(TextOrigin.USER_ACTION) {
        override val externalReplies: EditorWriter = Writes(TextOrigin.EXTERNAL_REPLY)
        override fun revoke(operation: OperationId) = binding.revoke(operation)
    }

    private inner class Writes(private val origin: TextOrigin) : EditorWriter {
        private suspend fun reviewed(target: EditorTarget, text: PrivateText, write: () -> CommitOutcome) =
            withContext(Dispatchers.Main.immediate) {
                val host = binding.packageFor(target)?.takeIf(String::isNotBlank)
                    ?: return@withContext CommitOutcome.TARGET_INVALID
                val preview = OutboundText(TextDestination.Editor(host), text, origin)
                if (review.authorize(preview)) write() else CommitOutcome.REJECTED
            }

        override suspend fun commit(operation: OperationId, target: EditorTarget, text: PrivateText) =
            reviewed(target, text) { binding.commit(operation, target) { it.commitText(text.value, 1) } }

        override suspend fun replaceSelection(operation: OperationId, target: EditorTarget, expected: PrivateText,
            replacement: PrivateText) = reviewed(target, replacement) {
                binding.replaceSelection(operation, target, expected, replacement,
                    selected = { it.getSelectedText(0)?.toString() }, write = { connection, value -> connection.commitText(value, 1) })
            }
    }
}

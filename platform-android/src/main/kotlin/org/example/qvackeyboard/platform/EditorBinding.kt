package org.example.qvackeyboard.platform

import org.example.qvackeyboard.core.*
import java.util.UUID

/** Metadata is a consistency check, never authority to move a result to another connection. */
data class EditorDescriptor(val packageName: String?, val fieldId: Int, val inputType: Int?, val imeOptions: Int,
    val initialSelectionStart: Int = -1, val initialSelectionEnd: Int = -1)

/**
 * Main-thread editor ownership, independent of Android view instances. A configuration
 * restart may retain an epoch only with the identical live connection and descriptor.
 * A package/field match alone must never authorize a replacement editor.
 */
class EditorBinding<C : Any> {
    private class Bound<C>(val descriptor: EditorDescriptor, val connection: C, val target: EditorTarget)
    private val lease = EditorLease()
    private var bound: Bound<C>? = null
    private var configurationDepth = 0
    val rebuilding: Boolean get() = configurationDepth > 0
    fun packageFor(target: EditorTarget): String? = bound?.takeIf { it.target == target }?.descriptor?.packageName
    var block: EditorBlock? = EditorBlock.NO_CONNECTION
        private set

    fun bind(descriptor: EditorDescriptor?, connection: C?): EditorTarget? {
        invalidate()
        block = EditorPolicy.blockReason(descriptor?.inputType, connection != null)
        if (block != null || descriptor == null || connection == null) return null
        val target = EditorTarget(UUID.randomUUID().toString())
        bound = Bound(descriptor, connection, target)
        lease.bind(target)
        return target
    }

    fun matches(descriptor: EditorDescriptor?, connection: C?): Boolean =
        bound?.let { it.connection === connection && it.descriptor == descriptor } == true

    fun retainsRestart(restarting: Boolean, descriptor: EditorDescriptor?, connection: C?): Boolean =
        rebuilding && restarting && matches(descriptor, connection)

    /** Framework recreation is synchronous. Never leave a time window that trusts later callbacks. */
    fun <T> rebuildViews(block: () -> T): T {
        configurationDepth++
        return try { block() } finally { configurationDepth-- }
    }

    /** A hidden or replaced editor cannot keep a ticket after the framework returns. */
    fun retainsAfterRebuild(visible: Boolean, descriptor: EditorDescriptor?, connection: C?): Boolean =
        visible && matches(descriptor, connection)

    fun invalidate() { lease.bind(null); bound = null; block = EditorBlock.NO_CONNECTION }
    fun revoke(operation: OperationId) = lease.revoke(operation)

    fun commit(operation: OperationId, target: EditorTarget, write: (C) -> Boolean): CommitOutcome =
        lease.commit(operation, target) { bound?.let { write(it.connection) } ?: false }

    fun replaceSelection(operation: OperationId, target: EditorTarget, expected: PrivateText, replacement: PrivateText,
        selected: (C) -> String?, write: (C, String) -> Boolean): CommitOutcome = lease.commitChecked(operation, target) {
        val host = bound?.connection ?: return@commitChecked CommitOutcome.TARGET_INVALID
        if (replacement.value.isEmpty() || selected(host) != expected.value) return@commitChecked CommitOutcome.REJECTED
        if (write(host, replacement.value)) CommitOutcome.INSERTED else CommitOutcome.UNKNOWN
    }

    fun pressKey(target: EditorTarget, key: EditorKey, insert: (C, String) -> Boolean, backspace: (C) -> Boolean): CommitOutcome =
        lease.pressKey(target, key, insert = { text -> bound?.let { insert(it.connection, text) } ?: false },
            backspace = { bound?.let { backspace(it.connection) } ?: false })

    fun read(target: EditorTarget, read: (C) -> Unit): Boolean =
        lease.read(target) { read(checkNotNull(bound).connection) }
}

package org.example.qvackeyboard.platform

import org.example.qvackeyboard.core.*

/** Binding is owned by Android main; revocation can race from a workflow thread. */
class EditorLease {
    private var target: EditorTarget? = null

    @Synchronized fun bind(target: EditorTarget?) { this.target = target }
    fun revoke(operation: OperationId) { operation.revokeInsertion() }

    /** The eligibility check is the write linearization point. Revocation never waits
     * for a host call already in progress; that write may already have happened. */
    fun commit(operation: OperationId, target: EditorTarget, write: () -> Boolean): CommitOutcome =
        commitChecked(operation, target) { writeOnce(write) }

    /** A precondition can reject without writing, unlike a negative host acknowledgment. */
    @Synchronized internal fun commitChecked(operation: OperationId, target: EditorTarget,
        write: () -> CommitOutcome): CommitOutcome {
        if (this.target != target || !operation.tryConsumeInsertion()) return CommitOutcome.TARGET_INVALID
        return try { write() } catch (_: Exception) { CommitOutcome.UNKNOWN }
    }

    /** Direct user actions have no async result ticket to retain. Avoid a growing
     * operation-ID set for every space/backspace while keeping the same epoch gate. */
    @Synchronized fun edit(target: EditorTarget, write: () -> Boolean): CommitOutcome {
        if (this.target != target) return CommitOutcome.TARGET_INVALID
        return writeOnce(write)
    }

    /** Reading is synchronous on main and limited to the exact current editor epoch. */
    @Synchronized fun read(target: EditorTarget, read: () -> Unit): Boolean {
        if (this.target != target) return false
        return try { read(); true } catch (_: Exception) { false }
    }

    private fun writeOnce(write: () -> Boolean): CommitOutcome = try {
        if (write()) CommitOutcome.INSERTED else CommitOutcome.UNKNOWN
    } catch (_: Exception) { CommitOutcome.UNKNOWN }
}

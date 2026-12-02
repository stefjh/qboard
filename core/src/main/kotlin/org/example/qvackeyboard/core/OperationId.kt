package org.example.qvackeyboard.core

import java.util.concurrent.atomic.AtomicInteger

/** Identity-only reference for adapters. It cannot admit, revoke or authorize editor writes. */
class OperationReference internal constructor() {
    override fun toString(): String = "OperationReference([opaque])"
}

/**
 * One local operation capability, not a value reconstructed from a transport label.
 * Keep the same instance across requests, callbacks, retry and cancellation. value is
 * correlation data only; another instance with that label has no authority over this one.
 * Replay protection travels with the capability, so no owner retains a history of old IDs.
 */
class OperationId(val value: String) {
    val reference = OperationReference()
    private val state = AtomicInteger(FRESH)

    val isFresh: Boolean get() = state.get() == FRESH

    /** Claim once, even if two sessions race to admit the same request. */
    fun tryAdmit(): Boolean = state.compareAndSet(FRESH, ADMITTED)

    /** Consume before the host write: an unknown acknowledgment must never be replayed. */
    fun tryConsumeInsertion(): Boolean = state.compareAndSet(ADMITTED, CLOSED)

    /** Nonblocking and permanent, including revocation before admission. */
    fun revokeInsertion() { state.set(CLOSED) }

    override fun toString(): String = "OperationId([opaque])"

    private companion object {
        const val FRESH = 0
        const val ADMITTED = 1
        const val CLOSED = 2
    }
}

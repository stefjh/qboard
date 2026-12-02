package org.example.qvackeyboard.core

/** Session content must not leak through generated request/state diagnostics. Not secure erasure. */
class PrivateText(val value: String) {
    override fun toString(): String = "PrivateText([redacted])"
}

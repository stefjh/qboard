package org.example.qvackeyboard.core

/** Whole text request allowance. Seconds enter configuration; adapters consume milliseconds. */
@JvmInline value class RequestTimeoutSeconds(val seconds: Int) {
    init { require(seconds in MIN_SECONDS..MAX_SECONDS) }
    val millis get() = seconds.toLong() * 1000L
    companion object {
        const val MIN_SECONDS = 1
        const val MAX_SECONDS = 7200
        val DEFAULT = RequestTimeoutSeconds(600)
        fun parse(value: String): RequestTimeoutSeconds = RequestTimeoutSeconds(
            requireNotNull(value.trim().toIntOrNull()) { "Enter whole seconds" })
    }
}

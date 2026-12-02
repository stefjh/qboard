package org.example.qvackeyboard.workspaceqr

/** Coarse camera filter selected by the caller. The provider still validates
 * the complete code before admitting it or opening a connection. */
class QrScanFormat(val prefix: String, val maxLength: Int) {
    init {
        require(prefix.length in 1..80 && prefix.all { it.isAsciiAlphaNumeric() || it in ":/+._-" })
        require(maxLength in (prefix.length + 1)..16_384)
    }

    internal fun accepts(value: String): Boolean =
        value.length in (prefix.length + 1)..maxLength &&
            value.startsWith(prefix, ignoreCase = true) &&
            (0 until prefix.length).all { value[it].code < 128 } &&
            (prefix.length until value.length).all { value[it].isAsciiAlphaNumeric() }

    private fun Char.isAsciiAlphaNumeric() = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9'
}

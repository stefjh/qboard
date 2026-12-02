package org.example.qvackeyboard.settings.state

import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.PresetDraftSession
import org.example.qvackeyboard.workflows.PresetDraftIdentity

/** Raw schema edits survive view recreation only in memory, and cannot act on a replacement draft. */
internal class ParameterSchemaEditor(private val session: PresetDraftSession) {
    companion object {
        // Eight parameters with 32 choices, 48-character values and 64-character
        // labels fit even when every label character expands to six JSON characters.
        // Leave room for parameter metadata and the export's indentation as well.
        const val MAX_CHARACTERS = 160_000
    }
    internal class Draft(val owner: PresetDraftIdentity, private val original: String) {
        val modified get() = text != original
        var text: String = original
            internal set
    }
    private var current: Draft? = null

    val hasUnappliedChanges get() = pending()?.modified == true

    fun pending(): Draft? {
        if (current?.owner !== session.draftIdentity) current = null
        return current
    }
    fun open(initial: () -> String): Draft? {
        if (session.busy) return null
        pending()?.let { return it }
        val owner = session.draftIdentity ?: return null
        val text = initial()
        require(text.length <= MAX_CHARACTERS)
        return Draft(owner, text).also { current = it }
    }
    private fun owns(expected: Draft) = pending() === expected && expected.owner === session.draftIdentity
    fun update(expected: Draft, text: String): Boolean {
        if (!owns(expected) || text.length > MAX_CHARACTERS) return false
        expected.text = text
        return true
    }
    fun cancel(expected: Draft): Boolean {
        if (!owns(expected)) return false
        current = null
        return true
    }

    /** Bound nesting before invoking the platform JSON parser, including malformed pasted input. */
    fun importText(expected: Draft): String {
        require(owns(expected))
        var depth = 0
        var quoted = false
        var escaped = false
        for (character in expected.text) {
            if (quoted) {
                when {
                    escaped -> escaped = false
                    character == '\\' -> escaped = true
                    character == '"' -> quoted = false
                }
            } else when (character) {
                '"' -> quoted = true
                '[', '{' -> { depth++; require(depth <= 4) }
                ']', '}' -> { depth--; require(depth >= 0) }
            }
        }
        require(!quoted && depth == 0)
        return expected.text
    }
    fun apply(expected: Draft, parameters: List<PresetParameter>): Boolean {
        if (!owns(expected) || session.busy) return false
        val preset = session.draft ?: return false
        PresetParameters.validate(preset.copy(parameters = parameters))
        if (!session.update { it.copy(parameters = parameters) }) return false
        current = null
        return true
    }
}

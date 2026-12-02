package org.example.qvackeyboard.platform

import org.example.qvackeyboard.core.*

/** Explicit user keys only. Enter is literal text, never an IME action such as Send. */
enum class EditorKey { BACKSPACE, ENTER, SPACE }

/** Direct user action behind the editor epoch gate; failed acknowledgments never cause a retry. */
fun EditorLease.pressKey(
    target: EditorTarget,
    key: EditorKey,
    insert: (String) -> Boolean,
    backspace: () -> Boolean,
): CommitOutcome = edit(target) {
    when (key) {
        EditorKey.BACKSPACE -> backspace()
        EditorKey.ENTER -> insert("\n")
        EditorKey.SPACE -> insert(" ")
    }
}

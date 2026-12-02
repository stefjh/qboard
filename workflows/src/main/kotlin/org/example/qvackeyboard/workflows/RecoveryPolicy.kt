package org.example.qvackeyboard.workflows

internal fun FailedStage.recoveryActions(): Set<RecoveryAction> = when (this) {
    FailedStage.INSTRUCTION -> setOf(RecoveryAction.CANCEL)
    FailedStage.TRANSCRIPTION -> setOf(RecoveryAction.RETRY, RecoveryAction.CANCEL)
    FailedStage.GENERATION -> setOf(RecoveryAction.RETRY, RecoveryAction.INSERT_ORIGINAL, RecoveryAction.CANCEL)
    FailedStage.CAPTURE, FailedStage.COMMIT -> emptySet()
}

/** Only the session cancels an active job or commits output. This decision
 * describes where a permitted recovery resumes under the existing lock. */
internal fun SessionState.RecoveryRequired.resumeStage(action: RecoveryAction): SessionStage? {
    if (action !in actions) return null
    return when (action) {
        RecoveryAction.CANCEL -> null
        RecoveryAction.INSERT_ORIGINAL -> SessionStage.COMMITTING
        RecoveryAction.RETRY -> if (stage == FailedStage.TRANSCRIPTION) SessionStage.TRANSCRIBING else SessionStage.PROCESSING
    }
}

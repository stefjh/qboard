package org.example.qvackeyboard.settings.state

import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

/** Retain configuration in memory across rotation; never persist drafts or guess a cancelled write's result. */
internal class VoiceSettingsDraft(initial: VoiceConfiguration, repair: Boolean = false) {
    private val draft = ConfigurationDraft(initial, repair) {
        if (it.language == null) FailureCode.LANGUAGE_UNSUPPORTED else null
    }
    val busy get() = draft.busy
    val uncertain get() = draft.uncertain
    val current get() = draft.current
    val dirty get() = draft.dirty
    fun update(change: (VoiceConfiguration) -> VoiceConfiguration) = draft.update(change)
    suspend fun save(write: suspend (VoiceConfiguration) -> Unit) = draft.save(write)
}

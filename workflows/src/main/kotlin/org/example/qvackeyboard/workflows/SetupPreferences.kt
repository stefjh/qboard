package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.Capability

enum class SetupFeature(val capability: Capability) {
    TRANSLATION(Capability.TRANSLATION), WRITING(Capability.TEXT_GENERATION)
}

/** Answers track the guide only. Model availability is always verified by the model store. */
data class SetupProgress(val languageChosen: Boolean, val translationAnswered: Boolean, val writingAnswered: Boolean)

interface SetupPreferences {
    fun setupProgress(): SetupProgress
    suspend fun finishOffer(feature: SetupFeature)
}

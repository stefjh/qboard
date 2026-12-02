package org.example.qvackeyboard.settings

import org.example.qvackeyboard.workflows.SessionStage
import org.example.qvackeyboard.core.*

enum class StatusKind { LISTENING, LOADING, TRANSCRIBING, GENERATING, TRANSLATING, INSERTING, CLEANING, PROCESSING }

/** Session owns eligibility; actual adapter metadata refines progress, never implies a retained model. */
internal object InferenceStatus {
    fun resolve(stage: SessionStage, runtime: LocalRuntimeState?, activity: InferenceActivity?): StatusKind = when {
        stage == SessionStage.RECORDING -> StatusKind.LISTENING
        stage == SessionStage.CANCELLING || runtime == LocalRuntimeState.UNLOADING -> StatusKind.CLEANING
        stage == SessionStage.COMMITTING -> StatusKind.INSERTING
        runtime == LocalRuntimeState.LOADING || runtime == LocalRuntimeState.PROCESSING -> when {
            activity == null -> StatusKind.PROCESSING
            activity.phase == InferencePhase.LOADING -> StatusKind.LOADING
            activity.capability == Capability.TRANSCRIPTION -> StatusKind.TRANSCRIBING
            activity.capability == Capability.TRANSLATION -> StatusKind.TRANSLATING
            else -> StatusKind.GENERATING
        }
        stage == SessionStage.TRANSCRIBING -> StatusKind.TRANSCRIBING
        else -> StatusKind.PROCESSING
    }
}

package org.example.qvackeyboard.settings

import org.example.qvackeyboard.R
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

data class ExposureStyle(val background: Int, val accent: Int, val onAccent: Int, val badge: Int, val detail: Int)

/** Projection only. Names, model IDs, SDK brands and UI toggles never grant an approved assessment. */
object ExposurePresentation {
    fun style(assessment: InferenceExposure): ExposureStyle {
        val colors = when (assessment.band) {
            ExposureBand.APPROVED -> Triple(R.color.keyboard_background, R.color.keyboard_accent, R.color.keyboard_on_accent)
            ExposureBand.EXTERNAL -> Triple(R.color.exposure_external_background, R.color.exposure_external_accent, R.color.exposure_external_on_accent)
        }
        val messages = when (assessment) {
            InferenceExposure.APPROVED_DELEGATE -> R.string.exposure_delegate to R.string.exposure_delegate_detail
            InferenceExposure.ON_DEVICE -> R.string.exposure_device to R.string.exposure_device_detail
            InferenceExposure.UNAPPROVED_REMOTE -> R.string.exposure_unapproved to R.string.exposure_unapproved_detail
            InferenceExposure.OTHER_REMOTE -> R.string.exposure_external to R.string.exposure_external_detail
            InferenceExposure.UNKNOWN_REMOTE -> R.string.exposure_unknown to R.string.exposure_unknown_detail
            InferenceExposure.UNAVAILABLE -> R.string.exposure_unavailable to R.string.exposure_unavailable_detail
        }
        return ExposureStyle(colors.first, colors.second, colors.third, messages.first, messages.second)
    }

    /** Pending work follows its captured binding; a stale/missing observation cannot borrow the new setting's green. */
    fun choose(state: SessionState, observation: OperationExposure?, configured: RouteExposure): RouteExposure {
        val operation = state.pendingOperation() ?: return configured
        return if (observation?.operation === operation) observation.route else RouteExposure(InferenceExposure.UNAVAILABLE)
    }
}

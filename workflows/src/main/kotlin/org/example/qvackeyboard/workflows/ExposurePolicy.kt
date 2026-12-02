package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*

/** Configuration labels may be private. Keep diagnostics to semantic codes only. */
data class RouteExposure(val assessment: InferenceExposure, val label: String? = null) {
    init {
        require(label == null || label.isNotBlank() && label.length <= 64 && label.none(Char::isISOControl))
    }
    override fun toString() = "RouteExposure(assessment=$assessment)"
}
data class OperationExposure(val operation: OperationId, val route: RouteExposure)

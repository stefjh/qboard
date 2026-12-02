package org.example.qvackeyboard.core

/** Semantic bands; Android colors belong to presentation, never to an inference adapter. */
enum class ExposureBand { APPROVED, EXTERNAL }

enum class InferenceExposure(val band: ExposureBand) {
    ON_DEVICE(ExposureBand.APPROVED),
    APPROVED_DELEGATE(ExposureBand.APPROVED),
    UNAPPROVED_REMOTE(ExposureBand.EXTERNAL),
    OTHER_REMOTE(ExposureBand.EXTERNAL),
    UNKNOWN_REMOTE(ExposureBand.EXTERNAL),
    UNAVAILABLE(ExposureBand.EXTERNAL),
}

data class ApprovalName(val value: String) {
    init { require(value.isNotBlank() && value == value.trim() && value.length <= 64 && value.none(Char::isISOControl)) }
    override fun toString() = "ApprovalName([redacted])"
}

/** Exact identity from an authenticated workspace session; a display name is never a pin. */
data class DelegateIdentity(val workspace: WorkspaceId, val agent: AgentId, val provider: ProviderIdentity) {
    override fun toString() = "DelegateIdentity([redacted])"
}

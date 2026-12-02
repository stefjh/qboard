package org.example.qvackeyboard.core

fun Char.isBidiControl(): Boolean = this == '\u061c' || this in '\u200e'..'\u200f' ||
    this in '\u202a'..'\u202e' || this in '\u2066'..'\u2069'

private fun requireOpaqueAgentIdentity(value: String) {
    require(value.isNotBlank() && value.length <= 512 && value.none { it.isISOControl() || it.isBidiControl() })
}

/** Adapter-owned lookup token, never a network address or display-name authority. */
@JvmInline value class EndpointId(val value: String) {
    init { requireOpaqueAgentIdentity(value) }
    override fun toString() = "EndpointId([redacted])"
}

/** An authenticated workspace reference; transport-specific key shapes belong to its adapter. */
@JvmInline value class WorkspaceId(val value: String) {
    init { requireOpaqueAgentIdentity(value) }
    override fun toString() = "WorkspaceId([redacted])"
}

@JvmInline value class AgentId(val value: String) {
    init { requireOpaqueAgentIdentity(value) }
    override fun toString() = "AgentId([redacted])"
}

/** Exact executing provider identity, distinct from a selectable inference-provider configuration key. */
@JvmInline value class ProviderIdentity(val value: String) {
    init { requireOpaqueAgentIdentity(value) }
    override fun toString() = "ProviderIdentity([redacted])"
}

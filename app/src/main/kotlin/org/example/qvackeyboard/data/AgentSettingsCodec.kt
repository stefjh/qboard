package org.example.qvackeyboard.data

import kotlinx.serialization.json.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

/** The consent marker never inherits a companion or text approval for a native workspace. */
internal object AgentSettingsCodec {
    private const val scope = "ask-desktop-workspace-history-and-tools-may-finish-late-v1"
    private const val previousScope = "recipient-draft-workspace-history-and-tools-may-finish-late-v1"
    private val voiceInput = "local-voice-transcript-v1"
    private val legacyFields = setOf("peer", "mesh", "agent", "provider", "model", "policy", "name", "timeout")
    private val voiceFields = legacyFields + "input"
    sealed interface Record {
        data class Approved(val grant: ApprovedAgent?) : Record
        data class AwaitingReview(val previous: ApprovedAgent?, val linkingDevice: Boolean = false) : Record
        data object Disconnecting : Record
    }

    const val disconnecting = """{"disconnectPending":true}"""

    fun awaitingReview(previous: ApprovedAgent?, linkingDevice: Boolean = false): String = buildJsonObject {
        put(if (linkingDevice) "pendingDeviceLink" else "pendingWorkspaceReview", approvalJson(previous))
    }.toString()

    fun decodeRecord(raw: String?): Record {
        if (raw == null) return Record.Approved(null)
        if (raw == disconnecting) return Record.Disconnecting
        val root = Json.parseToJsonElement(raw).jsonObject
        return when (val marker = root.keys.singleOrNull()) {
            "pendingDeviceLink", "pendingWorkspaceReview", "awaitingReview" -> {
                // Older builds stored both intents as awaitingReview. A retry may only reuse the saved target.
                val previous = decode(root.getValue(marker).jsonObject)
                Record.AwaitingReview(previous, linkingDevice = marker != "pendingWorkspaceReview")
            }
            else -> Record.Approved(decode(root))
        }
    }

    fun encode(value: ApprovedAgent?): String = approvalJson(value).toString()

    private fun approvalJson(value: ApprovedAgent?): JsonObject {
        // This file is the existing QV.AC approval schema. Generic domain IDs
        // do not qualify a different adapter or widen an old saved grant.
        value?.candidate?.let { route ->
            requireKey(route.endpoint.value)
            requireKey(route.identity.workspace.value)
            requireKey(route.identity.provider.value)
        }
        return buildJsonObject {
            put("scope", scope)
            put("grant", if (value == null) JsonNull else buildJsonObject {
                val route = value.candidate
                put("peer", route.endpoint.value); put("mesh", route.identity.workspace.value); put("agent", route.identity.agent.value)
                put("provider", route.identity.provider.value); put("model", route.model.value); put("policy", route.policy)
                put("name", value.name.value); put("timeout", value.timeout.seconds)
                put("input", voiceInput)
                if (value.replies != AgentReplyPreferences.DEFAULT) {
                    putJsonObject("replies") {
                        put("style", value.replies.style.wire)
                        // Keep the existing record readable by the previous app.
                        put("chat", AgentConversationMode.CONTINUE.wire)
                        put("instructions", value.replies.instructions)
                    }
                }
            })
        }
    }

    private fun decode(root: JsonObject): ApprovedAgent? {
        require(root.keys == setOf("scope", "grant"))
        // A writing-only grant can be renewed against the already paired workspace.
        if (root.text("scope") == previousScope) return null
        require(root.text("scope") == scope)
        val grant = root.getValue("grant").takeUnless { it == JsonNull }?.jsonObject ?: return null
        require(grant.keys == legacyFields || grant.keys == voiceFields || grant.keys == voiceFields + "replies")
        val replies = grant["replies"]?.jsonObject?.let { saved ->
            require(saved.keys == setOf("style", "chat", "instructions"))
            // Earlier builds wrote "fresh" for every custom style. New chat is a gesture for one turn.
            require(AgentConversationMode.entries.any { it.wire == saved.text("chat") })
            AgentReplyPreferences(AgentAnswerStyle.entries.single { it.wire == saved.text("style") },
                instructions = saved.text("instructions"))
        } ?: AgentReplyPreferences.DEFAULT
        val approval = ApprovedAgent(AgentCandidate(EndpointId(grant.key("peer")),
            DelegateIdentity(WorkspaceId(grant.key("mesh")), AgentId(grant.text("agent")), ProviderIdentity(grant.key("provider"))),
            ModelId(grant.text("model")), grant.text("policy")), ApprovalName(grant.text("name")),
            RequestTimeoutSeconds(grant.getValue("timeout").jsonPrimitive.also { require(!it.isString) }.int), replies)
        // An old valid selection grant needs fresh consent, not storage repair
        // or a fresh workspace invitation. An unknown scope is still refused.
        if ("input" !in grant) return null
        require(grant.text("input") == voiceInput)
        return approval
    }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.also { require(it.isString) }.content
    private fun JsonObject.key(name: String) = text(name).also(::requireKey)
    private fun requireKey(value: String) { require(value.matches(Regex("[a-f0-9]{64}"))) }
}

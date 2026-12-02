package org.example.qvackeyboard.peer

import kotlinx.serialization.json.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

internal class PeerWireFailure(val code: FailureCode) : Exception(code.name)
internal enum class PeerPurpose(val wire: String, val guestMode: String) {
    NATIVE_AGENT("native-agent-v1", "ask"), NATIVE_FRESH("native-fresh-v1", "ask-fresh"),
    NATIVE_JOIN("native-join-v1", "join"), NATIVE_DEVICE("native-device-v1", "join-device"), NATIVE_CHECK("native-check-v1", "check"), NATIVE_LEAVE("native-leave-v1", "leave");

    val isAgentTurn get() = this == NATIVE_AGENT || this == NATIVE_FRESH
}

/** Pure bounded codec. Native exceptions and model-generated metadata are never identity evidence. */
internal object PeerProtocol {
    const val VERSION = 1
    const val MAX_FRAME = 327680
    const val MAX_BUDGET_MILLIS = 7_200_000L
    const val START = 1; const val EXECUTE = 2; const val CANCEL = 3; const val REPLY = 4; const val PROGRESS = 5
    const val BODY = "body"; const val BUDGET = "budget"; const val PURPOSE = "purpose"
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.also { require(it.isString) }.content
    private fun JsonObject.key(name: String) = text(name).also { require(it.matches(Regex("[a-f0-9]{64}"))) }
    private fun objectOf(raw: String): JsonObject {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_FRAME)
        val value = Json.parseToJsonElement(raw).jsonObject
        require(value.getValue("v").jsonPrimitive.also { require(!it.isString) }.int == VERSION)
        return value
    }
    data class AgentGreeting(val candidate: AgentCandidate, val savedChat: AgentConversationRef?)

    fun agentGreeting(raw: String): AgentGreeting {
        val packet = objectOf(raw)
        val candidate = advertisement(packet)
        val chat = packet["savedChat"] ?: throw IllegalArgumentException("Missing savedChat")
        val saved = if (chat == JsonNull) null else AgentConversationRef(packet.text("savedChat"))
        return AgentGreeting(candidate, saved)
    }

    fun workspaceInspection(raw: String): WorkspaceInspection {
        val packet = objectOf(raw)
        val candidate = advertisement(packet)
        val count = packet["otherMembers"]?.jsonPrimitive?.also { require(!it.isString) }?.int
        return WorkspaceInspection(candidate, count)
    }
    private fun advertisement(packet: JsonObject): AgentCandidate {
        failure(packet)?.let { throw PeerWireFailure(it) }
        require(packet.text("type") == "hello" && packet.text("scope") == PeerPurpose.NATIVE_AGENT.wire)
        val d = packet.getValue("description").jsonObject
        require(d.keys == setOf("mesh", "agent", "providerKey", "model", "policy"))
        val peer = packet.key("peer")
        require(peer == d.key("providerKey"))
        return AgentCandidate(EndpointId(peer),
            DelegateIdentity(WorkspaceId(d.key("mesh")), AgentId(d.text("agent")), ProviderIdentity(d.key("providerKey"))),
            ModelId(d.text("model")), d.text("policy"))
    }
    fun nativeStatus(raw: String, type: String) {
        val packet = objectOf(raw)
        failure(packet)?.let { throw PeerWireFailure(it) }
        require(packet.text("type") == type && packet.text("scope") == PeerPurpose.NATIVE_AGENT.wire)
    }
    fun localLeaveFrame(type: String, memberAcknowledged: Boolean? = null): String = buildJsonObject {
        put("v", VERSION); put("type", type); put("scope", PeerPurpose.NATIVE_AGENT.wire)
        memberAcknowledged?.let { put("memberLeaveAcknowledged", it) }
    }.toString()

    fun removal(raw: String): WorkspaceRemoval {
        nativeStatus(raw, "left")
        val evidence = objectOf(raw)["memberLeaveAcknowledged"]?.jsonPrimitive
        return if (evidence != null && !evidence.isString && evidence.booleanOrNull == true)
            WorkspaceRemoval.MEMBER_LEAVE_ACKNOWLEDGED else WorkspaceRemoval.LOCAL_ONLY
    }

    fun nativeRequest(purpose: PeerPurpose, invitation: String? = null, target: AgentCandidate? = null): String = buildJsonObject {
        require(purpose in setOf(PeerPurpose.NATIVE_DEVICE, PeerPurpose.NATIVE_JOIN, PeerPurpose.NATIVE_CHECK, PeerPurpose.NATIVE_LEAVE))
        require((purpose in setOf(PeerPurpose.NATIVE_DEVICE, PeerPurpose.NATIVE_JOIN)) == (invitation != null) && (invitation?.length ?: 0) <= 16_384)
        put("v", VERSION); put("type", purpose.guestMode)
        require((purpose == PeerPurpose.NATIVE_DEVICE) == (target != null))
        target?.let { putJsonObject("target") {
            put("project", it.identity.workspace.value)
            put("agent", it.identity.agent.value)
            put("provider", it.identity.provider.value)
        } }
        invitation?.let { put("invite", it) }
    }.toString()
    fun cancelFrame(): String = buildJsonObject {
        put("v", VERSION); put("type", "cancel")
    }.toString()
    fun agentInput(turn: AgentTurn, remaining: Long): JsonObject = buildJsonObject {
        put("v", VERSION); put("type", "execute"); put("remaining", remaining); put("progress", true)
        putJsonObject("input") {
            put("question", turn.text.value)
            put("context", turn.context.wireTime())
            when (turn) {
                is AgentTurn.FollowUp -> put("conversation", turn.conversation.value)
                is AgentTurn.Question -> if (turn.mode != AgentConversationMode.CONTINUE || turn.preferences != AgentReplyPreferences.DEFAULT) {
                    putJsonObject("preferences") {
                        put("style", turn.preferences.style.wire)
                        put("chat", turn.mode.wire)
                        put("instructions", turn.preferences.instructions)
                    }
                }
            }
        }
    }

    fun reviewedInput(prepared: PreparedDesktopTurn, remaining: Long): String {
        val reviewed = buildJsonObject {
            put("text", prepared.preview.text.value)
            put("chat", prepared.destination.chat?.value)
        }
        val fields = agentInput(prepared.turn, remaining) + ("reviewed" to reviewed)
        return JsonObject(fields).toString().also { require(it.toByteArray(Charsets.UTF_8).size <= MAX_FRAME) }
    }

    fun agentProgress(raw: String): AgentDelivery? {
        val frame = objectOf(raw)
        if (frame.text("type") != "progress") return null
        require(frame.keys == setOf("v", "type", "stage"))
        return AgentDelivery.valueOf(frame.text("stage"))
    }
    fun agentAnswer(raw: String, onFailure: (FailureCode, Int?) -> Unit): AgentTurnResult {
        val packet = objectOf(raw)
        failure(packet)?.let { code ->
            // Earlier workers and service-generated failures carry no proof.
            val disposition = packet["disposition"]?.let { RunDisposition.valueOf(packet.text("disposition")) }
                ?: RunDisposition.UNCONFIRMED
            val sdkCode = (packet["coreCode"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 100000..199999 }
            onFailure(code, sdkCode)
            return AgentTurnResult.Failed(code, disposition)
        }
        require(packet.text("type") == "result")
        val completion = packet.getValue("completion").jsonObject
        require(completion.keys == setOf("text", "conversation"))
        return AgentTurnResult.Completed(AgentReply(PrivateText(completion.text("text")),
            AgentConversationRef(completion.text("conversation"))))
    }
    private fun failure(packet: JsonObject): FailureCode? {
        if (packet.text("type") != "failed") return null
        val name = packet.text("code")
        val code = FailureCode.entries.singleOrNull { it.name == name }
        return code?.takeIf { it in setOf(FailureCode.INVALID_REQUEST, FailureCode.INVALID_OUTPUT,
            FailureCode.RUNTIME_BUSY, FailureCode.PROVIDER_CHANGED, FailureCode.REMOTE_PROTOCOL_FAILED,
            FailureCode.REMOTE_STATE_UNKNOWN, FailureCode.PROVIDER_OFFLINE, FailureCode.NETWORK_PERMISSION_DENIED,
            FailureCode.DELEGATION_POLICY_REJECTED, FailureCode.WORKSPACE_INVITE_REQUIRED, FailureCode.WORKSPACE_NOT_READY,
            FailureCode.AGENT_NOT_UNIQUE, FailureCode.WORKSPACE_PROJECT_REQUIRED, FailureCode.WORKSPACE_PROJECT_AMBIGUOUS,
            FailureCode.WORKSPACE_PROJECT_PEER_UNCONFIRMED, FailureCode.WORKSPACE_PROJECT_GRANT_UNSEEN, FailureCode.WORKSPACE_PROJECT_OWNER_MISSING, FailureCode.WORKSPACE_PROJECT_WRITE_PENDING,
            FailureCode.ACCOUNT_DEVICE_SOURCE_UNCONFIRMED, FailureCode.ACCOUNT_DEVICE_JOIN_UNCONFIRMED,
            FailureCode.ACCOUNT_DEVICE_PROJECT_PENDING, FailureCode.NATIVE_WORKSPACE_EXISTS, FailureCode.STORAGE_FAILED,
            FailureCode.WORKSPACE_WORKER_START_FAILED, FailureCode.WORKSPACE_ADMISSION_TIMEOUT,
            FailureCode.WORKSPACE_AGENT_NOT_READY, FailureCode.AGENT_CONVERSATION_UNAVAILABLE,
            FailureCode.AGENT_CHAT_REFERENCE_UNSAVED, FailureCode.DESKTOP_RUN_ENDED) } ?: FailureCode.REMOTE_PROTOCOL_FAILED
    }
}

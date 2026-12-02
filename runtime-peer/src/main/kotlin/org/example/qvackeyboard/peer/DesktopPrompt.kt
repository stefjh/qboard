package org.example.qvackeyboard.peer

import kotlinx.serialization.json.*
import org.example.qvackeyboard.core.PrivateText
import org.example.qvackeyboard.workflows.*

internal fun AgentRequestContext.wireTime() = buildJsonObject {
    put("instant", instant.toString())
    put("timeZone", timeZone.id)
    put("localDateTime", localDateTime)
}

/** The guest build exports the framing used by its final submit check. */
internal class DesktopPrompt(framing: String) {
    private val contract = Json.parseToJsonElement(framing).jsonObject
    private val frames = contract.getValue("frames").jsonObject
    private val maxCodePoints = contract.getValue("maxCodePoints").jsonPrimitive.int.also { require(it > 0) }

    fun prepare(turn: AgentTurn, destination: TextDestination.Desktop, remainingMillis: () -> Long): PreparedDesktopTurn? {
        val question = turn as? AgentTurn.Question
        val frame = frames.getValue(question?.preferences?.style?.wire ?: "choice").jsonObject
        val data = buildJsonObject {
            put(if (question == null) "chosenAnswer" else "request", turn.text.value)
            put("writingPreferences", question?.preferences?.instructions.orEmpty())
            put("phoneTime", turn.context.wireTime())
        }
        val text = frame.getValue("before").jsonPrimitive.content + data + frame.getValue("after").jsonPrimitive.content
        if (text.codePointCount(0, text.length) > maxCodePoints) return null
        return PreparedDesktopTurn(turn, destination, PrivateText(text), remainingMillis)
    }
}

/** Keep the reviewed bytes and their chat with the turn that generated them. */
internal class PreparedDesktopTurn(
    val turn: AgentTurn,
    val destination: TextDestination.Desktop,
    text: PrivateText,
    remainingMillis: () -> Long,
) {
    val preview = OutboundText(
        destination, text,
        when (turn) {
            is AgentTurn.Question -> TextOrigin.USER_ACTION
            is AgentTurn.FollowUp -> TextOrigin.EXTERNAL_CHOICE
        },
        summary = turn.text,
        remainingMillis = remainingMillis,
    )
}

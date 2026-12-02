package org.example.qvackeyboard.workflows

enum class AgentAnswerStyle(val wire: String) { ASK("ask"), DRAFT("draft") }
enum class AgentConversationMode(val wire: String) { FRESH("fresh"), CONTINUE("continue") }

/** User instructions shape the reply. They confer no workspace or tool authority. */
data class AgentReplyPreferences(
    val style: AgentAnswerStyle = AgentAnswerStyle.ASK,
    val instructions: String = "",
) {
    init {
        require(instructions.codePointCount(0, instructions.length) <= MAX_INSTRUCTIONS &&
            instructions.none { it.isISOControl() && it !in "\n\t" })
    }
    override fun toString() = "AgentReplyPreferences([configured])"

    companion object { const val MAX_INSTRUCTIONS = 500; val DEFAULT = AgentReplyPreferences() }
}

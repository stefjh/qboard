package org.example.qvackeyboard.capture

import org.example.qvackeyboard.core.OperationId
import org.example.qvackeyboard.core.PresetId
import org.example.qvackeyboard.keyboard.ReadinessFix
import org.example.qvackeyboard.workflows.AgentConversationMode
import org.example.qvackeyboard.workflows.RecoveryAction
import org.example.qvackeyboard.workflows.ReviewTicket

/** UI gestures carry values, not permission to run a model or acquire an editor. */
internal sealed interface KeyboardCommand {
    data object Listen : KeyboardCommand
    data object Selection : KeyboardCommand
    data class AskAgent(val conversation: AgentConversationMode) : KeyboardCommand
    sealed interface Review : KeyboardCommand
    data class ApproveText(val ticket: ReviewTicket, val pause: Boolean) : Review
    data class DismissText(val ticket: ReviewTicket) : Review
    data class AcknowledgeDesktopNotice(val notice: String) : KeyboardCommand
    data object ResumeTextReview : Review
    data object Cancel : KeyboardCommand
    data object Settings : KeyboardCommand
    data object EditModifiers : KeyboardCommand
    data object ModifierChanged : KeyboardCommand
    data object ParametersChanged : KeyboardCommand
    data class SelectPreset(val id: PresetId) : KeyboardCommand
    data class Repair(val fix: ReadinessFix) : KeyboardCommand
    data class Recover(val operation: OperationId, val ticket: Long, val action: RecoveryAction) : KeyboardCommand
    data class Answer(val operation: OperationId, val ticket: Long, val choice: Int) : KeyboardCommand
    data class Source(val operation: OperationId, val ticket: Long, val language: String) : KeyboardCommand
}

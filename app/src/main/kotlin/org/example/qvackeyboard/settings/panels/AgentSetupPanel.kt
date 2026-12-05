package org.example.qvackeyboard.settings.panels

import org.example.qvackeyboard.pairing.InvitationKind
import org.example.qvackeyboard.settings.state.AgentSetupController
import org.example.qvackeyboard.settings.state.AgentSetupMessage
import org.example.qvackeyboard.settings.state.AgentSetupOperation
import org.example.qvackeyboard.settings.state.AgentSetupProposal
import org.example.qvackeyboard.settings.state.AgentSetupState
import org.example.qvackeyboard.workflows.WorkspaceInspection
import android.content.Context
import android.view.View
import android.widget.CheckBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.example.qvackeyboard.R
import org.example.qvackeyboard.core.*

/** Widgets render a page-owned controller; no metadata check itself is consent. */
internal class AgentSetupPanel(context: Context, scope: CoroutineScope, ui: SettingsWidgets,
    controller: AgentSetupController, scan: (InvitationKind) -> Unit, scanNotice: Int? = null,
    confirmStop: (() -> Unit) -> Unit, preferences: () -> Unit) {
    val view = ui.column()

    init {
        fun label(id: Int) = context.getString(id)
        fun error(code: FailureCode) = label(WorkspaceSetupPresentation.message(code))
        val current = ui.text("")
        val status = ui.text("").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val guide = ui.column().apply {
            listOf(R.string.agent_native_step_share, R.string.agent_native_step_invite,
                R.string.agent_native_step_approve, R.string.agent_native_step_ask).forEach { addView(ui.text(label(it))) }
        }
        val guideButton = ui.button("", controller::toggleGuide)
        var renderedProposal: AgentSetupProposal? = null
        val consent = CheckBox(context).apply { text = label(R.string.agent_consent); isSaveEnabled = false }
        consent.setOnCheckedChangeListener { _, checked -> controller.consent(renderedProposal, checked) }
        val save = ui.button(label(R.string.agent_save)) { controller.save(renderedProposal) }
        val check = ui.button(label(R.string.agent_native_check), controller::check)
        val scanButton = ui.button(label(R.string.agent_native_scan)) { if (scope.isActive && !controller.state.value.busy) scan(InvitationKind.WORKSPACE) }
        val pairDevice = ui.button(label(R.string.agent_pair_account)) {
            if (scope.isActive && controller.state.value.canPairDevice) scan(InvitationKind.ACCOUNT_DEVICE)
        }
        val discardDevice = ui.button(label(R.string.agent_discard_device)) {
            android.app.AlertDialog.Builder(context).setMessage(R.string.agent_confirm_discard_device)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.agent_discard_device) { _, _ -> controller.discardIncompleteDevice() }.show()
        }
        val deviceHelp = ui.text(label(R.string.agent_device_scope))
        val editPreferences = ui.button(label(R.string.agent_reply_settings)) {
            if (scope.isActive && !controller.state.value.busy && controller.state.value.hasApproval) preferences()
        }
        val progress = android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        }
        val cancel = ui.button(label(android.R.string.cancel)) {
            if (controller.state.value.operation == AgentSetupOperation.LINK_DEVICE) {
                confirmStop {
                    if (controller.state.value.operation == AgentSetupOperation.LINK_DEVICE) controller.cancel()
                }
            } else controller.cancel()
        }
        val revoke = ui.button(label(R.string.agent_native_disconnect), controller::revoke)
        fun approvalDetails(inspection: WorkspaceInspection): String {
            val candidate = inspection.candidate
            val audience = when (val count = inspection.otherMembers) {
                null -> label(R.string.agent_audience_unknown)
                0 -> label(R.string.agent_audience_no_others)
                else -> context.resources.getQuantityString(R.plurals.agent_audience_others, count, count)
            }
            return context.getString(R.string.agent_native_checked, candidate.model.value, candidate.identity.agent.value,
                candidate.identity.workspace.value, candidate.identity.provider.value.chunked(8).joinToString(" "), audience)
        }
        fun render(state: AgentSetupState) {
            guide.visibility = if (state.guideExpanded) View.VISIBLE else View.GONE
            guideButton.text = label(if (state.guideExpanded) R.string.agent_native_guide_hide else R.string.agent_native_guide_show)
            val feedback = when (val message = state.message) {
                null -> scanNotice?.let(::label).orEmpty()
                AgentSetupMessage.Checking -> label(R.string.agent_native_checking)
                AgentSetupMessage.Joining -> label(R.string.agent_native_joining)
                AgentSetupMessage.LinkingDevice -> label(R.string.agent_device_linking)
                is AgentSetupMessage.DeviceLinked -> label(R.string.agent_device_linked) + "\n" +
                    approvalDetails(message.inspection)
                AgentSetupMessage.DeviceApprovalSaved -> label(R.string.agent_device_approved)
                is AgentSetupMessage.Checked -> approvalDetails(message.inspection)
                AgentSetupMessage.DeviceInterrupted -> label(R.string.agent_device_interrupted)
                AgentSetupMessage.Cancelled -> label(R.string.agent_native_cancelled)
                AgentSetupMessage.Saved -> label(R.string.agent_saved)
                AgentSetupMessage.DeviceReplicaRemoved -> label(R.string.agent_device_removed)
                AgentSetupMessage.LocalPairingErased -> label(R.string.agent_native_local_erased)
                AgentSetupMessage.Left -> label(R.string.agent_native_left)
                AgentSetupMessage.DisconnectUnconfirmed -> label(R.string.agent_native_disconnect_unconfirmed)
                is AgentSetupMessage.Failed -> if (message.linkingDevice)
                    context.getString(R.string.agent_device_link_failed, error(message.code)) else error(message.code)
            }
            status.showStatus(scanNotice?.let { if (state.message == null) feedback else label(it) + "\n" + feedback } ?: feedback, state.message is AgentSetupMessage.Failed ||
                state.message == AgentSetupMessage.DisconnectUnconfirmed || state.message == AgentSetupMessage.DeviceInterrupted ||
                (state.message == null && scanNotice != null && scanNotice != R.string.agent_device_scan_cancelled))
            status.visibility = if (feedback.isEmpty()) View.GONE else View.VISIBLE
            val saved = state.saved
            val approval = (saved as? Outcome.Success)?.value
            current.text = when {
                saved == null -> ""
                saved is Outcome.Failed -> error(saved.code)
                approval != null -> context.getString(R.string.agent_native_configured, approval.candidate.model.value)
                else -> label(R.string.agent_native_not_saved)
            }
            renderedProposal = state.proposal
            consent.isChecked = state.consent
            consent.visibility = if (state.proposal != null) View.VISIBLE else View.GONE
            save.visibility = consent.visibility; save.isEnabled = state.canSave
            val linking = state.operation == AgentSetupOperation.LINK_DEVICE
            progress.visibility = if (linking) View.VISIBLE else View.GONE
            cancel.setText(if (linking) R.string.agent_device_stop else android.R.string.cancel)
            cancel.visibility = if (state.checking) View.VISIBLE else View.GONE
            listOf(check, revoke, scanButton, editPreferences).forEach { it.isEnabled = !state.busy }
            discardDevice.visibility = if (state.deviceLinkRetryAvailable) View.VISIBLE else View.GONE
            discardDevice.isEnabled = !state.busy
            pairDevice.isEnabled = state.canPairDevice
            // Even a malformed local grant can be explicitly revoked.
            editPreferences.visibility = if (state.hasApproval) View.VISIBLE else View.GONE
        }
        view.addView(ui.text(label(R.string.agent_native_title), true))
        listOf(status, progress, cancel, consent, save, current, guideButton, guide, scanButton, deviceHelp, pairDevice, discardDevice, check, revoke).forEach { view.addView(it) }
        view.addView(ui.text(label(R.string.agent_workspace_compatibility)))
        view.addView(ui.text(label(R.string.agent_native_update_help)))
        view.addView(editPreferences)
        render(controller.state.value)
        scope.launch { controller.state.collect(::render) }
    }
}

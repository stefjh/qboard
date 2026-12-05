package org.example.qvackeyboard.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.util.Log
import org.example.qvackeyboard.R
import org.example.qvackeyboard.pairing.InvitationKind
import org.example.qvackeyboard.wiring.ScannedInvitation
import org.example.qvackeyboard.wiring.WorkspaceInvitationScanner

internal val InvitationKind.requestCode: Int get() = when (this) {
    InvitationKind.WORKSPACE -> 43
    InvitationKind.ACCOUNT_DEVICE -> 44
}

internal fun invitationForRequest(code: Int) = InvitationKind.entries.singleOrNull { it.requestCode == code }

/** A scan returns a one-use invitation. Only the fact that the scanner is open survives recreation. */
internal class SettingsWorkspaceScan(
    private val activity: Activity,
    private val scanner: WorkspaceInvitationScanner,
) {
    var pending = false
        private set
    private var notice: Int? = null

    fun restore(wasPending: Boolean, interrupted: InvitationKind?) {
        pending = wasPending
        notice = when (interrupted) {
            InvitationKind.ACCOUNT_DEVICE -> R.string.agent_device_interrupted
            InvitationKind.WORKSPACE -> R.string.agent_workspace_interrupted
            null -> null
        }
    }

    fun takeNotice() = notice.also { notice = null }

    fun confirm(kind: InvitationKind, current: () -> Boolean, refresh: () -> Unit): AlertDialog {
        val device = kind == InvitationKind.ACCOUNT_DEVICE
        val dialog = AlertDialog.Builder(activity)
        if (device) dialog.setTitle(R.string.settings_device_link_question).setMessage(R.string.agent_device_scan_consent)
        else dialog.setTitle(R.string.agent_native_join_title).setMessage(R.string.agent_native_join_consent)
        return dialog.setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(if (device) R.string.agent_scan_device else R.string.agent_native_scan) { _, _ ->
                if (!current()) return@setPositiveButton
                pending = true
                notice = null
                try {
                    activity.startActivityForResult(scanner.createIntent(kind), kind.requestCode)
                } catch (_: Exception) {
                    pending = false
                    Log.e("QBoardSettings", "WORKSPACE_SCANNER_START_FAILED")
                    notice = R.string.agent_native_scan_unavailable
                    refresh()
                }
            }.show()
    }

    fun receive(code: Int, result: Int, data: Intent?, onEnrollmentPage: Boolean, start: (ScannedInvitation) -> Boolean): Boolean {
        val kind = invitationForRequest(code) ?: return false
        pending = false
        val scanned = try {
            if (result == Activity.RESULT_OK) scanner.readResult(data) else null
        } catch (_: Exception) {
            Log.e("QBoardSettings", "WORKSPACE_SCAN_READ_FAILED")
            if (onEnrollmentPage) {
                notice = R.string.agent_native_scan_read_failed
            }
            return true
        }
        // Consume the scanner handoff even if navigation already dismissed the enrollment page.
        if (!onEnrollmentPage) return true
        val device = kind == InvitationKind.ACCOUNT_DEVICE
        val invitation = ScannedInvitation.from(kind, scanned)
        notice = when {
            invitation != null -> if (start(invitation)) null else R.string.agent_scan_busy
            scanned != null -> R.string.agent_native_scan_read_failed
            result == Activity.RESULT_OK -> R.string.agent_native_qr_expired
            device -> R.string.agent_device_scan_cancelled
            else -> R.string.agent_native_scan_incomplete
        }
        return true
    }
}

package org.example.qvackeyboard.workspaceqr

import android.content.Context
import android.content.Intent

object WorkspaceQr {
    fun scanner(context: Context, format: QrScanFormat): Intent =
        WorkspaceScanContract.setFormat(Intent(context, WorkspaceQrActivity::class.java), format)

    fun take(result: Intent?): String? = WorkspaceScanContract.take(result)
}

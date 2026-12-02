package org.example.qvackeyboard.workspaceqr

import android.content.Intent

/** Persistable intents carry the public format or a one-use handle. The invitation stays in memory. */
internal object WorkspaceScanContract {
    private const val SCAN_HANDLE = "workspace-scan-handle"
    private const val FORMAT_PREFIX = "scan-format-prefix"
    private const val FORMAT_MAX_LENGTH = "scan-format-max-length"
    private val handoff by lazy { ScanHandoff<String>() }

    fun setFormat(intent: Intent, format: QrScanFormat): Intent = intent
        .putExtra(FORMAT_PREFIX, format.prefix)
        .putExtra(FORMAT_MAX_LENGTH, format.maxLength)

    fun readFormat(intent: Intent): QrScanFormat? {
        val prefix = intent.getStringExtra(FORMAT_PREFIX) ?: return null
        return try { QrScanFormat(prefix, intent.getIntExtra(FORMAT_MAX_LENGTH, 0)) }
        catch (_: IllegalArgumentException) { null }
    }

    fun result(value: String): Intent = Intent().putExtra(SCAN_HANDLE, handoff.put(value))

    fun take(result: Intent?): String? = handoff.take(result?.getStringExtra(SCAN_HANDLE))
}

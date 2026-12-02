package org.example.qvackeyboard.workspaceqr

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID

/** Main-thread handoff: Android can save a pending activity result, so give it only an opaque handle. */
internal class ScanHandoff<T : Any> {
    private val lifetimeMillis = 30_000L
    private class Entry<T>(val handle: String, val invite: T, val expiresAt: Long)
    private val main = Handler(Looper.getMainLooper())
    private var pending: Entry<T>? = null
    private val expire = Runnable { pending = null }

    fun put(invite: T): String {
        clear()
        val handle = UUID.randomUUID().toString()
        pending = Entry(handle, invite, SystemClock.elapsedRealtime() + lifetimeMillis)
        main.postDelayed(expire, lifetimeMillis)
        return handle
    }

    fun take(handle: String?): T? {
        val entry = pending?.takeIf { it.handle == handle } ?: return null
        clear()
        return entry.invite.takeIf { SystemClock.elapsedRealtime() < entry.expiresAt }
    }

    private fun clear() {
        main.removeCallbacks(expire)
        pending = null
    }
}

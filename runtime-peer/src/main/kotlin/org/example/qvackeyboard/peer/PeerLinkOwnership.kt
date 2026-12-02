package org.example.qvackeyboard.peer

import android.os.SystemClock

/** Only the exchange's mechanical ownership is shared. Callers still validate
 * their own protocol, approval, and meaning of a missing reply. */
internal suspend fun <T : Any> openOwnedPeer(
    close: suspend () -> Unit,
    budgetMillis: Long,
    elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    exchange: suspend (remainingMillis: () -> Long) -> T?,
): T? {
    val started = elapsedRealtime()
    var transferred = false
    try {
        return exchange { (budgetMillis - (elapsedRealtime() - started)).coerceAtLeast(0L) }
            .also { transferred = it != null }
    } finally {
        if (!transferred) close()
    }
}

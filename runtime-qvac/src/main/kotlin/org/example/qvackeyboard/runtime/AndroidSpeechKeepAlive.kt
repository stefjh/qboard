package org.example.qvackeyboard.runtime

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Process-scoped policy for retaining an idle speech worker across editor changes. */
internal class AndroidSpeechKeepAlive private constructor(
    private val app: Context,
    private val manager: ActivityManager,
    private val keyguard: KeyguardManager,
    private val power: PowerManager,
) {
    val policy = SpeechKeepAlive(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        SystemClock::elapsedRealtime,
        canRetain = {
            power.isInteractive && !keyguard.isKeyguardLocked &&
                !ActivityManager.MemoryInfo().also(manager::getMemoryInfo).lowMemory
        },
    )

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    fun observe(evict: (SpeechEviction) -> Unit) {
        val screen = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) evict(SpeechEviction.SCREEN_OFF)
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(screen, filter)

        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() = evict(SpeechEviction.MEMORY)
            override fun onTrimMemory(level: Int) {
                // UI_HIDDEN also occurs during ordinary app switches. BACKGROUND
                // means Android has moved this process onto the reclaimable LRU list.
                val reclaimable = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                val legacyPressure = Build.VERSION.SDK_INT < 34 && level in
                    ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE..ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
                if (reclaimable || legacyPressure) {
                    android.util.Log.i("QvacRuntime", "SPEECH_TRIM level=$level")
                    evict(if (reclaimable) SpeechEviction.BACKGROUND else SpeechEviction.MEMORY)
                }
            }
        })
    }

    companion object {
        fun create(app: Context): AndroidSpeechKeepAlive? {
            val manager = app.getSystemService(ActivityManager::class.java) ?: return null
            if (manager.isLowRamDevice) return null
            val keyguard = app.getSystemService(KeyguardManager::class.java) ?: return null
            val power = app.getSystemService(PowerManager::class.java) ?: return null
            return AndroidSpeechKeepAlive(app, manager, keyguard, power)
        }
    }
}

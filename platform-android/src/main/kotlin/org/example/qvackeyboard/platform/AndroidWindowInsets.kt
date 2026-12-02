package org.example.qvackeyboard.platform

import android.graphics.Rect
import android.os.Build
import android.view.WindowInsets

/** Android 10 uses legacy resize/insets; typed inset APIs start at Android 11, not our min SDK. */
object AndroidWindowInsets {
    @Suppress("DEPRECATION")
    fun navigationBottom(insets: WindowInsets): Int = if (Build.VERSION.SDK_INT >= 30)
        insets.getInsets(WindowInsets.Type.navigationBars()).bottom else insets.systemWindowInsetBottom

    @Suppress("DEPRECATION")
    fun settingsContent(insets: WindowInsets): Rect {
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsets.Type.ime())
            return Rect(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
        }
        return Rect(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
            insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
    }
}

package org.example.qvackeyboard.capture

import android.content.ComponentName
import org.example.qvackeyboard.wiring.QBoardApplication

/** Stable Android manifest entry point shared by existing installations. */
internal class CaptureApplication : QBoardApplication() {
    override val imeComponent get() = ComponentName(this, LocalSpeechInputMethodService::class.java)
}

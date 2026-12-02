package org.example.qvackeyboard.core

/** Default capture shape shared by the IME, private recording reader and engine adapters. */
object VoiceCaptureProfile {
    val format = AudioFormat(16_000, 1, 16)
    const val MAX_MILLIS = 60_000L
    private val layout = Pcm16Layout(format)
    val frameBytes = layout.frameBytes
    val maxBytes = Math.toIntExact(layout.capacity(MAX_MILLIS))
}

/** Count complete PCM16 frames so a recording limit cannot leave a partial sample. */
class Pcm16Layout(format: AudioFormat) {
    init { require(format.sampleRateHz > 0 && format.channelCount > 0 && format.bitsPerSample == 16) }
    val frameBytes = Math.multiplyExact(format.channelCount, 2)
    private val bytesPerSecond = Math.multiplyExact(format.sampleRateHz.toLong(), frameBytes.toLong())

    fun capacity(millis: Long): Long {
        require(millis > 0)
        val bytes = Math.multiplyExact(millis, bytesPerSecond) / 1_000
        return bytes - bytes % frameBytes
    }

    fun durationMillis(bytes: Long): Long {
        require(bytes >= 0 && bytes % frameBytes == 0L)
        return Math.multiplyExact(bytes, 1_000L) / bytesPerSecond
    }
}

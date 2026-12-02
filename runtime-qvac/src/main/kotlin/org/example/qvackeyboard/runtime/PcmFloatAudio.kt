package org.example.qvackeyboard.runtime

import org.example.qvackeyboard.core.*

internal object PcmFloatAudio {
    fun validate(pcm: ByteArray, format: AudioFormat) {
        require(format == VoiceCaptureProfile.format && pcm.isNotEmpty() && pcm.size % VoiceCaptureProfile.frameBytes == 0)
        require(pcm.size <= VoiceCaptureProfile.maxBytes)
    }
    /** Parakeet byte buffers use PCM16; Whisper byte buffers use configured float32. */
    fun encode(pcm: ByteArray, format: AudioFormat, encoding: SpeechAudioEncoding): ByteArray {
        validate(pcm, format)
        return when (encoding) {
            SpeechAudioEncoding.PCM16 -> pcm.copyOf()
            SpeechAudioEncoding.FLOAT32 -> convert(pcm, format)
        }
    }
    /** QVAC Whisper f32le input. Signed PCM16 normalization must preserve the negative extreme. */
    fun convert(pcm: ByteArray, format: AudioFormat): ByteArray {
        validate(pcm, format)
        val output = ByteArray(pcm.size * 2)
        for (i in pcm.indices step 2) {
            val sample = ((pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)).toShort().toInt()
            val bits = (sample / 32768f).toBits()
            val offset = i * 2
            for (byte in 0..3) output[offset + byte] = (bits ushr (byte * 8)).toByte()
        }
        return output
    }
}

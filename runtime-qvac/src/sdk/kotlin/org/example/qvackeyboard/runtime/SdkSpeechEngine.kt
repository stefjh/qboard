package org.example.qvackeyboard.runtime

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.example.qvackeyboard.core.VoiceCaptureProfile

/** Keep native options together. New checkpoints using an existing engine
 * do not introduce a branch into the keyboard or a separate SDK client. */
internal enum class SdkSpeechEngine(val type: String, val encoding: SpeechAudioEncoding) {
    WHISPER("whispercpp-transcription", SpeechAudioEncoding.FLOAT32),
    PARAKEET("parakeet-transcription", SpeechAudioEncoding.PCM16),
    MOSS("moss-transcribe", SpeechAudioEncoding.PCM16);

    fun config(model: ApprovedSpeechModel, language: String) = buildJsonObject {
        model.languageRouting.nativeArgument(language)?.let { put("language", it) }
        when (this@SdkSpeechEngine) {
            WHISPER -> {
                put("audio_format", "f32le")
                put("strategy", "greedy")
                put("translate", false)
                put("no_context", true)
                put("no_timestamps", true)
                put("print_realtime", false)
                put("print_progress", false)
                put("print_timestamps", false)
                put("print_special", false)
                put("n_threads", model.threads)
                put("contextParams", buildJsonObject { put("use_gpu", false); put("flash_attn", false) })
            }
            PARAKEET -> {
                put("maxThreads", model.threads)
                put("useGPU", false)
                put("sampleRate", VoiceCaptureProfile.format.sampleRateHz)
                put("channels", VoiceCaptureProfile.format.channelCount)
                put("captionEnabled", false)
                put("timestampsEnabled", false)
                put("streaming", false)
            }
            MOSS -> {
                // Its strict config has no language, PCM format or streaming option.
                check(model.languageRouting == SpeechLanguageRouting.AUTOMATIC)
                put("maxThreads", model.threads)
                put("useGPU", false)
            }
        }
    }

    companion object {
        fun of(model: ApprovedSpeechModel): SdkSpeechEngine =
            entries.singleOrNull { it.type == model.binding.engine } ?: error("Unsupported speech engine")
    }
}

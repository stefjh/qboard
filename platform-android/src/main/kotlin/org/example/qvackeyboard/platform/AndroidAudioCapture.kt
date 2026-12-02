package org.example.qvackeyboard.platform

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat as AndroidFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.AudioCapture

class AndroidAudioCapture(context: Context, store: RecordingStore, owner: CoroutineScope) : AudioCapture by
    PcmAudioCapture(AndroidPcmFactory(context), store, owner, VoiceCaptureProfile.format)

private class AndroidPcmFactory(private val context: Context) : PcmDeviceFactory {
    override fun open(): Outcome<PcmDevice> {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return Outcome.Failed(FailureCode.PERMISSION_DENIED)
        }
        var recorder: AudioRecord? = null
        return try {
            val format = VoiceCaptureProfile.format
            // Android's mask and encoding below implement this exact capture contract.
            check(format.channelCount == 1 && format.bitsPerSample == 16)
            val minimum = AudioRecord.getMinBufferSize(format.sampleRateHz, AndroidFormat.CHANNEL_IN_MONO, AndroidFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) return Outcome.Failed(FailureCode.AUDIO_UNAVAILABLE)
            recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, format.sampleRateHz,
                AndroidFormat.CHANNEL_IN_MONO, AndroidFormat.ENCODING_PCM_16BIT, maxOf(minimum, 4096))
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            Outcome.Success(AndroidPcmDevice(recorder))
        } catch (_: SecurityException) {
            recorder?.release()
            Outcome.Failed(FailureCode.PERMISSION_DENIED)
        } catch (_: Exception) {
            recorder?.release()
            Outcome.Failed(FailureCode.AUDIO_UNAVAILABLE)
        }
    }
}
private class AndroidPcmDevice(private val recorder: AudioRecord) : PcmDevice {
    override fun start() {
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
    }
    override fun read(buffer: ByteArray, count: Int): Int = recorder.read(buffer, 0, count, AudioRecord.READ_NON_BLOCKING)
    override fun stop() = recorder.stop()
    override fun close() = recorder.release()
}

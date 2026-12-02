package org.example.qvackeyboard.platform

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.AudioCapture
import org.example.qvackeyboard.workflows.RecordingRequest
import java.io.FileOutputStream

/** Nonblocking device boundary. Zero means no samples yet; negative means device failure. */
interface PcmDevice {
    fun start()
    fun read(buffer: ByteArray, count: Int): Int
    fun stop()
    fun close()
}
fun interface PcmDeviceFactory { fun open(): Outcome<PcmDevice> }

/** One owned recording. The service owns its reader; stop/cancel joins it before closing the device. */
class PcmAudioCapture(
    private val factory: PcmDeviceFactory,
    private val store: RecordingStore,
    private val owner: CoroutineScope,
    private val format: AudioFormat,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AudioCapture {
    private val lock = Mutex()
    private var active: Capture? = null
    private class Capture(val operation: OperationId, val id: AudioId, val device: PcmDevice) {
        var reader: Job? = null
        @Volatile var stopping = false
        @Volatile var failed = false
        val failure = CompletableDeferred<FailureCode>()
        fun fail() {
            failed = true
            failure.complete(FailureCode.AUDIO_UNAVAILABLE)
        }
    }

    override suspend fun start(request: RecordingRequest): Outcome<Unit> = withContext(dispatcher) {
        lock.withLock {
            if (active != null) return@withLock Outcome.Failed(FailureCode.AUDIO_UNAVAILABLE)
            var device: PcmDevice? = null
            try {
                val layout = Pcm16Layout(format)
                val frameBytes = layout.frameBytes
                val maximum = layout.capacity(request.maxDurationMillis)
                require(maximum >= frameBytes)
                when (val opened = factory.open()) {
                    is Outcome.Failed -> return@withLock opened
                    is Outcome.Success -> device = opened.value
                }
                val (id, file) = store.create(request.operation)
                val capture = Capture(request.operation, id, requireNotNull(device))
                capture.device.start()
                currentCoroutineContext().ensureActive()
                active = capture
                capture.reader = owner.launch(dispatcher) {
                    try {
                        FileOutputStream(file).use { output ->
                            val buffer = ByteArray(4096)
                            var remaining = maximum
                            while (isActive && !capture.stopping && remaining > 0) {
                                val wanted = minOf(buffer.size.toLong(), remaining).toInt()
                                val count = capture.device.read(buffer, wanted)
                                if (count == 0) { delay(20); continue }
                                if (count < 0 || count > wanted || count % frameBytes != 0) {
                                    if (!capture.stopping) capture.fail()
                                    break
                                }
                                output.write(buffer, 0, count)
                                remaining -= count
                            }
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { if (!capture.stopping) capture.fail() }
                    finally { runCatching { capture.device.stop() } }
                }
                Outcome.Success(Unit)
            } catch (cancelled: CancellationException) {
                device?.close()
                store.release(request.operation)
                throw cancelled
            } catch (_: Exception) {
                device?.close()
                store.release(request.operation)
                Outcome.Failed(FailureCode.AUDIO_UNAVAILABLE)
            }
        }
    }

    override suspend fun awaitFailure(operation: OperationId): FailureCode {
        val failure = lock.withLock { active?.takeIf { it.operation === operation }?.failure }
        // Never attach a foreign/stale capability to whatever happens to be recording now.
        return failure?.await() ?: awaitCancellation()
    }

    override suspend fun stop(operation: OperationId): Outcome<RecordedAudio> = withContext(dispatcher) {
        lock.withLock {
            val capture = active?.takeIf { it.operation == operation }
                ?: return@withLock Outcome.Failed(FailureCode.AUDIO_UNAVAILABLE)
            finish(capture)
            val bytes = store.byteCount(capture.id)
            if (capture.failed || bytes == 0L) Outcome.Failed(FailureCode.AUDIO_UNAVAILABLE)
            else Outcome.Success(RecordedAudio(capture.id, format, Pcm16Layout(format).durationMillis(bytes)))
        }
    }
    override suspend fun cancel(operation: OperationId) = withContext(dispatcher) {
        lock.withLock { active?.takeIf { it.operation == operation }?.let { finish(it) } }
        Unit
    }
    private suspend fun finish(capture: Capture) {
        capture.stopping = true
        // stop may already have happened when the reader hit its byte limit.
        runCatching { capture.device.stop() }
        capture.reader?.cancelAndJoin()
        capture.device.close()
        active = null
    }
    override suspend fun release(operation: OperationId) = withContext(dispatcher) {
        cancel(operation)
        store.release(operation)
    }
}

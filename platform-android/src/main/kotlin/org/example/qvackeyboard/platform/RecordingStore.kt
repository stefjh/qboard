package org.example.qvackeyboard.platform

import org.example.qvackeyboard.core.*
import java.io.File
import java.util.UUID

/** Only this dedicated no-backup directory is swept, never arbitrary app caches or user files. */
class RecordingStore(private val directory: File) {
    private val recordings = mutableMapOf<OperationId, Pair<AudioId, File>>()

    init {
        check(directory.isDirectory || directory.mkdirs())
        checkNotNull(directory.listFiles()) { "Recording directory unreadable" }
            .filter { it.name.startsWith("capture-") }
            .forEach { check(it.delete()) }
    }

    @Synchronized fun create(operation: OperationId): Pair<AudioId, File> {
        check(operation !in recordings)
        val file = File.createTempFile("capture-", ".pcm", directory)
        try {
            check(file.setReadable(false, false) && file.setWritable(false, false))
            check(file.setReadable(true, true) && file.setWritable(true, true))
        } catch (failure: Exception) {
            check(file.delete())
            throw failure
        }
        return (AudioId(UUID.randomUUID().toString()) to file).also { recordings[operation] = it }
    }

    @Synchronized fun release(operation: OperationId) {
        val entry = recordings[operation] ?: return
        check(!entry.second.exists() || entry.second.delete())
        recordings.remove(operation)
    }

    /** Bounded owned-audio bridge. Call on IO; never return a path to workflows or UI. */
    @Synchronized fun read(recording: RecordedAudio, maximumBytes: Int): ByteArray {
        require(maximumBytes > 0)
        val owned = file(recording.id)
        require(owned.length() in 1..maximumBytes.toLong())
        return owned.inputStream().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(count > 0 && output.size().toLong() + count <= maximumBytes)
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    @Synchronized fun byteCount(id: AudioId): Long = file(id).length()
    @Synchronized private fun file(id: AudioId): File = recordings.values.single { it.first == id }.second
}

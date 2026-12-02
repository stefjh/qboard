package org.example.qvackeyboard.platform

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.PresetRepository
import org.example.qvackeyboard.workflows.PresetWriteOutcome

class FilePresetRepository(
    private val file: File,
    starters: List<PromptPreset>,
    upgrades: List<Pair<PromptPreset, PromptPreset>> = emptyList(),
) : PresetRepository {
    private val starters = starters.map { it.detached() }
    private val upgrades = upgrades.map { (before, after) -> before.detached() to after.detached() }
    private val lock = Mutex()

    override suspend fun list(): Outcome<List<PromptPreset>> =
        access(Outcome.Failed(FailureCode.STORAGE_FAILED)) { Outcome.Success(read()) }

    override suspend fun get(id: PresetId): Outcome<PromptPreset?> =
        access(Outcome.Failed(FailureCode.STORAGE_FAILED)) {
            Outcome.Success(read().singleOrNull { it.id == id })
        }

    override suspend fun save(preset: PromptPreset, expectedRevision: Long?): PresetWriteOutcome =
        access(PresetWriteOutcome.Failed(FailureCode.STORAGE_FAILED)) {
            val items = read()
            val old = items.singleOrNull { it.id == preset.id }
            if (old?.revision != expectedRevision) return@access PresetWriteOutcome.RevisionConflict

            val saved = preset.copy(revision = Math.addExact(expectedRevision ?: 0L, 1L))
            write(items.filterNot { it.id == saved.id } + saved)
            PresetWriteOutcome.Saved(saved)
        }

    override suspend fun delete(id: PresetId, expectedRevision: Long): PresetWriteOutcome =
        access(PresetWriteOutcome.Failed(FailureCode.STORAGE_FAILED)) {
            val items = read()
            if (items.singleOrNull { it.id == id }?.revision != expectedRevision) {
                return@access PresetWriteOutcome.RevisionConflict
            }
            write(items.filterNot { it.id == id })
            PresetWriteOutcome.Deleted
        }

    private suspend fun <T> access(failure: T, block: () -> T): T = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure
            }
        }
    }

    private fun read(): List<PromptPreset> {
        if (!file.exists()) write(starters)
        val decoded = file.inputStream().use { stream ->
            require(stream.channel.size() <= MAX_PRESET_BYTES)
            PresetCodec.read(DataInputStream(stream.buffered()))
        }
        // Only an untouched starter at its original revision is eligible for an upgrade.
        val migrated = decoded.items.map { item ->
            val upgrade = upgrades.firstOrNull { (before, _) ->
                before.revision == item.revision && before.sameConfiguration(item)
            }
            upgrade?.second?.copy(revision = Math.addExact(item.revision, 1L)) ?: item
        }
        if (decoded.legacy || migrated != decoded.items) write(migrated)
        return migrated
    }

    private fun write(items: List<PromptPreset>) {
        val directory = requireNotNull(file.parentFile)
        check(directory.isDirectory || directory.mkdirs())
        val temporary = File.createTempFile("presets-", ".tmp", directory)
        try {
            check(temporary.setReadable(false, false) && temporary.setWritable(false, false))
            check(temporary.setReadable(true, true) && temporary.setWritable(true, true))
            temporary.outputStream().use { stream ->
                val output = DataOutputStream(stream.buffered())
                PresetCodec.write(output, items)
                output.flush()
                require(stream.channel.size() <= MAX_PRESET_BYTES)
                stream.fd.sync()
            }
            Files.move(
                temporary.toPath(), file.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            Files.deleteIfExists(temporary.toPath())
        }
    }
}

private const val MAX_PRESET_BYTES = 512_000

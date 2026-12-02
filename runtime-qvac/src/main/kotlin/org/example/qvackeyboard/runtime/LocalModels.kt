package org.example.qvackeyboard.runtime

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.example.qvackeyboard.core.*
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID

internal enum class SpeechAudioEncoding { PCM16, FLOAT32 }

/** A language preference and native routing argument are separate. Several
 * models infer the language themselves; the EU adapters only accept en/other. */
internal enum class SpeechLanguageRouting {
    EXACT, AUTOMATIC, ENGLISH_OR_OTHER;

    fun nativeArgument(language: String): String? = when (this) {
        EXACT -> language
        AUTOMATIC -> null
        ENGLISH_OR_OTHER -> when (language) {
            "auto", "en" -> language
            else -> "other"
        }
    }
}

/** Trusted application catalog, never a manifest supplied beside arbitrary user weights. */
internal data class ApprovedSpeechModel(
    override val id: ModelId, override val name: String,
    val artifact: ModelArtifact, val binding: QvacModelBinding,
    val languages: Set<String>, val threads: Int,
    override val description: String = "",
    val encoding: SpeechAudioEncoding = SpeechAudioEncoding.FLOAT32,
    val languageRouting: SpeechLanguageRouting = SpeechLanguageRouting.EXACT,
    override val license: LocalModelLicense? = null,
) : ApprovedModel {
    override val artifacts get() = listOf(artifact)
    override val importArtifact get() = artifact
}

/** Atomic digest-addressed storage. Construction only remembers the private location: unavailable
 * storage must leave catalogs and the keyboard usable, rather than crash their composition. */
internal class LocalModelStore(private val directory: File, private val reserveBytes: Long = 512L * 1024 * 1024,
    private val importCleanupMillis: Long = 2_000) {
    private val lock = Mutex()
    private val invalid = ConcurrentHashMap.newKeySet<ModelArtifact>()
    private val checks = ConcurrentHashMap<ModelArtifact, CompletableDeferred<File?>>()
    private var initialized = false
    private val importing = java.util.concurrent.atomic.AtomicReference<OwnedModelImport?>(null)

    private fun initialize() {
        if (initialized) return
        check(directory.isDirectory || directory.mkdirs())
        checkNotNull(directory.listFiles()).filter { it.name.startsWith("import-") }.forEach { check(it.delete()) }
        initialized = true
    }

    /** Inventory cannot call a provider or start a worker. A failed initialization remains retryable. */
    private suspend fun <T> access(block: () -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { runtimeStep(FailureCode.STORAGE_FAILED) { initialize(); block() } }
    }

    suspend fun storedBytes(): Long = access {
        checkNotNull(directory.listFiles()).filter { it.isFile }.sumOf { it.length() }
    }
    private fun target(model: ModelArtifact): File {
        ModelArtifact.requireIdentity(model.bytes, model.sha256, model.fileSuffix)
        return File(directory, "${model.sha256}${model.fileSuffix}")
    }

    /** SDK staging plus verified private copy must fit before any network request. */
    suspend fun canDownload(model: ModelArtifact): Boolean = access {
        model.bytes in 1..ModelArtifact.MAX_BYTES && directory.usableSpace >= model.bytes * 2 + reserveBytes
    }

    /** Only trusted local SDK staging and fixtures use this direct source. Document providers use
     * importOwned, whose separate resource owner can cancel blocked acquisition and reads. */
    suspend fun import(model: ModelArtifact, source: () -> InputStream): Outcome<Unit> = try {
        val context = currentCoroutineContext()
        access {
            if (importing.get() != null) return@access Outcome.Failed(FailureCode.RUNTIME_BUSY)
            target(model)
            if (directory.usableSpace < model.bytes + reserveBytes) return@access Outcome.Failed(FailureCode.INSUFFICIENT_STORAGE)
            source().use { input -> copyFile(model, input, { context.ensureActive() }, { write -> context.ensureActive(); write() }) }
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: RuntimeStepFailure) { Outcome.Failed(failure.code) }
    catch (_: Exception) { Outcome.Failed(FailureCode.STORAGE_FAILED) }

    /** Claim before opening the document. An uncooperative source remains the runtime's resource
     * after a bounded cleanup failure, so no second inference/import can overlap its writer. */
    suspend fun importOwned(model: ModelArtifact, source: org.example.qvackeyboard.workflows.ModelImportSource,
        claim: (RuntimeConnection) -> Unit): Outcome<Unit> {
        val operation = access {
            if (importing.get() != null) throw RuntimeStepFailure(FailureCode.RUNTIME_BUSY)
            target(model)
            if (directory.usableSpace < model.bytes + reserveBytes) throw RuntimeStepFailure(FailureCode.INSUFFICIENT_STORAGE)
            lateinit var owned: OwnedModelImport
            owned = OwnedModelImport(source, importCleanupMillis,
                { input, owner -> copyFile(model, input, owner::checkActive, owner::commit) },
                { importing.compareAndSet(owned, null) })
            claim(owned)
            importing.set(owned)
            owned
        }
        return operation.execute()
    }

    /** The sole writer owns its temporary file through close/delete, even after cancellation. */
    private fun copyFile(model: ModelArtifact, input: InputStream, checkActive: () -> Unit,
        publish: (() -> Unit) -> Unit): Outcome<Unit> {
        val temporary = File(directory, "import-${UUID.randomUUID()}")
        try {
            checkActive()
            val destination = target(model)
            check(temporary.createNewFile())
            privateFile(temporary)
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            temporary.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkActive()
                    val count = input.read(buffer)
                    checkActive()
                    if (count < 0) break
                    if (count == 0) return Outcome.Failed(FailureCode.MODEL_INVALID)
                    total += count
                    if (total > model.bytes) return Outcome.Failed(FailureCode.MODEL_INVALID)
                    digest.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                }
            }
            if (total != model.bytes || hex(digest.digest()) != model.sha256) return Outcome.Failed(FailureCode.MODEL_INVALID)
            publish {
                check(temporary.renameTo(destination))
                invalid.remove(model)
            }
            return Outcome.Success(Unit)
        } finally { if (temporary.exists()) check(temporary.delete()) }
    }

    private fun installedFile(model: ModelArtifact): File? =
        target(model).takeIf { it.isFile && it.length() == model.bytes }

    suspend fun isPresent(model: ModelArtifact): Boolean = access { model !in invalid && installedFile(model) != null }

    /** Overlapping checks share one digest. A later acquisition always verifies the current bytes. */
    suspend fun verifiedFile(model: ModelArtifact): File? {
        while (true) {
            currentCoroutineContext().ensureActive()
            val active = CompletableDeferred<File?>()
            val existing = checks.putIfAbsent(model, active)
            if (existing != null) {
                try { return existing.await() }
                catch (_: CancellationException) {
                    // A cancelled reader must not cancel another caller's acquisition.
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }
            try {
                val file = hashInstalledFile(model)
                active.complete(file)
                return file
            } catch (failure: Throwable) {
                checks.remove(model, active)
                active.completeExceptionally(failure)
                throw failure
            } finally { checks.remove(model, active) }
        }
    }

    private suspend fun hashInstalledFile(model: ModelArtifact): File? {
        val context = currentCoroutineContext()
        return access {
            val file = target(model)
            if (!file.exists()) return@access null
            fun reject(): Nothing {
                invalid.add(model)
                throw RuntimeStepFailure(FailureCode.MODEL_INVALID)
            }
            if (!file.isFile || file.length() != model.bytes) reject()
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    context.ensureActive()
                    val size = input.read(buffer)
                    if (size < 0) break
                    digest.update(buffer, 0, size)
                }
            }
            if (hex(digest.digest()) != model.sha256) reject()
            invalid.remove(model)
            file
        }
    }
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun privateFile(file: File) {
        check(file.setReadable(false, false) && file.setWritable(false, false))
        check(file.setReadable(true, true) && file.setWritable(true, true))
    }
}

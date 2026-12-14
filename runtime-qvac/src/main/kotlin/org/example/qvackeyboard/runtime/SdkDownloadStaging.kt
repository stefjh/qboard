package org.example.qvackeyboard.runtime

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.example.qvackeyboard.core.FailureCode

internal fun interface DownloadStagingRecovery {
    suspend fun prepare(hasFullDownloadSpace: suspend () -> Boolean, stopWorker: suspend () -> Unit): Boolean
}

/** The SDK's temporary file layout, separate from digest-addressed installed models. */
internal class SdkDownloadStaging(private val directory: File, artifacts: List<ModelArtifact>) :
    DownloadStagingRecovery {
    private val catalog = artifacts.distinct()

    private fun marker() = directory.resolve(".qboard-download-active").toPath().also {
        require(!Files.isSymbolicLink(directory.toPath()) && !Files.isSymbolicLink(it))
    }

    private fun paths(artifacts: Collection<ModelArtifact>) =
        artifacts.flatMap { SdkModelCache.stagingFiles(directory, it) }.distinct()

    /** Persist intent before the first download request can start writing. */
    fun begin() {
        val marker = marker()
        if (!Files.exists(marker, NOFOLLOW_LINKS)) Files.createFile(marker)
        else check(Files.isRegularFile(marker, NOFOLLOW_LINKS))
    }

    /** The caller must have confirmed worker termination. Remove the marker last. */
    fun discard(artifacts: Collection<ModelArtifact>) {
        val marker = marker()
        paths(artifacts).forEach {
            val path = it.toPath()
            if (Files.exists(path, NOFOLLOW_LINKS)) {
                check(Files.isRegularFile(path, NOFOLLOW_LINKS))
                Files.delete(path)
            }
        }
        Files.deleteIfExists(marker)
    }

    override suspend fun prepare(hasFullDownloadSpace: suspend () -> Boolean,
        stopWorker: suspend () -> Unit): Boolean = withContext(Dispatchers.IO) {
        val interrupted = runtimeStep(FailureCode.STORAGE_FAILED) {
            Files.exists(marker(), NOFOLLOW_LINKS) ||
                paths(catalog).any { Files.exists(it.toPath(), NOFOLLOW_LINKS) }
        }
        if (!interrupted) return@withContext hasFullDownloadSpace()

        // An earlier client can die before its worker. Fence that writer before
        // evaluating or opening the SDK cache again.
        stopWorker()
        // The SDK validates and resumes the partial. Keep enough headroom for
        // its full-download fallback as well as QBoard's verified private copy.
        if (hasFullDownloadSpace()) return@withContext true

        // Compute paths again after shutdown: the old worker may have finished
        // its download and published a new hard link in the meantime.
        runtimeStep(FailureCode.STORAGE_FAILED) { discard(catalog) }
        hasFullDownloadSpace()
    }
}

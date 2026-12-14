package org.example.qvackeyboard.runtime

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SdkDownloadStagingTest {
    @get:Rule val folder = TemporaryFolder()

    private val artifact = ModelArtifact(1, "a".repeat(64),
        "https://huggingface.co/example/model/resolve/${"b".repeat(40)}/weights.gguf", ".gguf")

    @Test
    fun lowSpaceRecoversStagingOnlyAfterVerifiedShutdownAndPreservesInstalledWeights() = runBlocking {
        val cache = folder.newFolder("staging")
        val unrelated = cache.resolve("unrelated").apply { writeText("keep") }
        val installed = folder.newFile("installed.gguf").apply { writeText("keep") }
        val (appLink, partial, target) = SdkModelCache.stagingFiles(cache, artifact)
        appLink.parentFile.mkdirs()
        target.writeText("interrupted")
        partial.writeText("partial")
        Files.createLink(appLink.toPath(), target.toPath())
        val recovery = SdkDownloadStaging(cache, listOf(artifact))
        val failed = runCatching { recovery.prepare({ error("Too early") }) { error("Unconfirmed termination") } }
        check(failed.isFailure && target.exists() && appLink.exists() && partial.exists())
        var stopped = false
        val hasSpace = recovery.prepare({
            check(stopped)
            !target.exists()
        }) { stopped = true }
        check(hasSpace && !target.exists() && !appLink.exists() && !partial.exists())
        check(installed.readText() == "keep" && unrelated.readText() == "keep")
        check(recovery.prepare({ true }) { error("Empty staging needs no worker") })
    }

    @Test
    fun sufficientSpacePreservesPartialForSdkResume() = runBlocking {
        val cache = folder.newFolder("staging")
        val staging = SdkDownloadStaging(cache, listOf(artifact))
        val partial = SdkModelCache.partial(SdkModelCache.file(cache, artifact))
        partial.writeText("already downloaded")
        staging.begin()
        var stopped = false
        check(staging.prepare({ check(stopped); true }) { stopped = true })
        check(partial.readText() == "already downloaded")
    }

    @Test
    fun markerFencesWriterEvenBeforeAnyStagingFileAppears() = runBlocking {
        val cache = folder.newFolder("staging")
        val staging = SdkDownloadStaging(cache, listOf(artifact))
        val target = SdkModelCache.file(cache, artifact)
        staging.begin()
        check(staging.prepare({ !target.exists() }) { target.writeText("finished while stopping") })
        check(!target.exists())
        check(!staging.prepare({ false }) { error("Successful recovery clears the marker") })
    }
}

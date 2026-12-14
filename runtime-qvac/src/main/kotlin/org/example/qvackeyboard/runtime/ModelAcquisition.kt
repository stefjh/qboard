package org.example.qvackeyboard.runtime

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest

/** Pinned SDK cache layout for two curated single-file sources. Registry names
 * hash the registry path; HTTP cache names hash the entire URL. The response
 * names a source, never a trusted filesystem path. */
internal object SdkModelCache {
    const val APP_NAME = "qboard"
    private val huggingFacePath = Regex("/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/resolve/[a-f0-9]{40}/[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*")
    private val registryPath = Regex("/qvac_models_compiled/ggml/[A-Za-z0-9_-]+/[0-9]{4}-[0-9]{2}-[0-9]{2}/[A-Za-z0-9_.-]+\\.gguf")

    private data class Source(val sdkReference: String, val cacheKey: String, val filename: String)

    private fun parse(source: String): Source {
        val uri = URI.create(source)
        require(uri.rawAuthority == uri.host && uri.rawQuery == null && uri.rawFragment == null)
        val path = requireNotNull(uri.path)
        require(uri.rawPath == path && path.split('/').none { it == "." || it == ".." })
        val filename = path.substringAfterLast('/')
        return when {
            uri.scheme == "https" && uri.host == "huggingface.co" && huggingFacePath.matches(path) ->
                Source("registry://hf$path", source, filename)
            uri.scheme == "registry" && uri.host == "s3" && registryPath.matches(path) ->
                Source(source, path.removePrefix("/"), filename)
            else -> throw IllegalArgumentException("Unapproved model source")
        }
    }

    fun sdkReference(source: String): String = parse(source).sdkReference

    fun file(directory: File, model: ModelArtifact): File {
        val source = parse(model.source)
        val hash = MessageDigest.getInstance("SHA-256").digest(source.cacheKey.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(16)
        return privateFile(directory, "${hash}_${source.filename}")
    }

    fun partial(file: File): File = privateFile(requireNotNull(file.parentFile), "${file.name}.part")

    /** QVAC 0.26 hard-links downloads under the app name in a custom cache. */
    fun stagingFiles(directory: File, model: ModelArtifact): List<File> {
        val target = file(directory, model)
        val apps = privateFile(directory, ".apps")
        val app = privateFile(apps, APP_NAME)
        val models = privateFile(app, "models")
        return listOf(privateFile(models, target.name), partial(target), target)
    }

    private fun privateFile(directory: File, filename: String) = File(directory, filename).also {
        require(!Files.isSymbolicLink(it.toPath()))
        require(it.canonicalFile.parentFile == directory.canonicalFile)
    }
}

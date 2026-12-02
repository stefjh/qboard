package org.example.qvackeyboard.core

/** Public catalog metadata. The engine owns file identities, sources and configuration. */
data class LocalModelDescriptor(
    val id: ModelId,
    val name: String,
    val capability: Capability,
    val bytes: Long,
    val description: String = "",
    val languages: Set<String> = emptySet(),
    val importOption: LocalModelImport? = null,
    val license: LocalModelLicense? = null,
)

/** Public model-card provenance, not an artifact download or execution route. */
data class LocalModelLicense(val identifier: String, val source: String) {
    init {
        require(identifier.matches(Regex("[A-Za-z0-9][A-Za-z0-9.+-]{0,63}")))
        require(source.length <= 2048 && source.none(Char::isISOControl))
        val uri = try { java.net.URI(source) }
        catch (_: java.net.URISyntaxException) { throw IllegalArgumentException("Invalid model license source") }
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null)
    }
}

/** Optional display hint, never an input to artifact verification. */
data class LocalModelImport(val suggestedFileName: String? = null)

/** A completed transfer still needs an integrity check before the model is installed. */
sealed interface ModelDownloadStatus {
    data object CheckingLocalFiles : ModelDownloadStatus
    data class Verifying(val fileNumber: Int, val fileCount: Int) : ModelDownloadStatus {
        init { require(fileNumber in 1..fileCount) }
    }
}

data class DownloadProgress(val bytes: Long, val total: Long) : ModelDownloadStatus {
    init { require(total > 0 && bytes in 0..total) }
    val percent: Int get() = (bytes * 100 / total).toInt()
}

enum class LocalRuntimeState { IDLE, LOADING, PROCESSING, UNLOADING, BLOCKED }
enum class InferencePhase { LOADING, RUNNING }

/** UI metadata, never a model handle or execution authority. */
data class InferenceActivity(val capability: Capability, val phase: InferencePhase, val modelName: String)

package org.example.qvackeyboard.runtime

import kotlinx.coroutines.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.LocalModelManagement
import org.example.qvackeyboard.workflows.ModelImportSource
import org.example.qvackeyboard.workflows.ModelInstallation

/** Catalog and verified-file acquisition, with the same admission gate as inference.
 * Querying inventory never acquires a worker; writes cannot replace active weights. */
internal class LocalModelRepository(
    speech: List<ApprovedSpeechModel>,
    text: List<ApprovedTextModel>,
    translation: List<ApprovedTranslationModel>,
    private val store: LocalModelStore,
    private val runtime: LocalRuntimeSession,
    private val qualification: ModelQualification,
    private val staging: DownloadStagingRecovery,
) : LocalModelManagement {
    init { require(speech.isNotEmpty() && speech.map { it.id }.distinct().size == speech.size) }
    private val definitions = (speech + text + translation).associateBy { it.id }.also {
        require(it.size == speech.size + text.size + translation.size)
        require(it.values.all { model -> model.artifacts.isNotEmpty() })
    }
    private val descriptors = mapOf(
        Capability.TRANSCRIPTION to speech.map { it.descriptor(Capability.TRANSCRIPTION, it.languages) },
        Capability.TEXT_GENERATION to text.map { it.descriptor(Capability.TEXT_GENERATION) },
        Capability.TRANSLATION to translation.map { it.descriptor(Capability.TRANSLATION, it.languages) },
    )

    override fun catalog(capability: Capability) = descriptors.getValue(capability)

    private suspend fun verifyPart(part: ModelArtifact): ModelInstallation = try {
        if (store.verifiedFile(part) == null) ModelInstallation.MISSING else ModelInstallation.VERIFIED
    } catch (failure: RuntimeStepFailure) {
        if (failure.code != FailureCode.MODEL_INVALID) throw failure
        ModelInstallation.INTEGRITY_MISMATCH
    }

    override suspend fun verification(id: ModelId): ModelInstallation {
        val model = definitions[id] ?: return ModelInstallation.MISSING
        if (qualification.check(model) is Outcome.Failed) return ModelInstallation.INCOMPATIBLE
        var status = ModelInstallation.VERIFIED
        for (part in model.artifacts) {
            val verified = verifyPart(part)
            if (verified == ModelInstallation.INTEGRITY_MISMATCH) return verified
            if (verified == ModelInstallation.MISSING) status = verified
        }
        return status
    }

    override suspend fun isPresent(id: ModelId): Boolean =
        definitions[id]?.let { model ->
            model.artifacts.all { store.isPresent(it) } && qualification.check(model) is Outcome.Success
        } ?: false

    override suspend fun storedBytes(): Long = store.storedBytes()

    private fun ApprovedModel.descriptor(capability: Capability, languages: Set<String> = emptySet()) =
        LocalModelDescriptor(id, name, capability, bytes, description, languages.toSet(),
            importArtifact?.let { LocalModelImport(it.source.substringAfterLast('/').ifBlank { null }) }, license)

    private fun qualifiedModel(id: ModelId): ApprovedModel {
        val model = definitions[id] ?: throw RuntimeStepFailure(FailureCode.MODEL_MISSING)
        val qualified = qualification.check(model)
        if (qualified is Outcome.Failed) throw RuntimeStepFailure(qualified.code)
        return model
    }

    /** Explicit foreground acquisition shares admission/cleanup with inference; never downloads on Record. */
    override suspend fun download(id: ModelId, progress: (ModelDownloadStatus) -> Unit): Outcome<Unit> = runtime.execute { lease ->
        lease.processing()
        val model = qualifiedModel(id)
        val parts = model.artifacts
        val total = parts.sumOf { it.bytes }
        var done = 0L
        var recoveredStaging = false
        for ((index, part) in parts.withIndex()) {
            progress(ModelDownloadStatus.CheckingLocalFiles)
            if (verifyPart(part) != ModelInstallation.VERIFIED) {
                val hasSpace = if (!recoveredStaging) {
                    staging.prepare(hasFullDownloadSpace = { store.canDownload(part) }) {
                        lease.connection()
                        lease.stopConnection()
                    }.also {
                        lease.processing()
                        recoveredStaging = true
                    }
                } else store.canDownload(part)
                if (!hasSpace) return@execute Outcome.Failed(FailureCode.INSUFFICIENT_STORAGE)
                progress(DownloadProgress(done, total))
                val connection = lease.connection()
                val downloaded = withTimeout(30 * 60_000L) { connection.download(part) {
                    progress(DownloadProgress(done + it.bytes, total))
                } }
                currentCoroutineContext().ensureActive()
                progress(ModelDownloadStatus.Verifying(index + 1, parts.size))
                val saved = store.import(part) { downloaded.inputStream() }
                if (saved is Outcome.Failed) return@execute saved
            }
            done += part.bytes
        }
        Outcome.Success(Unit)
    }

    /** Imports use the same admission gate; no file replacement during model inference. */
    override suspend fun import(id: ModelId, source: ModelImportSource): Outcome<Unit> = runtime.execute { lease ->
        lease.processing()
        val model = qualifiedModel(id)
        val artifact = model.importArtifact ?: return@execute Outcome.Failed(FailureCode.UNSUPPORTED_CAPABILITY)
        store.importOwned(artifact, source, lease::claim)
    }
}

package org.example.qvackeyboard.runtime

import io.tether.qvac.sdk.generated.Models
import org.example.qvackeyboard.core.FailureCode
import org.example.qvackeyboard.core.Outcome

/** Match the requested model against the exact pinned SDK before worker acquisition.
 * The SDK-wide host test qualifies the full curated catalog without crashing Settings
 * at runtime because an unrelated upstream entry changed. */
internal object SdkModelQualification : ModelQualification {
    override fun check(model: ApprovedModel): Outcome<Unit> {
        return try {
            val (artifact, binding) = when (model) {
                is ApprovedSpeechModel -> model.artifact to model.binding
                is ApprovedTextModel -> model.artifact to model.binding
                // Translation has a separate pinned four-artifact catalog and wire contract.
                is ApprovedTranslationModel -> return Outcome.Success(Unit)
                else -> return Outcome.Failed(FailureCode.SDK_CONFIGURATION_FAILED)
            }
            val speechEngine = (model as? ApprovedSpeechModel)?.let(SdkSpeechEngine::of)
            if (model is ApprovedSpeechModel && model.encoding != speechEngine?.encoding) {
                return Outcome.Failed(FailureCode.SDK_CONFIGURATION_FAILED)
            }
            val source = SdkModelCache.sdkReference(artifact.source)
            val qualified = if (binding.catalogName == null) {
                // Curated GGUF checkpoints load by path. The model store verifies their bytes.
                speechEngine == SdkSpeechEngine.PARAKEET && artifact.fileSuffix == ".gguf" &&
                    source.startsWith("registry://hf/")
            } else {
                val upstream = Models.all.singleOrNull { it.name == binding.catalogName }
                upstream != null && upstream.expectedSize == artifact.bytes &&
                    upstream.sha256Checksum == artifact.sha256 && upstream.engine == binding.engine &&
                    upstream.src == source
            }
            if (qualified) Outcome.Success(Unit) else Outcome.Failed(FailureCode.SDK_CONFIGURATION_FAILED)
        } catch (_: Exception) { Outcome.Failed(FailureCode.SDK_CONFIGURATION_FAILED) }
    }
}

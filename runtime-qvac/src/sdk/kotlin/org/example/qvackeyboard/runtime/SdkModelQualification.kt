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
            val upstream = Models.all.singleOrNull { it.name == binding.catalogName }
            val qualified = upstream != null && upstream.expectedSize == artifact.bytes &&
                upstream.sha256Checksum == artifact.sha256 && upstream.engine == binding.engine &&
                upstream.src == SdkModelCache.sdkReference(artifact.source) &&
                (model !is ApprovedSpeechModel || model.encoding == SdkSpeechEngine.of(model).encoding)
            if (qualified) Outcome.Success(Unit) else Outcome.Failed(FailureCode.SDK_CONFIGURATION_FAILED)
        } catch (_: Exception) { Outcome.Failed(FailureCode.SDK_CONFIGURATION_FAILED) }
    }
}

package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.LocalModelDescriptor
import org.example.qvackeyboard.core.ModelSelection

data class DeviceHardware(
    val supportsArm64: Boolean,
    val lowRam: Boolean,
    val memoryBytes: Long?,
    val processor: String?,
)

fun interface DeviceHardwareSource {
    fun read(): DeviceHardware
}

enum class CompactSpeechReason { LIMITED_MEMORY, PROCESSOR_PROFILE }

data class CompactSpeechAdvice(val model: LocalModelDescriptor, val reason: CompactSpeechReason)

object SetupRecommendationPolicy {
    private const val COMPACT_SPEECH_ID = "transcribepsy2-250m-eu-sub-q4"
    private const val BUDGET_MEMORY_LIMIT = 4_500_000_000L
    fun suggestCompactSpeech(
        hardware: DeviceHardware, voice: VoiceConfiguration, catalog: List<LocalModelDescriptor>,
        budgetProcessors: Set<String>, currentModel: LocalModelDescriptor, installation: ModelInstallation,
    ): CompactSpeechAdvice? {
        if (installation != ModelInstallation.MISSING || !hardware.supportsArm64 ||
            voice.policy != SpeechModelPolicy.GENERAL) return null
        val reason = when {
            hasConstrainedMemory(hardware) -> CompactSpeechReason.LIMITED_MEMORY
            hardware.processor?.trim()?.lowercase() in budgetProcessors -> CompactSpeechReason.PROCESSOR_PROFILE
            else -> return null
        }
        val model = compatibleCompact(voice, catalog)
            ?.takeIf { it.id != currentModel.id && it.bytes < currentModel.bytes } ?: return null
        return CompactSpeechAdvice(model, reason)
    }

    fun suggestCompactAfterPractice(
        voice: VoiceConfiguration, currentModel: LocalModelDescriptor, catalog: List<LocalModelDescriptor>,
        samples: List<DictationTiming>,
    ): LocalModelDescriptor? {
        val recent = samples.takeLast(3)
        if (recent.size < 3 || recent.any {
                it.model != ModelSelection.Selected(currentModel.id) || it.language != voice.language ||
                    it.audioMillis < 2_000 || it.stopToInsertionMillis <= it.audioMillis
            }
        ) return null
        return compatibleCompact(voice, catalog)?.takeIf { it.bytes < currentModel.bytes }
    }

    private fun compatibleCompact(voice: VoiceConfiguration, catalog: List<LocalModelDescriptor>) =
        catalog.singleOrNull {
            it.id.value == COMPACT_SPEECH_ID && SpeechModelRecommendation.supports(it, voice.language)
        }

    fun suggestDeferringWriting(hardware: DeviceHardware): Boolean =
        hardware.supportsArm64 && hasConstrainedMemory(hardware)

    private fun hasConstrainedMemory(hardware: DeviceHardware): Boolean =
        hardware.lowRam || hardware.memoryBytes?.let { it in 1..BUDGET_MEMORY_LIMIT } == true
}

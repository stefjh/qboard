package org.example.qvackeyboard.workflows

import org.example.qvackeyboard.core.*
import org.junit.Test

class SetupRecommendationPolicyTest {
    private val language = LanguagePreference.Explicit("es")
    private val voice = VoiceConfiguration(language, SpeechModelPolicy.GENERAL)
    private val compact = LocalModelDescriptor(
        ModelId("transcribepsy2-250m-eu-sub-q4"), "Compact", Capability.TRANSCRIPTION, 188_000_000L,
        languages = setOf("es"),
    )
    private val current = compact.copy(id = ModelId("large"), bytes = 430_000_000L)
    private val budgetPhone = DeviceHardware(true, false, 8_000_000_000L, "Helio G85")

    private fun hardwareAdvice(
        hardware: DeviceHardware = budgetPhone,
        config: VoiceConfiguration = voice,
        installation: ModelInstallation = ModelInstallation.MISSING,
    ) = SetupRecommendationPolicy.suggestCompactSpeech(
        hardware, config, listOf(compact), setOf("helio g85"), current, installation,
    )

    @Test
    fun hardwareOffersAreTypedAndOnlyForCompatibleMissingModels() {
        check(hardwareAdvice()?.reason == CompactSpeechReason.PROCESSOR_PROFILE)
        check(hardwareAdvice(budgetPhone.copy(lowRam = true))?.reason == CompactSpeechReason.LIMITED_MEMORY)
        check(hardwareAdvice(budgetPhone.copy(processor = null)) == null)
        check(hardwareAdvice(budgetPhone.copy(supportsArm64 = false)) == null)
        check(hardwareAdvice(config = voice.copy(policy = SpeechModelPolicy.MANUAL)) == null)
        check(hardwareAdvice(config = voice.copy(language = LanguagePreference.Explicit("ja"))) == null)
        for (status in ModelInstallation.entries - ModelInstallation.MISSING) {
            check(hardwareAdvice(installation = status) == null)
        }
    }

    @Test
    fun practiceRequiresThreeSlowAcknowledgedSamplesForTheSameModelAndLanguage() {
        fun timing(index: Int, delay: Long = 3_100) = DictationTiming(
            OperationId("sample-$index"), ModelSelection.Selected(current.id), language, 3_000, delay,
        )
        fun offer(samples: List<DictationTiming>) =
            SetupRecommendationPolicy.suggestCompactAfterPractice(voice, current, listOf(compact), samples)

        val slow = List(3) { timing(it) }
        check(offer(slow) == compact)
        check(offer(slow.drop(1)) == null)
        check(offer(slow + timing(3, 500)) == null)
        check(offer(slow + timing(3).copy(language = LanguagePreference.Explicit("de"))) == null)
        check(offer(slow + timing(3).copy(model = ModelSelection.Selected(compact.id))) == null)
    }
}

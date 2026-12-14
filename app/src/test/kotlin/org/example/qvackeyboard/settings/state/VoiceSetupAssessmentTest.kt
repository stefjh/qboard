package org.example.qvackeyboard.settings.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.example.qvackeyboard.keyboard.ReadinessIssue
import org.junit.Test

class VoiceSetupAssessmentTest {
    @Test
    fun failedDeviceAdvicePreservesRequiredSpeechState() = runBlocking {
        val ready = VoiceSetupAssessment(issue = null)
        val missing = VoiceSetupAssessment(issue = ReadinessIssue(123))
        check(ready.withDeviceAdvice { error("Unavailable") } == ready)
        check(missing.withDeviceAdvice { error("Unavailable") } == missing)
        val advised = missing.withDeviceAdvice { VoiceSetupDeviceAdvice(deferWriting = true) }
        check(advised.issue == missing.issue && advised.device.deferWriting)
    }

    @Test
    fun cancellationIsNotConvertedToMissingAdvice() = runBlocking {
        val cancelled = CancellationException("Abandoned page")
        val result = runCatching { VoiceSetupAssessment(issue = null).withDeviceAdvice { throw cancelled } }
        check(result.exceptionOrNull() === cancelled)
    }
}

package org.example.qvackeyboard.runtime

import kotlinx.coroutines.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.RecordedAudioReader
import org.example.qvackeyboard.workflows.SpeechRecognizer

/** Speech-specific preparation, encoding and recognition; worker ownership is shared. */
internal class LocalSpeechRecognizer(
    private val catalog: List<ApprovedSpeechModel>,
    private val models: LocalModelStore,
    private val audio: RecordedAudioReader,
    private val runtime: LocalRuntimeSession,
    private val qualification: ModelQualification,
) : SpeechRecognizer {
    override suspend fun transcribe(request: TranscriptionRequest): Outcome<PrivateText> = runtime.execute(speech = true) { lease ->
        val model = when (val selection = request.model) {
            ModelSelection.Recommended -> catalog.first()
            is ModelSelection.Selected -> catalog.singleOrNull { it.id == selection.model }
                ?: return@execute Outcome.Failed(FailureCode.MODEL_MISSING)
        }
        val qualified = qualification.check(model)
        if (qualified is Outcome.Failed) return@execute qualified
        val language = (request.language as? LanguagePreference.Explicit)?.languageTag?.takeIf { it in model.languages }
            ?: return@execute Outcome.Failed(FailureCode.LANGUAGE_UNSUPPORTED)
        val file = runtime.measure(RuntimeStage.SPEECH_VERIFY_STARTED, RuntimeStage.SPEECH_VERIFY_READY,
            RuntimeStage.SPEECH_VERIFY_FAILED) { models.verifiedFile(model.artifact) }
            ?: return@execute Outcome.Failed(FailureCode.MODEL_MISSING)
        val pcm = when (val bytes = audio.read(request.audio)) {
            is Outcome.Failed -> return@execute bytes
            is Outcome.Success -> bytes.value
        }
        val payload = try { PcmFloatAudio.encode(pcm, request.audio.format, model.encoding) } finally { pcm.fill(0) }
        try {
            val key = SpeechLoadKey(model, model.languageRouting.nativeArgument(language))
            val (connection, id) = lease.speech(key, onReuse = { runtime.trace(RuntimeStage.SPEECH_REUSED) }, open = { connect ->
                runtime.activity(Capability.TRANSCRIPTION, InferencePhase.LOADING, model.name)
                runtime.measure(RuntimeStage.SPEECH_WORKER_STARTED, RuntimeStage.SPEECH_WORKER_READY,
                    RuntimeStage.SPEECH_WORKER_FAILED, connect)
            }) { worker ->
                runtime.stage(RuntimeStage.SPEECH_LOAD_STARTED, RuntimeStage.SPEECH_LOAD_READY,
                    RuntimeStage.SPEECH_LOAD_FAILED, request.limits.loadTimeoutMillis, FailureCode.DEADLINE_EXCEEDED) {
                    worker.load(file, model, language)
                }
            }
            currentCoroutineContext().ensureActive()
            lease.processing()
            runtime.activity(Capability.TRANSCRIPTION, InferencePhase.RUNNING, model.name)
            val text = runtime.measure(RuntimeStage.SPEECH_INFERENCE_STARTED, RuntimeStage.SPEECH_INFERENCE_READY,
                RuntimeStage.SPEECH_INFERENCE_FAILED) { connection.transcribe(id, payload) }
            currentCoroutineContext().ensureActive()
            if (text.value.isBlank()) return@execute Outcome.Failed(FailureCode.INVALID_OUTPUT)
            Outcome.Success(text)
        } finally { payload.fill(0) }
    }
}

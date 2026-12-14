package org.example.qvackeyboard.runtime

import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

/** Composition only. Capability implementations share one admission and cleanup owner. */
internal class LocalInferenceRuntime private constructor(private val parts: LocalRuntimeParts) :
    SpeechRecognizer by parts.speech,
    TextGenerator by parts.text,
    TextTranslator by parts.translation,
    LocalModelManagement by parts.models,
    LocalRuntimeControl by parts.runtime {
    fun evictWarmSpeech(reason: SpeechEviction) = parts.runtime.evictWarmSpeech(reason)

    constructor(
        catalog: List<ApprovedSpeechModel>,
        models: LocalModelStore,
        audio: RecordedAudioReader,
        factory: LocalConnectionFactory,
        textCatalog: List<ApprovedTextModel> = emptyList(),
        diagnostics: RuntimeDiagnostics = RuntimeDiagnostics { _, _ -> },
        translationCatalog: List<ApprovedTranslationModel> = emptyList(),
        qualification: ModelQualification,
        keepAlive: SpeechKeepAlive? = null,
        staging: DownloadStagingRecovery = DownloadStagingRecovery { hasSpace, _ -> hasSpace() },
    ) : this(LocalRuntimeParts(catalog, models, audio, factory, textCatalog, diagnostics, translationCatalog, qualification, keepAlive, staging))
}

/** Construct shared resources once before Kotlin delegates publish the narrow ports. */
private class LocalRuntimeParts(
    speechCatalog: List<ApprovedSpeechModel>,
    store: LocalModelStore,
    audio: RecordedAudioReader,
    factory: LocalConnectionFactory,
    textCatalog: List<ApprovedTextModel>,
    diagnostics: RuntimeDiagnostics,
    translationCatalog: List<ApprovedTranslationModel>,
    qualification: ModelQualification,
    keepAlive: SpeechKeepAlive?,
    staging: DownloadStagingRecovery,
) {
    val runtime = LocalRuntimeSession(factory, diagnostics, keepAlive)
    val models = LocalModelRepository(speechCatalog, textCatalog, translationCatalog, store, runtime, qualification, staging)
    val speech = LocalSpeechRecognizer(speechCatalog, store, audio, runtime, qualification)
    val text = LocalTextGenerator(textCatalog, store, runtime, qualification)
    val translation = LocalTextTranslator(translationCatalog, store, runtime)
}

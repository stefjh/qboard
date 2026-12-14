package org.example.qvackeyboard.runtime

import org.example.qvackeyboard.workflows.RecordedAudioReader

/** Qualify each requested model before Android resources or a native worker are acquired.
 * Keeping assembly independent of Context makes the actual SDK admission wiring host-testable. */
internal fun assemblePinnedRuntime(store: LocalModelStore, catalogs: QvacCatalogs,
    audio: RecordedAudioReader, factory: LocalConnectionFactory,
    diagnostics: RuntimeDiagnostics = RuntimeDiagnostics { _, _ -> },
    keepAlive: SpeechKeepAlive? = null,
    staging: DownloadStagingRecovery = DownloadStagingRecovery { hasSpace, _ -> hasSpace() }): LocalInferenceRuntime =
    LocalInferenceRuntime(catalogs.speech, store, audio, factory, catalogs.text, diagnostics,
        catalogs.translation, qualification = SdkModelQualification, keepAlive = keepAlive, staging = staging)

package org.example.qvackeyboard.runtime

/** Only allowlisted stage/timing metadata; no input, output, model paths or SDK errors. */
internal fun interface RuntimeDiagnostics { fun record(stage: RuntimeStage, elapsedMillis: Long) }
internal enum class RuntimeStage {
    TRANSLATION_LOAD_STARTED, TRANSLATION_LOAD_READY, TRANSLATION_LOAD_FAILED,
    TRANSLATION_STARTED, TRANSLATION_READY, TRANSLATION_FAILED,
    TEXT_LOAD_STARTED, TEXT_LOAD_READY, TEXT_LOAD_FAILED,
    TEXT_GENERATION_STARTED, TEXT_GENERATION_READY, TEXT_GENERATION_FAILED,
}

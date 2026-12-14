package org.example.qvackeyboard.runtime

import android.content.Context
import android.util.Base64
import io.tether.qvac.sdk.*
import io.tether.qvac.sdk.barekit.AndroidServiceTransport
import kotlinx.serialization.json.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import org.example.qvackeyboard.core.PrivateText
import org.example.qvackeyboard.core.FailureCode
import org.example.qvackeyboard.core.DownloadProgress
import org.example.qvackeyboard.workflows.RecordedAudioReader
import java.io.File
import java.util.UUID

/** SDK types, source catalog and engine wire formats never cross into workflows. */
internal fun createPinnedRuntime(context: Context, store: LocalModelStore, catalogs: QvacCatalogs,
    audio: RecordedAudioReader, keepAlive: SpeechKeepAlive?): LocalInferenceRuntime {
    val cache = File(context.noBackupFilesDir, "qvac-runtime")
    val artifacts = (catalogs.speech + catalogs.text + catalogs.translation).flatMap { it.artifacts }
    val stagingCache = SdkDownloadStaging(cache, artifacts)
    return assemblePinnedRuntime(store, catalogs, audio, LocalConnectionFactory { claim ->
        withContext(Dispatchers.IO) {
            val binding = SdkWorkerBinding(context)
            val transport = runtimeStep(FailureCode.WORKER_START_FAILED) {
                try { AndroidServiceTransport.connect(binding) }
                catch (failure: Exception) {
                    binding.detach()
                    throw failure
                }
            }
            val cleanup = SdkWorkerCleanup(context, binding, transport)
            claim(cleanup)
            val client = runtimeStep(FailureCode.WORKER_START_FAILED) { QvacClient(transport) }
            cleanup.closeTransport = client::close
            runtimeStep(FailureCode.WORKER_IDENTITY_UNAVAILABLE) { cleanup.pin() }
            runtimeStep(FailureCode.SDK_CONFIGURATION_FAILED) { check(cache.isDirectory || cache.mkdirs()) }
            // Existing SDK control message, confined to this version-pinned adapter.
            runtimeStep(FailureCode.SDK_CONFIGURATION_FAILED) {
                val initialized = client.call(buildJsonObject {
                    put("type", "__init_config")
                    put("config", buildJsonObject {
                        put("loggerLevel", "off")
                        put("loggerConsoleOutput", false)
                        put("cacheDirectory", cache.absolutePath)
                        put("appName", SdkModelCache.APP_NAME)
                        put("requireHttpChecksum", true)
                        put("requireSecureTransport", true)
                    })
                })
                check(initialized["success"]?.jsonPrimitive?.booleanOrNull == true)
            }
            SdkLocalInferenceConnection(client, cleanup, cache, stagingCache)
        }
    }, RuntimeDiagnostics { stage, elapsed ->
        android.util.Log.i("QvacRuntime", "${stage.name} elapsed_ms=$elapsed")
    }, keepAlive, stagingCache)
}

/** Local detach and process exit precede SDK client disposal. */
private class SdkWorkerCleanup(private val context: Context, binding: SdkWorkerBinding,
    transport: AndroidServiceTransport) : RuntimeConnection {
    var closeTransport: suspend () -> Unit = transport::close
    private var termination: PrivateWorkerTermination? = null
    private val shutdown = WorkerShutdown(binding::detach) { checkNotNull(termination).stopAndConfirm() }

    fun pin() {
        if (termination == null) termination = PrivateWorkerTermination.attach(context)
    }

    override fun isAlive(): Boolean = termination?.isAlive() == true

    override suspend fun shutdown(): Unit = withContext(Dispatchers.IO) {
        // Pin before dropping the binding, so a failed lookup cannot be mistaken for an exit.
        try { pin() } catch (_: Exception) { }
        shutdown.stop {
            // The Binder endpoint is gone. Client disposal only affects this local client.
            try { closeTransport() }
            catch (_: Exception) { android.util.Log.w("QvacRuntime", "CLIENT_DISPOSAL_FAILED_AFTER_EXIT") }
        }
    }
}

private class SdkLocalInferenceConnection(
    private val client: QvacClient,
    private val worker: SdkWorkerCleanup,
    private val cache: File,
    private val stagingCache: SdkDownloadStaging,
) : LocalInferenceConnection {
    private val staging = mutableSetOf<ModelArtifact>()

    override fun isAlive(): Boolean = worker.isAlive()

    override suspend fun download(model: ModelArtifact, progress: (DownloadProgress) -> Unit): File {
        runtimeStep(FailureCode.MODEL_SOURCE_REJECTED) { SdkModelCache.stagingFiles(cache, model) }
        staging.add(model)
        withContext(Dispatchers.IO) { runtimeStep(FailureCode.STORAGE_FAILED) { stagingCache.begin() } }
        val request = UUID.randomUUID().toString()
        var complete = false
        try {
            // Explicitly user-started, always using the exact catalog source.
            runtimeStep(FailureCode.DOWNLOAD_FAILED) {
                client.models.downloadWithProgress(model.source, requestId = request, seed = false).collect { event ->
                    when (event) {
                        is QvacProgressEvent.Progress -> {
                            val value = event.value.downloaded
                            if (!value.isFinite() || value < 0 || value > model.bytes.toDouble()) {
                                throw RuntimeStepFailure(FailureCode.DOWNLOAD_PROTOCOL_FAILED)
                            }
                            progress(DownloadProgress(value.toLong(), model.bytes))
                        }
                        is QvacProgressEvent.Result -> {
                            if (!event.value.success) throw RuntimeStepFailure(FailureCode.DOWNLOAD_FAILED)
                            if (event.value.assetId != model.source) throw RuntimeStepFailure(FailureCode.DOWNLOAD_PROTOCOL_FAILED)
                            complete = true
                        }
                    }
                }
            }
            if (!complete) throw RuntimeStepFailure(FailureCode.DOWNLOAD_PROTOCOL_FAILED)
            val downloaded = runtimeStep(FailureCode.MODEL_SOURCE_REJECTED) { SdkModelCache.file(cache, model) }
            if (!downloaded.isFile) throw RuntimeStepFailure(FailureCode.DOWNLOAD_CACHE_MISSING)
            return downloaded
        } finally {
            // Cancellation must stop native IO too; shutdown then confirms process termination.
            if (!complete) withContext(NonCancellable) {
                try { withTimeout(2_000) { client.cancel(io.tether.qvac.sdk.generated.schema.CancelRequest.Request(
                        io.tether.qvac.sdk.generated.schema.CancelRequestRequest(requestId = request, clearCache = true))) } }
                catch (_: Exception) { android.util.Log.w("QvacRuntime", "DOWNLOAD_CANCEL_FORCE_STOP_REQUIRED") }
            }
        }
    }

    override suspend fun load(file: File, model: ApprovedSpeechModel, language: String): String {
        val engine = SdkSpeechEngine.of(model)
        val response = client.models.load(source = file.absolutePath, modelType = model.binding.engine,
            modelName = model.id.value, modelConfig = engine.config(model, language))
        check(response.success)
        return requireNotNull(response.modelId)
    }

    override suspend fun loadText(file: File, model: ApprovedTextModel): String = withContext(Dispatchers.IO) {
        val response = client.models.load(source = file.absolutePath, modelType = model.binding.engine,
            modelName = model.binding.catalogName, modelConfig = buildJsonObject {
                put("ctx_size", model.contextTokens)
                put("device", "cpu")
                put("gpu_layers", 0)
                put("threads", model.threads)
                put("reasoning_budget", 0)
                put("load_mode", "mmap")
                put("parallel", 1)
                put("verbosity", 0)
            })
        check(response.success)
        requireNotNull(response.modelId)
    }

    override suspend fun generate(modelId: String, request: org.example.qvackeyboard.core.GenerationRequest): GeneratedText = withContext(Dispatchers.IO) {
        coroutineScope {
            // Separate messages, no editor context, tools, attachments or previous turns.
            val run = client.completion.run(modelId, listOf(
                QvacMessage.system(request.instruction.value), QvacMessage.user(request.input.value)),
                options = QvacCompletionOptions(
                    stream = true, captureThinking = true, emitRawDeltas = false,
                    kvCache = QvacKvCache.Enabled(false),
                    generation = QvacGenerationOptions(predict = request.limits.maxOutputTokens.toLong(),
                        reasoningBudget = 0, temperature = request.temperature, topK = 20.0, topP = 0.8)))
            val started = android.os.SystemClock.elapsedRealtime()
            val contentPieces = java.util.concurrent.atomic.AtomicInteger()
            val thinkingPieces = java.util.concurrent.atomic.AtomicInteger()
            val firstPiece = java.util.concurrent.atomic.AtomicBoolean()
            val terminalCount = java.util.concurrent.atomic.AtomicInteger()
            val cleanTerminal = java.util.concurrent.atomic.AtomicBoolean()
            fun progress(marker: String) {
                // Counts are stream pieces, NOT tokenizer counts. No content is logged or previewed.
                android.util.Log.i("QvacRuntime", "$marker elapsed_ms=${android.os.SystemClock.elapsedRealtime() - started} content_pieces=${contentPieces.get()} thinking_pieces=${thinkingPieces.get()}")
            }
            val events = launch {
                run.events.collect { event ->
                    when (event) {
                        is QvacCompletionEvent.ContentDelta -> if (event.text.isNotEmpty()) contentPieces.incrementAndGet()
                        is QvacCompletionEvent.ThinkingDelta -> if (event.text.isNotEmpty()) thinkingPieces.incrementAndGet()
                        is QvacCompletionEvent.Done -> {
                            terminalCount.incrementAndGet()
                            cleanTerminal.set(event.error == null && (event.stopReason == null || event.stopReason == "eos"))
                        }
                        else -> Unit
                    }
                    if (contentPieces.get() + thinkingPieces.get() > 0 && firstPiece.compareAndSet(false, true)) progress("TEXT_FIRST_PIECE")
                }
            }
            val ticker = launch { while (isActive) { delay(5_000); progress("TEXT_PROGRESS") } }
            try {
                val final = run.final.await()
                events.join() // Drain metadata counters before the SDK closes its event channel.
                val reason = PinnedCompletionContract.stopReason(final.stopReason,
                    terminalCount.get() == 1 && cleanTerminal.get(), final.stats?.generatedTokens,
                    request.limits.maxOutputTokens)
                fun count(value: Double?): Int = if (value != null && value.isFinite() && value >= 0 && value <= Int.MAX_VALUE) value.toInt() else 0
                val nativeStats = final.stats
                // Numeric metadata only; final text, thinking and raw protocol stay private.
                android.util.Log.i("QvacRuntime", "TEXT_STATS elapsed_ms=${android.os.SystemClock.elapsedRealtime() - started} generated_tokens=${count(nativeStats?.generatedTokens)} stats_present=${if (nativeStats?.generatedTokens != null) 1 else 0} terminal_events=${terminalCount.get()} normalized_end=${if (reason == "eos") 1 else 0} backend_cpu=${if (nativeStats?.backendDevice == "cpu") 1 else 0} backend_gpu=${if (nativeStats?.backendDevice == "gpu") 1 else 0}")
                GeneratedText(org.example.qvackeyboard.core.PrivateText(final.text), reason,
                    final.toolCalls.size, final.stats?.generatedTokens)
            } finally {
                events.cancel()
                ticker.cancel()
                progress("TEXT_PROGRESS_FINAL")
                // Parent timeout/cancel must stop the native request, not merely discard its result.
                if (!currentCoroutineContext().isActive) withContext(NonCancellable) {
                    try { withTimeout(2_000) { run.cancel(clearCache = true) } }
                    catch (_: Exception) { android.util.Log.w("QvacRuntime", "GENERATION_CANCEL_FORCE_STOP_REQUIRED") }
                }
            }
        }
    }

    override suspend fun loadTranslation(model: File, vocab: File, stage: TranslationStage, limit: Int): String = withContext(Dispatchers.IO) {
        val native = EuroNanoProtocol.nativeDirection(stage)
        val response = client.models.load(source = model.absolutePath, modelType = "nmtcpp-translation",
            modelName = "TranslatePsy-EuroNano-BaseMemory", modelConfig = buildJsonObject {
                put("engine", "Bergamot"); put("from", native.source); put("to", native.target)
                put("srcVocabSrc", vocab.absolutePath); put("dstVocabSrc", vocab.absolutePath)
                put("maxlength", limit); put("beamsize", 4); put("normalize", 1)
            })
        check(response.success)
        requireNotNull(response.modelId)
    }

    override suspend fun translate(modelId: String, input: PrivateText, stage: TranslationStage): NativeTranslation = withContext(Dispatchers.IO) {
        val request = UUID.randomUUID().toString()
        val text = StringBuilder()
        var terminal = 0
        var tokens: Double? = null
        try {
            // Public SDK stream, pinned translate wire contract. Unlike its convenience
            // collector, retain and validate the terminal frame rather than accepting EOF.
            client.stream(buildJsonObject {
                put("type", "translate"); put("requestId", request); put("modelId", modelId)
                put("modelType", "nmtcpp-translation"); put("stream", true)
                put("text", EuroNanoProtocol.input(input, stage).value)
            }).collect { frame ->
                if (frame["error"] != null && frame["error"] != JsonNull) throw RuntimeStepFailure(FailureCode.ADAPTER_FAILED)
                if (terminal > 0) throw RuntimeStepFailure(FailureCode.INVALID_OUTPUT)
                text.append(frame["token"]?.jsonPrimitive?.contentOrNull.orEmpty())
                if (text.length > 32_000) throw RuntimeStepFailure(FailureCode.INVALID_OUTPUT)
                if (frame["done"]?.jsonPrimitive?.booleanOrNull == true) {
                    terminal++
                    tokens = (frame["stats"] as? JsonObject)?.get("totalTokens")?.jsonPrimitive?.doubleOrNull
                }
            }
            NativeTranslation(PrivateText(text.toString()), terminal, tokens)
        } finally {
            if (!currentCoroutineContext().isActive) withContext(NonCancellable) {
                try { withTimeout(2_000) { client.cancel(io.tether.qvac.sdk.generated.schema.CancelRequest.Request(
                    io.tether.qvac.sdk.generated.schema.CancelRequestRequest(requestId = request))) } }
                catch (_: Exception) { android.util.Log.w("QvacRuntime", "TRANSLATION_CANCEL_FORCE_STOP_REQUIRED") }
            }
        }
    }

    override suspend fun transcribe(modelId: String, audio: ByteArray): PrivateText =
        PrivateText(client.speech.transcribe(modelId,
            QvacDataInput.Base64(Base64.encodeToString(audio, Base64.NO_WRAP)), metadata = false).text)

    override suspend fun shutdown(): Unit = withContext(Dispatchers.IO) {
        android.util.Log.i("QvacRuntime", "WORKER_CLEANUP_STARTED")
        try {
            worker.shutdown()
            // Only after confirmed termination; never race a cancelled native download.
            if (staging.isNotEmpty()) {
                stagingCache.discard(staging)
                staging.clear()
            }
            android.util.Log.i("QvacRuntime", "WORKER_CLEANUP_READY")
        } catch (failure: Exception) {
            android.util.Log.w("QvacRuntime", "WORKER_CLEANUP_FAILED")
            throw failure
        }
    }
}

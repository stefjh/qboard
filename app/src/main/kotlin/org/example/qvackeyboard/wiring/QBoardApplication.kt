package org.example.qvackeyboard.wiring

import org.example.qvackeyboard.platform.AndroidDeviceHardwareSource
import android.app.Application
import org.example.qvackeyboard.platform.RecordingStore
import java.io.File
import kotlinx.coroutines.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*
import org.example.qvackeyboard.runtime.QvacRuntimeProvider
import org.example.qvackeyboard.settings.state.PracticeDictation
import org.example.qvackeyboard.keyboard.SpeechReadiness
import org.example.qvackeyboard.settings.state.VoiceSetupDeviceAdvice
import org.example.qvackeyboard.platform.AndroidKeyboardPreferences

/** One store per process; constructing another IME cannot sweep a live recording. */
internal abstract class QBoardApplication : Application() {
    abstract val imeComponent: android.content.ComponentName
    internal val textProviders by lazy { TextInferenceProviders(localRuntime) { modelSettings.selectedTextModel().id } }
    internal val practiceDictation = PracticeDictation()
    internal val outboundReview = OutboundTextReview(android.os.SystemClock::elapsedRealtime)
    internal val workspace by lazy { createWorkspaceConnection(this, outboundReview::authorize) }
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val workspaceAccess by lazy {
        org.example.qvackeyboard.data.WorkspaceAccess(
            org.example.qvackeyboard.data.AtomicProviderProfileStorage(File(noBackupFilesDir, "inference/native-agent.json")),
            workspace.enrollment, applicationScope)
    }
    internal val agentSettings: AgentApprovalRepository get() = workspaceAccess
    internal val workspacePairing by lazy { WorkspacePairing(workspaceAccess, applicationScope) }

    override fun onCreate() {
        super.onCreate()
        // The worker has the same Application class in a separate process. Only
        // the UI/IME process owns the grant and can resume a confirmed disconnect.
        if (getProcessName() == packageName) {
            applicationScope.launch(Dispatchers.IO) {
                try { recordings } catch (_: Exception) {
                    android.util.Log.e("QBoardStorage", "RECORDING_SWEEP_FAILED")
                }
            }
            applicationScope.launch { agentSettings.load() }
        }
    }

    internal suspend fun disconnectWorkspace(): Outcome<WorkspaceRemoval> {
        workspacePairing.discard()
        return workspaceAccess.leave()
    }
    private val preferences by lazy { AndroidKeyboardPreferences({ getSharedPreferences("speech-model-settings", MODE_PRIVATE) }) }
    internal val preferencesLoaded get() = preferences.loaded
    internal suspend fun loadPreferences() = preferences.load()
    internal val modelSettings: ModelSettings by lazy {
        ConfiguredModelSettings(localRuntime.models, preferences, localRuntime.status::evictWarmSpeech)
    }
    internal val setupPreferences: SetupPreferences get() = preferences
    private val setupHardware by lazy {
        AndroidDeviceHardwareSource(this).read()
    }
    private val budgetProcessors by lazy {
        try {
            assets.open("budget-processors.txt").bufferedReader().useLines { lines ->
                lines.map { it.substringBefore('#').trim().lowercase() }
                    .filter(String::isNotEmpty).toSet()
            }
        } catch (_: java.io.IOException) {
            emptySet()
        }
    }
    internal suspend fun voiceSetupAdvice(speech: SpeechReadiness): VoiceSetupDeviceAdvice {
        val (hardware, processors) = withContext(Dispatchers.IO) { setupHardware to budgetProcessors }
        val model = speech.model
        val installation = speech.issue?.installation
        val advice = if (model != null && installation != null) {
            val voice = modelSettings.voiceConfiguration()
            SetupRecommendationPolicy.suggestCompactSpeech(
                hardware, voice, modelSettings.speechCatalog, processors, model, installation,
            )
        } else null
        return VoiceSetupDeviceAdvice(advice, SetupRecommendationPolicy.suggestDeferringWriting(hardware))
    }

    internal val actionPreferences: ActionPreferences get() = preferences
    internal val readiness by lazy { org.example.qvackeyboard.keyboard.KeyboardReadinessChecks(localRuntime.models, modelSettings, textProviders::plan) }
    private val definitions by lazy { org.example.qvackeyboard.data.BundledKeyboardDefinitions { name ->
        assets.open(name).bufferedReader().use { it.readText() }
    } }
    /** Presentation roles reference ordinary editable presets; names never select execution. */
    val modifierRoles get() = definitions.modifierRoles
    val localRuntime: LocalCapabilities by lazy {
        QvacRuntimeProvider.create(this, RecordedAudioReader { recording ->
            withContext(Dispatchers.IO) {
                try {
                    require(recording.format == VoiceCaptureProfile.format)
                    Outcome.Success(recordings.read(recording, VoiceCaptureProfile.maxBytes))
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { Outcome.Failed(FailureCode.AUDIO_UNAVAILABLE) }
            }
        })
    }
    /** Shared public configuration source for initial seeding and explicit draft setup. */
    val starterPresets get() = definitions.starters
    val presets by lazy {
        org.example.qvackeyboard.platform.FilePresetRepository(
            File(noBackupFilesDir, "presets/config.bin"), definitions.starters, definitions.upgrades)
    }
    val recordings by lazy { RecordingStore(File(noBackupFilesDir, "capture-test-audio")) }
}

package org.example.qvackeyboard.runtime

import android.content.Context
import org.example.qvackeyboard.workflows.LocalCapabilities
import org.example.qvackeyboard.workflows.RecordedAudioReader
import java.io.File

/** The one assembly seam; no catalog artifact, SDK type or worker handle escapes this package. */
object QvacRuntimeProvider {
    fun create(context: Context, audio: RecordedAudioReader): LocalCapabilities {
        val app = context.applicationContext
        val catalogs = ModelCatalogReader.read { name ->
            app.assets.open(name).bufferedReader().use { it.readText() }
        }
        // This private location and the catalog IDs are part of installed device continuity.
        val store = LocalModelStore(File(app.noBackupFilesDir, "speech-models"))
        val warmSpeech = AndroidSpeechKeepAlive.create(app)
        val runtime = createPinnedRuntime(app, store, catalogs, audio, warmSpeech?.policy)
        warmSpeech?.observe(runtime::evictWarmSpeech)
        return LocalCapabilities(runtime, runtime, runtime, runtime, runtime)
    }
}

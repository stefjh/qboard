package org.example.qvackeyboard.settings.panels

import android.view.View
import android.widget.LinearLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import org.example.qvackeyboard.core.LocalRuntimeState
import org.example.qvackeyboard.core.InferencePhase
import org.example.qvackeyboard.settings.state.SettingsPage
import org.example.qvackeyboard.workflows.LocalRuntimeControl
import org.example.qvackeyboard.R
import org.example.qvackeyboard.presentation.languageLabel
import org.example.qvackeyboard.core.LanguagePreference
import org.example.qvackeyboard.core.ModelId

/** Overview pages only render. Navigation, permission requests and page lifetime belong to Settings. */
internal class SettingsOverview(private val ui: SettingsWidgets) {
    fun home(root: LinearLayout, readiness: View,
             language: () -> LanguagePreference.Explicit?,
             navigate: (SettingsPage) -> Unit, modifiers: () -> Unit) {
        val context = root.context
        fun link(page: SettingsPage, title: String, detail: String) {
            root.addView(ui.button("$title\n$detail") { navigate(page) })
        }
        root.addView(ui.text(context.getString(R.string.settings_title), true))
        root.addView(readiness)
        root.addView(ui.text(context.getString(R.string.guide_home_summary)))
        root.addView(ui.button(context.getString(R.string.guide_title)) { navigate(SettingsPage.GUIDE) })
        val voice = try {
            val label = language()?.let { languageLabel(context, it.languageTag) }
                ?: context.getString(R.string.setup_choose_language)
            context.getString(R.string.transcription_summary, label)
        } catch (_: Exception) { context.getString(R.string.settings_voice_attention) }
        link(SettingsPage.VOICE, context.getString(R.string.settings_voice_languages), voice)
        root.addView(ui.text(context.getString(R.string.local_processing_summary)))
        link(SettingsPage.AGENT, context.getString(R.string.agent_native_title),
            context.getString(R.string.agent_native_settings_summary))
        link(SettingsPage.ACTIONS, context.getString(R.string.settings_actions), context.getString(R.string.settings_actions_summary))
        modifiers()
        link(SettingsPage.MODELS, context.getString(R.string.keyboard_fix_models), context.getString(R.string.settings_models_summary))
        link(SettingsPage.ABOUT, context.getString(R.string.about_title), context.getString(R.string.about_summary))
    }

    fun models(root: LinearLayout, groups: List<ModelGroup>, storedBytes: suspend () -> Long,
               owner: CoroutineScope, open: (ModelId) -> Unit) {
        val context = root.context
        root.addView(ui.text(context.getString(R.string.keyboard_fix_models), true))
        root.addView(ui.text(context.getString(R.string.model_library_help)))
        val storage = ui.text(context.getString(R.string.settings_storage_checking))
        root.addView(storage)
        owner.launch {
            try { storage.text = context.getString(R.string.model_storage_size, storedBytes() / 1_000_000) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { storage.setText(R.string.model_storage_unknown) }
        }
        for (group in groups) {
            val current = try { group.current() } catch (_: Exception) { null }
            val summary = current?.let { context.getString(group.currentLabel, it.name) }
                ?: context.getString(R.string.model_current_unavailable)
            root.addView(ui.button("${context.getString(group.title)}\n$summary") { open((current ?: group.catalog.first()).id) })
        }
    }

    fun runtimeStatus(root: LinearLayout, owner: CoroutineScope, runtime: LocalRuntimeControl) {
        val context = root.context
        val status = ui.text("")
        root.addView(status)
        owner.launch {
            try {
                combine(runtime.state, runtime.activity) { phase, activity ->
                    when (phase) {
                        LocalRuntimeState.IDLE -> context.getString(R.string.model_runtime_idle)
                        LocalRuntimeState.UNLOADING -> context.getString(R.string.model_runtime_unloading)
                        LocalRuntimeState.BLOCKED -> context.getString(R.string.model_runtime_blocked)
                        else -> if (activity == null) context.getString(R.string.model_runtime_management) else {
                            val label = if (activity.phase == InferencePhase.LOADING) R.string.model_runtime_loading
                                else R.string.model_runtime_processing
                            root.context.getString(label, activity.modelName)
                        }
                    }
                }.collect { status.text = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status.setText(R.string.model_runtime_unknown)
            }
        }
    }
}

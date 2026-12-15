package org.example.qvackeyboard.settings.panels

import org.example.qvackeyboard.keyboard.ProblemPresentation
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.view.View
import android.widget.*
import kotlinx.coroutines.*
import org.example.qvackeyboard.R
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.settings.state.ModelEntry
import org.example.qvackeyboard.workflows.LocalModelManagement
import org.example.qvackeyboard.workflows.LocalRuntimeControl
import org.example.qvackeyboard.workflows.ModelSettings
import org.example.qvackeyboard.workflows.SpeechModelRecommendation
import org.example.qvackeyboard.workflows.ModelImportSource
import org.example.qvackeyboard.workflows.ModelInstallation
import org.example.qvackeyboard.presentation.languageLabel
import org.example.qvackeyboard.presentation.modelDescription

internal data class ModelGroup(
    val title: Int,
    val currentLabel: Int,
    val catalog: List<LocalModelDescriptor>,
    val current: () -> LocalModelDescriptor?,
    val save: (suspend (LocalModelDescriptor) -> Unit)? = null,
    val canUse: (LocalModelDescriptor) -> Boolean = { true },
)

internal fun modelGroups(settings: ModelSettings): List<ModelGroup> = listOf(
    ModelGroup(R.string.model_speech, R.string.model_current_speech, settings.speechCatalog, { settings.speechModel() },
        settings::useSpeechModel,
        { SpeechModelRecommendation.supports(it, settings.voiceConfiguration().language) }),
    ModelGroup(R.string.model_text, R.string.model_current_text, settings.textCatalog, settings::selectedTextModel,
        settings::selectTextModel),
    ModelGroup(R.string.model_translation, R.string.model_current_translation, settings.translationCatalog, { settings.translationCatalog.firstOrNull() }),
).filter { it.catalog.isNotEmpty() }

/** Foreground model management only. It never records, transcribes or controls an editor. */
internal class ModelSetupPanel(
    private val activity: Activity,
    private val ui: SettingsWidgets,
    private val scope: CoroutineScope,
    private val models: LocalModelManagement,
    private val runtime: LocalRuntimeControl,
    private val group: ModelGroup,
    requested: ModelId?,
    entry: ModelEntry, continueAfterInstall: suspend (LocalModelDescriptor) -> Unit,
    private val onModelViewed: (ModelId) -> Unit,
    private val pickImport: (ModelId) -> Unit,
) {
    private val catalog = group.catalog
    private var confirmation: AlertDialog? = null
    val view = ui.column()
    private val current = ui.text("")
    private val info = ui.text("")
    private val feedback = ui.text("").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val readiness = ui.text("")
    private val selection = ModelSelectionController(catalog) { checkNotNull(group.save)(it) }
    private val selector = Spinner(activity).apply { id = View.generateViewId() }
    private val highlight = if (entry == ModelEntry.SETUP) SetupHighlight() else null
    private val use = ui.button(label(R.string.model_use)) { useVisible() }
    private val download = ui.button(label(R.string.model_download)) { confirmDownload() }
    private val import = ui.button(label(R.string.model_import)) {
        if (operation == null) visibleModel()?.takeIf { it.importOption != null }?.let { pickImport(it.id) }
    }
    private val cancel = ui.button(label(R.string.model_cancel)) { operation?.cancel() }
    private val unload = ui.button(label(R.string.model_unload)) { confirmUnload() }
    private val retry = ui.button(label(R.string.model_retry_check)) { describe() }
    private val done = entry.returnLabel?.let { labelId -> ui.button(label(labelId)) {
        val model = visibleModel() ?: return@button
        if (model.id == installation.verified && model.id == configuredModel()?.id && compatible(model))
            runOperation(transfer = false) { continueAfterInstall(model) }
    } }
    private var readinessJob: Job? = null
    private var operation: Job? = null
    private val installation = ModelDisplayVerification(models::verification)
    private var described: ModelId? = null
    private var foreground = true

    init {
        view.addView(ui.text(label(group.title), true))
        view.addView(current)
        if (group.save != null) view.addView(ui.text(label(R.string.model_selection_help)))
        val initial = requested?.let { id -> catalog.firstOrNull { it.id == id } } ?: configuredModel() ?: catalog.first()
        selector.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, catalog.map { it.name })
        selector.setSelection(catalog.indexOf(initial))
        selector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                // Late Spinner notifications must never save or replace the visible choice.
                if (visibleModel()?.id != described) describe()
            }
        }
        val browseLabel = activity.resources.getQuantityString(R.plurals.model_browse_options, catalog.size, catalog.size)
        view.addView(ui.text(browseLabel).apply { labelFor = selector.id })
        view.addView(selector)
        listOfNotNull(info, readiness, feedback, retry, download, import, done, use, cancel).forEach { view.addView(it) }
        view.addView(unload)
        describe()
    }

    private fun label(id: Int, vararg args: Any): String = activity.getString(id, *args)
    private fun configuredModel() = try { group.current() } catch (_: Exception) { null }
    private fun visibleModel() = try { selection.at(selector.selectedItemPosition) } catch (_: IllegalStateException) { null }
    private fun compatible(model: LocalModelDescriptor) = try { group.canUse(model) } catch (_: Exception) { false }
    private fun useAllowed(model: LocalModelDescriptor) = group.save != null && compatible(model)

    private fun useVisible() {
        val model = visibleModel() ?: return
        if (operation != null || installation.verified != model.id || !useAllowed(model)) return
        val position = selector.selectedItemPosition
        runOperation(transfer = false) {
            try {
                val confirmed = selection.confirm(position)
                feedback.showStatus(label(R.string.model_choice_saved, confirmed.name), false)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback.showStatus(label(R.string.model_choice_not_saved), true) }
        }
    }

    private fun confirmDownload() {
        val model = visibleModel() ?: return
        if (operation != null || model.id == installation.verified) return
        if (activity.checkSelfPermission(Manifest.permission.INTERNET) != PackageManager.PERMISSION_GRANTED) {
            feedback.showStatus(label(R.string.network_download_denied), true)
            return
        }
        confirmation?.dismiss()
        confirmation = AlertDialog.Builder(activity)
            .setTitle(label(R.string.model_download_title, model.name))
            .setMessage(buildString {
                append(label(R.string.model_download_confirm, model.bytes / 1_000_000))
                model.license?.let { append("\n\n").append(label(R.string.model_license_source, it.identifier, it.source)) }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.model_download) { _, _ ->
                if (visibleModel()?.id != model.id || !foreground) return@setPositiveButton
                runOperation {
                    feedback.showStatus(label(R.string.model_checking_existing), false)
                    val result = models.download(model.id) { status ->
                        feedback.text = when (status) {
                            ModelDownloadStatus.CheckingLocalFiles -> label(R.string.model_checking_existing)
                            is DownloadProgress -> label(R.string.model_download_progress,
                                status.percent, status.bytes / 1_000_000, status.total / 1_000_000)
                            is ModelDownloadStatus.Verifying -> if (status.fileCount == 1)
                                label(R.string.model_verifying, model.name)
                            else label(R.string.model_verifying_file, status.fileNumber, status.fileCount)
                        }
                    }
                    showResult(result, label(R.string.model_installed, model.name))
                }
            }.show()
    }

    private fun confirmUnload() {
        confirmation?.dismiss()
        confirmation = AlertDialog.Builder(activity)
            .setMessage(R.string.model_unload_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.model_unload) { _, _ ->
                runOperation(transfer = false) { showResult(runtime.cancelAndUnload(), label(R.string.model_unloaded)) }
            }.show()
    }

    private fun updateCurrent() {
        val model = configuredModel()
        current.showStatus(if (model == null) label(R.string.model_current_unavailable) else label(group.currentLabel, model.name), model == null)
    }

    private fun showControls(model: LocalModelDescriptor?, status: ModelFileStatus) {
        val busy = operation != null
        val actions = ModelSetupPresentation.actions(status, busy, group.save != null,
            model?.let(::compatible) == true, model != null && configuredModel()?.id == model.id)
        selector.isEnabled = !busy
        unload.isEnabled = !busy
        retry.visibility = if (actions.retryCheck) View.VISIBLE else View.GONE
        download.visibility = if (actions.acquire) View.VISIBLE else View.GONE
        import.visibility = if (actions.acquire && model?.importOption != null) View.VISIBLE else View.GONE
        use.visibility = if (actions.select) View.VISIBLE else View.GONE
        done?.visibility = if (actions.returnToKeyboard) View.VISIBLE else View.GONE
        highlight?.show(when {
            actions.retryCheck -> retry
            actions.acquire -> download
            actions.returnToKeyboard -> done
            actions.select -> use
            else -> null
        })
    }

    private fun showInstalled(model: LocalModelDescriptor) {
        val current = configuredModel()?.id == model.id
        val compatible = compatible(model)
        readiness.showStatus(label(when {
            group.save == null -> R.string.model_pack_ready
            !compatible -> R.string.model_wrong_language
            current -> R.string.model_current_ready
            else -> R.string.model_ready_to_use
        }), group.save != null && !compatible)
        use.setText(if (current) R.string.model_keep else R.string.model_use)
    }

    private fun describe(reuseVerification: Boolean = false) {
        if (operation != null || !foreground) return
        readinessJob?.cancel()
        if (!reuseVerification) installation.invalidate()
        updateCurrent()
        val model = visibleModel()
        if (model?.id != described) feedback.text = ""
        described = model?.id
        showControls(model, ModelFileStatus.CHECKING)
        if (model == null) {
            readiness.showStatus(label(R.string.model_browse), false)
            return
        }
        onModelViewed(model.id)
        info.text = buildString {
            append(label(R.string.model_details, model.bytes / 1_000_000, modelDescription(activity, model)))
            model.license?.let { license ->
                append('\n').append(label(R.string.model_license_source, license.identifier, license.source))
            }
            if (model.languages.isNotEmpty()) {
                val names = model.languages.map { languageLabel(activity, it) }.sorted().joinToString(", ")
                append('\n').append(label(R.string.model_supported_languages, names))
            }
        }
        readinessJob = scope.launch {
            if (installation.verified != model.id) readiness.showStatus(label(R.string.model_checking), false)
            try {
                val result = installation.inspect(model.id)
                ensureActive()
                if (!foreground || visibleModel()?.id != model.id) return@launch
                val status = when (result) {
                    ModelInstallation.VERIFIED -> {
                        showInstalled(model)
                        ModelFileStatus.VERIFIED
                    }
                    ModelInstallation.MISSING -> {
                        val file = model.importOption?.suggestedFileName
                        readiness.showStatus(if (file != null) label(R.string.model_matching_file, file)
                            else label(R.string.model_not_installed), true)
                        ModelFileStatus.MISSING
                    }
                    ModelInstallation.INCOMPATIBLE -> {
                        readiness.showStatus(label(R.string.model_incompatible_runtime), true)
                        ModelFileStatus.INCOMPATIBLE
                    }
                    ModelInstallation.INTEGRITY_MISMATCH -> {
                        readiness.showStatus(label(R.string.model_integrity_repair), true)
                        ModelFileStatus.INTEGRITY_MISMATCH
                    }
                }
                showControls(model, status)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                ensureActive()
                if (!foreground || visibleModel()?.id != model.id) return@launch
                readiness.showStatus(label(R.string.model_check_failed), true)
                showControls(model, ModelFileStatus.UNAVAILABLE)
            }
        }
    }

    fun import(id: ModelId, source: () -> ModelImportSource): Boolean {
        val model = catalog.singleOrNull { it.id == id } ?: return false
        if (model.importOption == null || !foreground || operation != null) return false
        selector.setSelection(catalog.indexOf(model))
        described = model.id
        runOperation {
            feedback.showStatus(label(R.string.model_importing, model.name), false)
            showResult(models.import(id, source()), label(R.string.model_installed, model.name),
                invalid = label(R.string.model_import_wrong_file, model.name))
        }
        return true
    }

    private fun runOperation(transfer: Boolean = true, block: suspend () -> Unit) {
        if (!foreground || !scope.isActive || operation != null) return
        operation = scope.launch(start = CoroutineStart.LAZY) {
            readinessJob?.cancel()
            if (transfer) installation.invalidate()
            readiness.text = ""
            cancel.visibility = if (transfer) View.VISIBLE else View.GONE
            showControls(visibleModel(), ModelFileStatus.CHECKING)
            try { block() }
            catch (cancelled: CancellationException) {
                feedback.showStatus(label(R.string.model_operation_cancelled), false)
                throw cancelled
            } catch (_: Exception) { feedback.showStatus(label(R.string.model_operation_failed), true) }
            finally {
                operation = null
                cancel.visibility = View.GONE
                if (scope.isActive) describe(reuseVerification = !transfer)
            }
        }
        operation?.start()
    }

    private fun showResult(result: Outcome<Unit>, success: String, invalid: String? = null) {
        feedback.showStatus(when (result) {
            is Outcome.Success -> success
            is Outcome.Failed -> if (result.code == FailureCode.MODEL_INVALID && invalid != null) invalid
                else label(ProblemPresentation.message(result.code))
        }, result is Outcome.Failed)
    }

    fun refreshForeground() {
        if (foreground) return
        foreground = true
        describe()
    }

    /** Leaving Settings stops transfers. A resumed page rechecks disk after cleanup. */
    fun cancelForeground() {
        foreground = false
        installation.invalidate()
        confirmation?.dismiss()
        confirmation = null
        operation?.cancel()
        readinessJob?.cancel()
    }
}

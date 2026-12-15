package org.example.qvackeyboard.settings

import android.app.AlertDialog
import android.view.View
import android.widget.LinearLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.example.qvackeyboard.R
import org.example.qvackeyboard.presentation.PresetLabels
import org.example.qvackeyboard.settings.pages.PresetPageActions
import org.example.qvackeyboard.settings.panels.PresetPresentation
import org.example.qvackeyboard.settings.panels.SettingsWidgets
import org.example.qvackeyboard.workflows.DraftReload
import org.example.qvackeyboard.core.PresetId
import org.example.qvackeyboard.core.PromptPreset
import org.example.qvackeyboard.workflows.PresetDraftSession
import org.example.qvackeyboard.workflows.PresetRepository
import org.example.qvackeyboard.workflows.PresetWriteOutcome

/** Page-owned preset operations. A shortcut from any settings page can start a lookup on demand. */
internal class SettingsPresetActions(
    private val root: LinearLayout,
    private val ui: SettingsWidgets,
    private val owner: CoroutineScope,
    private val repository: PresetRepository,
    private val presetLabels: PresetLabels,
    private val refresh: () -> Unit,
    private val message: (String) -> Unit,
    private val edit: (PromptPreset, () -> Boolean) -> Unit,
) : PresetPageActions {
    private val context get() = root.context
    private var dialog: AlertDialog? = null
    private val loader by lazy {
        val feedback = ui.text("").apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(feedback, 0)
        val lookup = PresetEditorLoader(repository, owner)
        owner.launch {
            lookup.state.collect { result ->
                if (result is PresetEditorState.Ready) {
                    edit(result.preset) { lookup.isCurrent(result.request) }
                } else {
                    feedback.visibility = if (result == PresetEditorState.Idle) View.GONE else View.VISIBLE
                    feedback.text = when (result) {
                        PresetEditorState.Loading -> context.getString(R.string.action_opening)
                        PresetEditorState.Missing -> context.getString(R.string.action_missing)
                        is PresetEditorState.Unavailable -> context.getString(R.string.action_open_failed)
                        else -> ""
                    }
                }
            }
        }
        lookup
    }

    override fun open(id: PresetId) = loader.open(id)

    override fun showList(newAction: () -> Unit) {
        root.addView(ui.text(context.getString(R.string.settings_actions), true))
        root.addView(ui.text(context.getString(R.string.settings_actions_description)))
        root.addView(ui.button(context.getString(R.string.settings_action_new), newAction))
        val list = ui.column()
        root.addView(list)
        val presenter = ActionListPresenter(repository, owner)
        presenter.refresh()
        owner.launch {
            presenter.state.collect { listing ->
                list.removeAllViews()
                when (listing) {
                    ActionListState.Loading -> list.addView(ui.text(context.getString(R.string.actions_loading)))
                    is ActionListState.Unavailable -> {
                        list.addView(ui.text(context.getString(R.string.actions_unavailable)))
                        list.addView(ui.button(context.getString(R.string.keyboard_retry)) { presenter.refresh() })
                    }
                    is ActionListState.Ready -> {
                        val count = listing.presets.size
                        list.addView(ui.text(if (count == 0) context.getString(R.string.actions_empty)
                            else context.resources.getQuantityString(R.plurals.action_count, count, count)))
                        for (preset in listing.presets) {
                            val name = presetLabels.name(preset)
                            val behavior = context.getString(PresetPresentation.behavior(preset))
                            list.addView(ui.button("$name\n$behavior") { open(preset.id) })
                            list.addView(ui.button(context.getString(R.string.settings_action_delete_named, name)) { confirmDelete(preset) })
                        }
                    }
                }
            }
        }
    }

    private fun confirmDelete(preset: PromptPreset) {
        close()
        dialog = AlertDialog.Builder(context).setTitle(R.string.settings_action_delete_question)
            .setNegativeButton(R.string.settings_keep, null).setPositiveButton(R.string.settings_delete) { _, _ -> owner.launch {
                when (repository.delete(preset.id, preset.revision)) {
                    PresetWriteOutcome.Deleted -> refresh()
                    PresetWriteOutcome.RevisionConflict -> message(context.getString(R.string.settings_action_delete_changed))
                    else -> message(context.getString(R.string.settings_action_delete_unconfirmed))
                }
            } }.show()
    }

    override fun confirmReload(draft: PresetDraftSession) {
        val expected = draft.draftIdentity ?: return
        close()
        dialog = AlertDialog.Builder(context).setMessage(R.string.settings_action_reload_question)
            .setNegativeButton(R.string.settings_keep_editing, null).setPositiveButton(R.string.settings_reload) { _, _ -> owner.launch {
                when (draft.reload(expected)) {
                    DraftReload.RELOADED -> refresh()
                    DraftReload.CHANGED -> message(context.getString(R.string.action_reload_changed))
                    DraftReload.MISSING -> message(context.getString(R.string.action_missing))
                    DraftReload.FAILED -> message(context.getString(R.string.action_open_failed))
                }
            } }.show()
    }

    override fun close() { dialog?.dismiss(); dialog = null }
}

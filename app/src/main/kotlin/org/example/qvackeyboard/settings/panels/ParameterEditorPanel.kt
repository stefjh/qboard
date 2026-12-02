package org.example.qvackeyboard.settings.panels

import org.example.qvackeyboard.R
import org.example.qvackeyboard.data.PresetJson

import android.app.Activity
import android.app.AlertDialog
import android.text.InputFilter
import android.widget.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.settings.state.ParameterSchemaEditor
import org.example.qvackeyboard.workflows.PresetDraftSession

/** Structured advanced editing of the same draft schema; JSON is an optional representation only. */
internal class ParameterEditorPanel(private val activity: Activity, private val ui: SettingsWidgets, private val session: PresetDraftSession,
    selected: Int, private val schema: ParameterSchemaEditor, private val rebuild: (Int) -> Unit) {
    val view = ui.column()
    private var active = true
    private var dialog: AlertDialog? = null
    init {
        val draft = requireNotNull(session.draft)
        view.addView(ui.text(activity.getString(R.string.settings_parameter_advanced), true))
        view.addView(ui.text(activity.getString(R.string.settings_parameter_draft_help)))
        val rows = draft.parameters
        if (rows.isNotEmpty()) {
            val index = selected.coerceIn(0, rows.lastIndex)
            view.addView(ui.choices(activity.getString(R.string.settings_parameter), rows.map { it.label.ifBlank { it.id } }, index, rebuild))
            fun update(change: (PresetParameter) -> PresetParameter) {
                session.update { it.copy(parameters = it.parameters.mapIndexed { i, p -> if (i == index) change(p) else p }) }
            }
            val param = rows[index]
            view.addView(ui.field(activity.getString(R.string.settings_parameter_label), param.label, 48) { value -> update { it.copy(label = value) } }.first)
            view.addView(ui.field(activity.getString(R.string.settings_parameter_key), param.id, 32) { value -> update { it.copy(id = value) } }.first)
            view.addView(ui.field(activity.getString(R.string.settings_parameter_default), param.defaultValue, 48) { value -> update { it.copy(defaultValue = value) } }.first)
            param.choices.forEachIndexed { choiceIndex, choice ->
                view.addView(ui.text(activity.getString(R.string.settings_parameter_choice_number, choiceIndex + 1)))
                view.addView(ui.field(activity.getString(R.string.settings_parameter_choice_label), choice.label, 64) { value ->
                    update { it.copy(choices = it.choices.mapIndexed { i, c -> if (i == choiceIndex) c.copy(label = value) else c }) }
                }.first)
                view.addView(ui.field(activity.getString(R.string.settings_parameter_choice_value), choice.value, 48) { value ->
                    update { it.copy(choices = it.choices.mapIndexed { i, c -> if (i == choiceIndex) c.copy(value = value) else c }) }
                }.first)
                view.addView(ui.button(activity.getString(R.string.settings_parameter_remove_choice, choiceIndex + 1)) {
                    update { it.copy(choices = it.choices.filterIndexed { i, _ -> i != choiceIndex }) }; rebuild(index)
                })
            }
            view.addView(ui.button(activity.getString(R.string.settings_parameter_add_choice)) {
                update { if (it.choices.size >= 32) it else it.copy(choices = it.choices + ParameterChoice("", "")) }; rebuild(index)
            })
            view.addView(ui.button(activity.getString(R.string.settings_parameter_remove)) {
                session.update { it.copy(parameters = it.parameters.filterIndexed { i, _ -> i != index }) }; rebuild(0)
            })
        }
        view.addView(ui.button(activity.getString(R.string.settings_parameter_add)) {
            session.update { if (it.parameters.size >= 8) it else it.copy(parameters = it.parameters + PresetParameter("", "", listOf(ParameterChoice("", "")))) }
            rebuild((session.draft?.parameters?.size ?: 1) - 1)
        })
        (draft.processing as? PresetProcessing.Translate)?.let { kind ->
            view.addView(ui.field(activity.getString(R.string.settings_parameter_source_key), kind.sourceParameter, 32) { value ->
                session.update { it.copy(processing = (it.processing as PresetProcessing.Translate).copy(sourceParameter = value)) }
            }.first)
            view.addView(ui.field(activity.getString(R.string.settings_parameter_target_key), kind.targetParameter, 32) { value ->
                session.update { it.copy(processing = (it.processing as PresetProcessing.Translate).copy(targetParameter = value)) }
            }.first)
        }
        view.addView(ui.button(activity.getString(R.string.settings_parameter_json), ::showSchema))
        if (schema.pending() != null) view.post { if (active) showSchema() }
    }

    private fun showSchema() {
        if (!active || dialog != null) return
        val buffer = try { schema.open {
            PresetJson.parameters(requireNotNull(session.draft).parameters).toString(2)
        } } catch (_: Exception) {
            Toast.makeText(activity, org.example.qvackeyboard.R.string.parameter_schema_too_large, Toast.LENGTH_LONG).show()
            null
        } ?: return
        val status = ui.text("").apply { accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val (row, input) = ui.field(activity.getString(R.string.settings_parameter_schema), buffer.text, ParameterSchemaEditor.MAX_CHARACTERS, true) {
            if (active) schema.update(buffer, it)
        }
        // Reject the entire oversized paste. LengthFilter would silently turn it
        // into a different document, including when filling an exported schema.
        input.filters = arrayOf(InputFilter { source, start, end, destination, dstart, dend ->
            if (destination.length.toLong() - (dend - dstart) + (end - start) > ParameterSchemaEditor.MAX_CHARACTERS) {
                status.setText(org.example.qvackeyboard.R.string.parameter_schema_too_large)
                destination.subSequence(dstart, dend)
            } else null
        })
        val content = ui.column().apply { addView(row); addView(status) }
        val window = AlertDialog.Builder(activity).setTitle(R.string.settings_parameter_schema).setView(content)
            .setNegativeButton(R.string.keyboard_cancel) { _, _ -> if (active) schema.cancel(buffer) }
            .setPositiveButton(R.string.settings_apply_draft, null).create()
        dialog = window
        window.setOnCancelListener { if (active) schema.cancel(buffer) }
        window.setOnDismissListener { if (dialog === window) dialog = null }
        window.setOnShowListener {
            window.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!active) return@setOnClickListener
                try {
                    val parser = org.json.JSONTokener(schema.importText(buffer))
                    val array = parser.nextValue() as? org.json.JSONArray ?: error("Expected parameter array")
                    require(parser.nextClean() == '\u0000')
                    if (schema.apply(buffer, PresetJson.parameters(array))) { window.dismiss(); rebuild(0) }
                    else status.setText(org.example.qvackeyboard.R.string.parameter_schema_stale)
                } catch (_: Exception) { status.setText(org.example.qvackeyboard.R.string.parameter_schema_invalid) }
            }
        }
        window.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        window.show()
    }

    /** A destroyed view loses its callbacks, while its private text stays with the retained draft. */
    fun close() { active = false; dialog?.dismiss(); dialog = null }
}

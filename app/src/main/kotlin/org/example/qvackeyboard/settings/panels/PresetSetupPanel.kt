package org.example.qvackeyboard.settings.panels

import android.app.Activity
import android.widget.*
import kotlinx.coroutines.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.settings.state.ActionRolePolicy
import org.example.qvackeyboard.workflows.*
import org.example.qvackeyboard.R

/** Rendering/binding only. Draft ownership, validation and writes belong to PresetDraftSession. */
internal class PresetSetupPanel(
    private val activity: Activity,
    ui: SettingsWidgets,
    scope: CoroutineScope,
    starters: List<PromptPreset>,
    modifierIds: Set<PresetId>,
    preferences: ActionPreferences,
    private val session: PresetDraftSession,
    advanced: () -> Unit,
    saved: () -> Unit,
    changed: () -> Unit,
) {
    val view = ui.column()
    private val feedback = ui.text("").apply { accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val save = ui.button(activity.getString(R.string.settings_action_save)) { }
    private val fields = mutableListOf<android.view.View>()
    init {
        val draft = requireNotNull(session.draft)
        view.addView(ui.text(activity.getString(R.string.settings_action_title), true))
        view.addView(ui.text(activity.getString(PresetPresentation.behavior(draft))))
        val (nameRow, name) = ui.field(activity.getString(R.string.settings_action_name), draft.name.value, 48) { value ->
            session.update { it.copy(name = PrivateText(value)) }; refresh()
        }
        fields.add(name); view.addView(nameRow)
        // Mechanical capabilities, not named modes. Every choice supplies a complete
        // schema from the same public examples used for initial setup.
        val templates = starters.distinctBy { it.processing::class }
        val labels = templates.map {
            activity.getString(when (it.processing) {
                PresetProcessing.PassThrough -> R.string.action_kind_dictate
                is PresetProcessing.Transform -> R.string.action_kind_instruction
                is PresetProcessing.Translate -> R.string.action_name_translate
            })
        }
        val index = templates.indexOfFirst { it.processing::class == draft.processing::class }.coerceAtLeast(0)
        view.addView(ui.choices(activity.getString(R.string.settings_action_behavior), labels, index) { position ->
            session.apply(templates[position]); changed()
        })
        when (val kind = draft.processing) {
            is PresetProcessing.Transform -> {
                val (row, input) = ui.field(activity.getString(R.string.instruction_field), kind.instruction.value, 3000, true) { value ->
                    session.update { it.copy(processing = PresetProcessing.Transform(PrivateText(value))) }; refresh()
                }
                fields.add(input); view.addView(row)
                view.addView(ui.text(activity.getString(R.string.instruction_field_help)))
            }
            is PresetProcessing.Translate -> view.addView(ui.text(activity.getString(R.string.translation_action_help)))
            PresetProcessing.PassThrough -> view.addView(ui.text(
                activity.getString(R.string.unchanged_action_help, LeadingCommandResolver.OPEN_MARKER)
            ))
        }
        view.addView(ui.button(activity.getString(R.string.settings_action_advanced), advanced))
        view.addView(feedback)
        save.setOnClickListener {
            SettingsWidgets.enabled(view, false)
            scope.launch {
                try {
                    when (val result = session.save()) {
                        is DraftSave.Saved -> {
                            try {
                                if (!ActionRolePolicy.isModifier(result.preset, modifierIds)) preferences.selectPreset(result.preset.id)
                            }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { Toast.makeText(activity, R.string.action_saved_select_manually, Toast.LENGTH_LONG).show() }
                            saved()
                        }
                        is DraftSave.Invalid -> feedback.text = result.fields.joinToString("\n", transform = ::error)
                        DraftSave.Conflict -> feedback.setText(R.string.action_save_conflict)
                        DraftSave.Busy -> feedback.setText(R.string.action_save_busy)
                        is DraftSave.Failed -> { feedback.setText(R.string.action_save_unconfirmed); feedback.tooltipText = result.code.name }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { feedback.setText(R.string.action_selection_failed) }
                finally { refresh(preserveMessage = true) }
            }
        }
        view.addView(save)
        refresh()
        scope.launch { session.status.collect { status -> refresh(status, preserveMessage = true) } }
    }

    private fun error(field: PresetField) = activity.getString(PresetPresentation.error(field))

    private fun refresh(status: PresetDraftStatus = session.status.value, preserveMessage: Boolean = false) {
        // A recreated panel must reflect an in-flight save, not only its button state.
        SettingsWidgets.enabled(view, !status.busy)
        val issues = status.fields
        (fields.getOrNull(0) as? EditText)?.error = if (PresetField.NAME in issues) error(PresetField.NAME) else null
        (fields.getOrNull(1) as? EditText)?.error = if (PresetField.INSTRUCTION in issues) error(PresetField.INSTRUCTION) else null
        if (!preserveMessage || issues.isNotEmpty()) feedback.text = issues.joinToString("\n", transform = ::error)
        if (status.saveUncertain) feedback.setText(R.string.action_save_interrupted)
        save.isEnabled = !status.busy && !status.saveUncertain && status.dirty && issues.isEmpty()
    }
}

package org.example.qvackeyboard.settings

import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.settings.panels.PresetPresentation
import org.example.qvackeyboard.settings.state.AgentPreferencesDraft
import org.example.qvackeyboard.settings.state.ModelEntry
import org.example.qvackeyboard.settings.state.ParameterSchemaEditor
import org.example.qvackeyboard.settings.state.SettingsPage
import org.example.qvackeyboard.settings.state.VoiceSettingsDraft
import org.example.qvackeyboard.workflows.*

/** Retained draft values contain no Activity, view, scanner secret, transcript or result. */
internal class SettingsState(val draft: PresetDraftSession, var page: SettingsPage = SettingsPage.HOME,
    var model: ModelId? = null, var modelEntry: ModelEntry = ModelEntry.LIBRARY,
    var parameter: Int = 0, var voice: VoiceSettingsDraft? = null,
    var agentPreferences: AgentPreferencesDraft? = null) {
    val schema = ParameterSchemaEditor(draft)
    var microphoneDenialObserved = false
    var initialRoutePending = true
}

/** One navigation proposal owns its original page and draft, including after an asynchronous save. */
internal class SettingsNavigation internal constructor(val decision: SettingsNavigationPolicy.Decision,
    private val current: () -> Boolean, private val busy: () -> Boolean, private val commit: (() -> Unit) -> Unit,
    private val saveDraft: suspend () -> String?) {
    fun isCurrent() = decision != SettingsNavigationPolicy.Decision.FINISH_SCHEMA &&
        decision != SettingsNavigationPolicy.Decision.BUSY && current()
    fun proceed(action: () -> Unit): Boolean {
        if (!isCurrent() || busy()) return false
        commit(action)
        return true
    }
    suspend fun save(): String? = if (isCurrent()) saveDraft() else null
}

/** Own draft/navigation policy independently of Android dialogs and activity-result dispatch. */
internal class SettingsController(private val state: SettingsState, private val voice: VoiceSettings,
    private val agentPreferenceFailure: String) {
    private var active = true
    fun close() { active = false }

    fun draftAt(page: SettingsPage): SettingsPageDraft? {
        fun config(save: suspend () -> Outcome<Unit>, failure: String): suspend () -> String? = {
            if (save() is Outcome.Success) null else failure
        }
        val configFailure = "Save not confirmed. Draft kept; reload if interrupted."
        return when (page) {
            SettingsPage.EDITOR, SettingsPage.ADVANCED -> state.draft.draftIdentity?.let { identity ->
                val draft = state.draft
                SettingsPageDraft(identity, { draft.dirty }, { draft.busy }, { draft.discard() }) {
                    when (val result = draft.save()) {
                        is DraftSave.Saved -> null
                        is DraftSave.Invalid -> result.fields.joinToString("\n", transform = PresetPresentation::error)
                        DraftSave.Conflict -> "Action changed elsewhere. Draft kept; discard or reload after reviewing."
                        else -> "Save not confirmed. Draft kept."
                    }
                }
            }
            SettingsPage.VOICE -> state.voice?.let { draft ->
                SettingsPageDraft(draft, { draft.dirty }, { draft.busy.value }, { state.voice = null },
                    config({ draft.save { value ->
                        voice.saveVoiceSettings(value)
                    } }, configFailure))
            }
            SettingsPage.AGENT_PREFERENCES -> state.agentPreferences?.let { draft ->
                SettingsPageDraft(draft, { draft.dirty }, { draft.busy.value }, { state.agentPreferences = null },
                    config(draft::save, agentPreferenceFailure))
            }
            else -> null
        }
    }

    fun navigation(to: SettingsPage, replaceDraft: Boolean, stillCurrent: () -> Boolean): SettingsNavigation? {
        if (!active || !stillCurrent()) return null
        val from = state.page
        val draft = draftAt(from)
        val sameDraft = draft != null && draft.identity === draftAt(to)?.identity
        val leaving = draft != null && (!sameDraft || replaceDraft)
        fun needsSchemaDecision() = from == SettingsPage.ADVANCED && (from != to || replaceDraft) &&
            state.schema.hasUnappliedChanges
        val decision = if (needsSchemaDecision()) SettingsNavigationPolicy.Decision.FINISH_SCHEMA
            else SettingsNavigationPolicy.decide(draft != null, sameDraft, replaceDraft,
                draft?.dirty?.invoke() == true, draft?.busy?.invoke() == true)
        return SettingsNavigation(
            decision = decision,
            current = {
                active && state.page == from && draftAt(from)?.identity === draft?.identity &&
                    !needsSchemaDecision() && stillCurrent()
            },
            busy = { draft?.busy?.invoke() == true },
            commit = { action ->
                if (from == SettingsPage.ADVANCED && from != to) state.schema.pending()?.let(state.schema::cancel)
                if (leaving) draft.discard()
                action()
                state.page = to
            },
            saveDraft = { draft?.save?.invoke() },
        )
    }
}

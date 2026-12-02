package org.example.qvackeyboard.workflows

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.example.qvackeyboard.core.*

sealed interface DraftSave {
    data class Saved(val preset: PromptPreset) : DraftSave
    data class Invalid(val fields: Set<PresetField>) : DraftSave
    data object Conflict : DraftSave
    data object Busy : DraftSave
    data class Failed(val code: FailureCode) : DraftSave
}

enum class DraftReload { RELOADED, CHANGED, MISSING, FAILED }

data class PresetDraftStatus(val busy: Boolean, val dirty: Boolean, val fields: Set<PresetField>, val saveUncertain: Boolean)

/** In-process editor capability; equal configuration values do not recreate its authority. */
class PresetDraftIdentity internal constructor()

/** One in-memory configuration draft; no Android, inference, session content or implicit writes.
 * Editing is refused during Save. Conflicts/cancellation preserve the draft and its baseline;
 * a cancelled write may have committed, so it must never be replayed automatically. */
class PresetDraftSession(private val repository: PresetRepository) {
    private val lock = Any()
    private var baseline: PromptPreset? = null
    private var current: PromptPreset? = null
    private var identity: PresetDraftIdentity? = null
    private var saving = false
    private var uncertain = false
    private val mutableStatus = MutableStateFlow(PresetDraftStatus(false, false, emptySet(), false))
    val status = mutableStatus.asStateFlow()
    // Edits, saves and newer reloads all supersede an in-flight read.
    private var draftGeneration = 0L

    private fun publishChange() {
        draftGeneration++
        mutableStatus.value = PresetDraftStatus(saving,
            current?.let { baseline?.sameConfiguration(it) != true } ?: false,
            current?.let(PresetValidation::issues) ?: emptySet(), uncertain)
    }
    val busy get() = synchronized(lock) { saving }
    val draft get() = synchronized(lock) { current?.detached() }
    /** A replacement with identical values is still a different editor draft. Never persist this token. */
    val draftIdentity get() = synchronized(lock) { identity }
    val dirty get() = status.value.dirty

    fun begin(preset: PromptPreset): Boolean = synchronized(lock) {
        if (saving) return false
        replaceWithSaved(preset)
        true
    }

    private fun replaceWithSaved(preset: PromptPreset) {
        baseline = preset.detached()
        current = preset.detached()
        identity = PresetDraftIdentity()
        uncertain = false
        publishChange()
    }

    /** A slow read may replace only the draft as it stood when Reload was confirmed. */
    suspend fun reload(expected: PresetDraftIdentity): DraftReload {
        val (id, ticket) = synchronized(lock) {
            if (identity !== expected || saving) return DraftReload.CHANGED
            val id = current?.id ?: return DraftReload.CHANGED
            id to ++draftGeneration
        }
        val result = try {
            repository.get(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Outcome.Failed(FailureCode.STORAGE_FAILED)
        }
        currentCoroutineContext().ensureActive()
        return synchronized(lock) {
            if (draftGeneration != ticket) return@synchronized DraftReload.CHANGED
            when (result) {
                is Outcome.Failed -> DraftReload.FAILED
                is Outcome.Success -> {
                    val saved = result.value
                    when {
                        saved == null -> DraftReload.MISSING
                        saved.id != id -> DraftReload.FAILED
                        else -> {
                            replaceWithSaved(saved)
                            DraftReload.RELOADED
                        }
                    }
                }
            }
        }
    }

    fun create(template: PromptPreset, id: PresetId): Boolean = synchronized(lock) {
        if (saving) return false
        baseline = null
        current = template.detached().copy(id = id, revision = 1)
        identity = PresetDraftIdentity()
        uncertain = false
        publishChange()
        true
    }
    fun update(change: (PromptPreset) -> PromptPreset): Boolean = synchronized(lock) {
        if (saving) return false
        val original = current ?: return false
        val changed = change(original.detached())
        require(changed.id == original.id && changed.revision == original.revision)
        current = changed.detached()
        publishChange()
        true
    }
    fun apply(template: PromptPreset): Boolean {
        return update { it.configuredFrom(template) }
    }
    fun discard(): Boolean = synchronized(lock) {
        if (saving) return false
        baseline = null
        current = null
        identity = null
        uncertain = false
        publishChange()
        true
    }
    suspend fun save(): DraftSave {
        val (candidate, revision) = synchronized(lock) {
            if (saving) return DraftSave.Busy
            if (uncertain) return DraftSave.Failed(FailureCode.STORAGE_FAILED)
            val value = current ?: return DraftSave.Failed(FailureCode.INVALID_REQUEST)
            val invalid = PresetValidation.issues(value)
            if (invalid.isNotEmpty()) return DraftSave.Invalid(invalid)
            saving = true
            publishChange()
            value.detached() to baseline?.revision
        }
        try {
            return when (val result = repository.save(candidate, revision)) {
                is PresetWriteOutcome.Saved -> synchronized(lock) {
                    baseline = result.preset.detached()
                    current = result.preset.detached()
                    publishChange()
                    DraftSave.Saved(result.preset.detached())
                }
                PresetWriteOutcome.RevisionConflict -> DraftSave.Conflict
                is PresetWriteOutcome.Failed -> DraftSave.Failed(result.code)
                PresetWriteOutcome.Deleted -> DraftSave.Failed(FailureCode.STORAGE_FAILED)
            }
        } catch (cancelled: CancellationException) {
            synchronized(lock) { uncertain = true }
            throw cancelled
        } catch (_: Exception) {
            synchronized(lock) { uncertain = true }
            return DraftSave.Failed(FailureCode.STORAGE_FAILED)
        } finally {
            synchronized(lock) {
                saving = false
                publishChange()
            }
        }
    }
}

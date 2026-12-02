package org.example.qvackeyboard.settings

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.PresetRepository

/** A deferred navigation/confirmation refers to this exact request, never an action's display name. */
internal class EditorLoadRequest internal constructor()
internal sealed interface PresetEditorState {
    data object Idle : PresetEditorState
    data object Loading : PresetEditorState
    data class Ready(val request: EditorLoadRequest, val preset: PromptPreset) : PresetEditorState
    data object Missing : PresetEditorState
    data class Unavailable(val code: FailureCode) : PresetEditorState
}

/** One page-owned lookup for Actions, role shortcuts and intents. Never saves or creates an action. */
internal class PresetEditorLoader(private val repository: PresetRepository, private val owner: CoroutineScope) {
    private val mutableState = MutableStateFlow<PresetEditorState>(PresetEditorState.Idle)
    val state = mutableState.asStateFlow()
    private var latest: EditorLoadRequest? = null
    private var loading: Job? = null

    fun isCurrent(request: EditorLoadRequest): Boolean = owner.isActive && latest === request

    fun open(id: PresetId) {
        if (!owner.isActive) return
        val request = EditorLoadRequest().also { latest = it }
        loading?.cancel()
        mutableState.value = PresetEditorState.Loading
        loading = owner.launch {
            val next = try {
                when (val result = repository.get(id)) {
                    is Outcome.Failed -> PresetEditorState.Unavailable(result.code)
                    is Outcome.Success -> {
                        val preset = result.value
                        when {
                            preset == null -> PresetEditorState.Missing
                            preset.id != id -> PresetEditorState.Unavailable(FailureCode.INVALID_OUTPUT)
                            else -> PresetEditorState.Ready(request, preset.detached())
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { PresetEditorState.Unavailable(FailureCode.STORAGE_FAILED) }
            ensureActive()
            if (isCurrent(request)) mutableState.value = next
        }
    }
}

package org.example.qvackeyboard.settings

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.PresetRepository

internal sealed interface ActionListState {
    data object Loading : ActionListState
    data class Ready(val presets: List<PromptPreset>) : ActionListState
    data class Unavailable(val code: FailureCode) : ActionListState
}

/** Page-owned, UI-thread entry point. A late/cancelled reload cannot replace the current screen state. */
internal class ActionListPresenter(private val repository: PresetRepository, private val scope: CoroutineScope) {
    private val mutableState = MutableStateFlow<ActionListState>(ActionListState.Loading)
    val state = mutableState.asStateFlow()
    private var loading: Job? = null
    private var generation = 0L
    fun refresh() {
        val current = ++generation
        loading?.cancel()
        mutableState.value = ActionListState.Loading
        loading = scope.launch {
            val next = try {
                when (val result = repository.list()) {
                    is Outcome.Success -> ActionListState.Ready(result.value.map { it.detached() })
                    is Outcome.Failed -> ActionListState.Unavailable(result.code)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { ActionListState.Unavailable(FailureCode.STORAGE_FAILED) }
            ensureActive()
            if (current == generation) mutableState.value = next
        }
    }
}

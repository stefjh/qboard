package org.example.qvackeyboard.settings.panels

import org.example.qvackeyboard.core.LocalModelDescriptor

/** The visible index is authoritative. Rendering/initial callbacks must never save
 * a default over an explicit choice, and actions must not use a cached shadow selection. */
class ModelSelectionController(
    private val catalog: List<LocalModelDescriptor>,
    private val save: suspend (LocalModelDescriptor) -> Unit,
) {
    init { require(catalog.isNotEmpty()) }
    fun at(visiblePosition: Int): LocalModelDescriptor = catalog.getOrNull(visiblePosition)
        ?: throw IllegalStateException("No visible model selection")

    /** Only the explicit Use action persists a choice. Acquiring files uses [at]. */
    suspend fun confirm(visiblePosition: Int): LocalModelDescriptor {
        val selected = at(visiblePosition)
        save(selected)
        return selected
    }
}

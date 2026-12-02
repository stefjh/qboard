package org.example.qvackeyboard.settings

import org.example.qvackeyboard.core.ModelId

/** Android can return a document after a new page opens. Only the model that
 * launched the picker can receive it, and the outcome may be consumed once. */
internal class ModelDocumentPicker<Document : Any> {
    var requestedModel: ModelId? = null
        private set
    private data class Result<T>(val model: ModelId?, val document: T?)
    private var pending: Result<Document>? = null

    fun request(model: ModelId) { requestedModel = model }

    fun returned(accepted: Boolean, document: Document?) {
        pending = if (accepted) Result(requestedModel, document) else null
        requestedModel = null
    }

    fun deliver(accept: (ModelId, Document) -> Boolean): Boolean {
        val result = pending ?: return true
        pending = null
        val model = result.model ?: return false
        val document = result.document ?: return false
        return accept(model, document)
    }

    fun discardResult(): Boolean {
        val hadResult = pending != null
        pending = null
        return hadResult
    }
}

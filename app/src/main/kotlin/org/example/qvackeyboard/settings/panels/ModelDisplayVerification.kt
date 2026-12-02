package org.example.qvackeyboard.settings.panels

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.example.qvackeyboard.core.ModelId
import org.example.qvackeyboard.workflows.ModelInstallation

/** Foreground display evidence only. Inference verifies its own model file. */
internal class ModelDisplayVerification(private val check: suspend (ModelId) -> ModelInstallation) {
    var verified: ModelId? = null
        private set

    fun invalidate() { verified = null }

    suspend fun inspect(id: ModelId): ModelInstallation {
        invalidate()
        val result = check(id)
        currentCoroutineContext().ensureActive()
        if (result == ModelInstallation.VERIFIED) verified = id
        return result
    }
}

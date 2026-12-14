package org.example.qvackeyboard.runtime

/** Confirm exit without waiting for any work in the service process. */
internal class WorkerShutdown(
    private val detach: () -> Unit,
    private val confirmExit: suspend () -> Unit,
) {
    suspend fun stop(releaseClient: suspend () -> Unit) {
        detach()
        confirmExit()
        releaseClient()
    }
}

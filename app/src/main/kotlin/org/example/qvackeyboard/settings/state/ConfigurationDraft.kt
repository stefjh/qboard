package org.example.qvackeyboard.settings.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.example.qvackeyboard.core.*

/** Immutable values, one write at a time, and no replay after an uncertain write. Memory-only. */
internal class ConfigurationDraft<T>(initial: T, private var repair: Boolean = false,
    private val validate: (T) -> FailureCode? = { null }) {
    private val lock = Any()
    private var baseline = initial
    private var value = initial
    private var uncertainWrite = false
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    val uncertain get() = synchronized(lock) { uncertainWrite }
    val current get() = synchronized(lock) { value }
    val dirty get() = synchronized(lock) { repair || value != baseline }
    fun update(change: (T) -> T): Boolean = synchronized(lock) {
        if (mutableBusy.value) return false
        value = change(value); true
    }
    suspend fun save(write: suspend (T) -> Unit): Outcome<Unit> {
        val captured = synchronized(lock) {
            if (mutableBusy.value) return Outcome.Failed(FailureCode.RUNTIME_BUSY)
            if (uncertainWrite) return Outcome.Failed(FailureCode.STORAGE_FAILED)
            validate(value)?.let { return Outcome.Failed(it) }
            mutableBusy.value = true; value
        }
        try {
            write(captured)
            synchronized(lock) { baseline = captured; repair = false }
            return Outcome.Success(Unit)
        } catch (cancelled: CancellationException) { synchronized(lock) { uncertainWrite = true }; throw cancelled }
        catch (_: Exception) { synchronized(lock) { uncertainWrite = true }; return Outcome.Failed(FailureCode.STORAGE_FAILED) }
        finally { mutableBusy.value = false }
    }
}

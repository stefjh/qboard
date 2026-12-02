package org.example.qvackeyboard.runtime

import kotlinx.coroutines.CancellationException
import org.example.qvackeyboard.core.FailureCode

/** Public stage code only; never retain vendor exception bodies, input, URLs or causes. */
internal class RuntimeStepFailure(val code: FailureCode) : Exception(code.name)

internal suspend fun <T> runtimeStep(code: FailureCode, block: suspend () -> T): T = try {
    block()
} catch (cancelled: CancellationException) { throw cancelled }
catch (failure: RuntimeStepFailure) { throw failure }
catch (_: Exception) { throw RuntimeStepFailure(code) }

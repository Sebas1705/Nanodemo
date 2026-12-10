package es.sebas1705.nanodemo.domain.models

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs blocking I/O that coroutine cancellation cannot interrupt. If the caller is cancelled while [block] runs,
 * [abort] is called from another thread (closing a connection makes the blocked read throw) and the outcome is the
 * cancellation, not the I/O error that closing caused.
 */
suspend fun <T> abortOnCancel(abort: () -> Unit, block: suspend () -> T): T = coroutineScope {
    val done = AtomicBoolean(false)
    val guard = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!done.get()) abort()
        }
    }
    try {
        block()
    } catch (e: Exception) {
        ensureActive()
        throw e
    } finally {
        done.set(true)
        guard.cancel()
    }
}

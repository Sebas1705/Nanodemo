package es.sebas1705.nanodemo.domain.models

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AbortOnCancelTest {
    @Test
    fun `cancelling aborts a blocked call and ends as a cancellation`() = runBlocking {
        val closed = CountDownLatch(1)
        var outcome: Throwable? = null
        var releasedByAbort = false
        val job = launch(Dispatchers.IO) {
            try {
                abortOnCancel(abort = { closed.countDown() }) {
                    releasedByAbort = closed.await(10, TimeUnit.SECONDS)
                    throw IOException("socket closed")
                }
            } catch (e: Throwable) {
                outcome = e
                throw e
            }
        }
        delay(100)

        job.cancelAndJoin()

        assertTrue(releasedByAbort)
        assertTrue(outcome is CancellationException)
    }

    @Test
    fun `a call that ends on its own is not aborted`() = runBlocking {
        val aborts = AtomicInteger()

        assertEquals(7, abortOnCancel(abort = { aborts.incrementAndGet() }) { 7 })
        val failure = runCatching { abortOnCancel<Int>(abort = { aborts.incrementAndGet() }) { throw IOException("boom") } }

        assertEquals("boom", failure.exceptionOrNull()?.message)
        assertEquals(0, aborts.get())
    }
}

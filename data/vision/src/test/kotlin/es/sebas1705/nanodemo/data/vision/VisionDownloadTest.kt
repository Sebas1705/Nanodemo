package es.sebas1705.nanodemo.data.vision

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionDownloadTest {
    @Test
    fun `a valid header does not make a short response complete`() = runBlocking {
        val header = byteArrayOf(0, 0, 0, 0) + "TFL3".toByteArray()
        val output = ByteArrayOutputStream()
        val result = runCatching {
            copyModelResponse(32L, {}, { header.inputStream() }, { output })
        }
        assertTrue(isTfliteHeader(output.toByteArray()))
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `cancellation aborts a blocked model read`() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val disconnected = CountDownLatch(1)
        val stream = object : InputStream() {
            override fun read(): Int {
                reading.complete(Unit)
                check(disconnected.await(5, TimeUnit.SECONDS)) { "Read was never aborted" }
                throw IOException("Disconnected")
            }
        }
        val download = async(Dispatchers.IO) {
            copyModelResponse(10L, disconnected::countDown, { stream }, ::ByteArrayOutputStream)
        }
        withTimeout(2_000) {
            reading.await()
            download.cancel()
            download.join()
        }
        assertTrue(disconnected.count == 0L)
        assertTrue(runCatching { download.await() }.exceptionOrNull() is CancellationException)
    }
}

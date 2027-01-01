package es.sebas1705.nanodemo.data.vision

import es.sebas1705.nanodemo.domain.models.abortOnCancel
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Only a plain 200 carries the whole file. The request asks for no range, so a 206 (or any other success code) is not
 * the model that was asked for, however consistent its length looks.
 */
internal fun isWholeModelResponse(status: Int): Boolean = status == 200

/** Copies a model response and rejects incomplete bodies when the server advertised a length. */
internal suspend fun copyModelResponse(
    contentLength: Long,
    abort: () -> Unit,
    openInput: () -> InputStream,
    openOutput: () -> OutputStream,
    onProgress: suspend (Long) -> Unit = {},
): Unit = abortOnCancel(abort) {
    var copied = 0L
    openInput().use { input ->
        openOutput().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                currentCoroutineContext().ensureActive()
                output.write(buffer, 0, count)
                copied += count
                onProgress(copied)
            }
        }
    }
    currentCoroutineContext().ensureActive()
    if (contentLength >= 0L && copied != contentLength) {
        throw IOException("Expected $contentLength bytes, received $copied")
    }
}

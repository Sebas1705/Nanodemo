package es.sebas1705.nanodemo.domain.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorTextTest {
    @Test
    fun `an http error with a json body becomes status and message`() {
        val raw = "HTTP 503: {\n  \"error\": {\n    \"code\": 503,\n    \"message\": \"High demand.\\nTry \\\"later\\\".\",\n    \"status\": \"UNAVAILABLE\"\n  }\n}"
        assertEquals("HTTP 503: High demand. Try \"later\".", readableError(raw))
    }

    @Test
    fun `long messages are cut`() {
        val shown = readableError("HTTP 429: {\"message\":\"" + "quota ".repeat(200) + "\"}")
        assertTrue(shown.length < 300)
        assertTrue(shown.endsWith("…"))
    }

    @Test
    fun `a huge message does not overflow the stack`() {
        val shown = readableError("HTTP 400: {\"message\":\"" + "a\\n".repeat(100_000) + "\"}")
        assertTrue(shown.endsWith("…"))
    }

    @Test
    fun `an unterminated message stays as it is`() {
        val raw = "HTTP 500: {\"message\":\"cut off"
        assertEquals(raw, readableError(raw))
    }

    @Test
    fun `other errors stay as they are`() {
        for (raw in listOf("timeout", "HTTP 404 downloading the model", "HTTP 500: <html>oops</html>", "HTTP 500: {}")) {
            assertEquals(raw, readableError(raw))
        }
    }
}

package es.sebas1705.nanodemo.feature.lab.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateKeyRedactionTest {
    @Test
    fun `the full key beats overlapping matches and round trips`() {
        val labels = listOf("PRIVATE KEY", "RSA PRIVATE KEY", "EC PRIVATE KEY", "OPENSSH PRIVATE KEY",
            "ENCRYPTED PRIVATE KEY", "PGP PRIVATE KEY BLOCK")
        for (label in labels) {
            val text = "Before\r\n-----BEGIN $label-----\r\nhttps://example.com/?token=abc123\r\n" +
                "me@example.com\r\n-----END $label-----\r\nAfter"
            val result = PiiGateway.redact(text)
            assertEquals("Before\r\n<SECRET_1>\r\nAfter", result.redacted)
            assertEquals(PiiKind.SECRET, result.spans.single().kind)
            assertEquals(text, PiiGateway.rehydrate(result.redacted, result).text)
        }
    }

    @Test
    fun `escaped lines stop at the matching footer and preserve JSON`() {
        val text = """{"key":"-----BEGIN RSA PRIVATE KEY-----\r\nkey-body\r\n-----END RSA PRIVATE KEY-----","name":"demo"}"""
        val result = PiiGateway.redact(text)
        assertEquals("""{"key":"<SECRET_1>","name":"demo"}""", result.redacted)
        assertEquals(text, PiiGateway.rehydrate(result.redacted, result).text)
    }

    @Test
    fun `a mismatched footer does not end a truncated key`() {
        val text = "Key: -----BEGIN EC PRIVATE KEY-----\nbody\n-----END RSA PRIVATE KEY-----\nremaining-key-body"
        val result = PiiGateway.redact(text)
        assertEquals("Key: <SECRET_1>", result.redacted)
        assertTrue(PiiGateway.residual(result.redacted).isEmpty())
    }
}

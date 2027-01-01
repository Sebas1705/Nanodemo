package es.sebas1705.nanodemo.feature.lab.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A quoted secret is one value: nothing between the quotes may reach a cloud engine. */
class PiiQuotedSecretTest {

    private fun secrets(text: String) = PiiDetector.detect(text).filter { it.kind == PiiKind.SECRET }.map { it.value }

    /** Detects [value] as one datum, masks all of it and leaves nothing for the safety net to find. */
    private fun assertMasked(text: String, value: String) {
        assertEquals("value in: $text", listOf(value), secrets(text))
        val redaction = PiiGateway.redact(text)
        assertEquals(text.replace(value, "<SECRET_1>"), redaction.redacted)
        assertEquals("residual in: ${redaction.redacted}", emptyList<PiiMatch>(), PiiGateway.residual(redaction.redacted))
        assertEquals(text, PiiGateway.rehydrate(redaction.redacted, redaction).text)
    }

    private fun assertClean(text: String) = assertEquals("expected no secret in: $text", emptyList<String>(), secrets(text))

    @Test
    fun `double single typographic and back quotes with spaces`() {
        assertMasked("password = \"correct horse battery staple\"", "correct horse battery staple")
        assertMasked("password = 'correct horse battery staple'", "correct horse battery staple")
        assertMasked("password: “correct horse battery” and more", "correct horse battery")
        assertMasked("password: ‘correct horse battery’ and more", "correct horse battery")
        assertMasked("contraseña: «caballo correcto grapa» y sigo", "caballo correcto grapa")
        assertMasked("contraseña: „caballo correcto grapa“ y sigo", "caballo correcto grapa")
        assertMasked("password = `correct horse battery`", "correct horse battery")
    }

    @Test
    fun `a short first word does not hide the rest`() {
        assertMasked("password: \"my dog eats 2 shoes\"", "my dog eats 2 shoes")
    }

    @Test
    fun `escaped quotes stay inside the value`() {
        assertMasked("""password = "he said \"open sesame\" twice"""", """he said \"open sesame\" twice""")
        assertMasked("""password = 'it\'s a long secret'""", """it\'s a long secret""")
        assertMasked("password: 'it''s a long secret'", "it''s a long secret")
        assertMasked("password: 'it's a long secret'", "it's a long secret")
        assertMasked("""body={\"password\": \"open sesame now\"}""", "open sesame now")
    }

    @Test
    fun `an unclosed quote masks the rest of the line`() {
        assertMasked("password: \"open sesame now", "open sesame now")
        assertMasked("password: “open sesame now\nWhat is the capital of France?", "open sesame now")
        assertMasked("clave = 'abre 1 sesamo\nhola", "abre 1 sesamo")
    }

    @Test
    fun `a quoted value may continue on the next line`() {
        assertMasked("password: \"open sesame\n  and close\"", "open sesame\n  and close")
    }

    @Test
    fun `json and yaml styles`() {
        assertMasked("{\"user\": \"ana\", \"password\": \"open sesame now\"}", "open sesame now")
        assertMasked("{\"apiKey\":\"ab cd 12 ef\",\"n\":1}", "ab cd 12 ef")
        assertMasked("{\"secret\": \"open sesame now\"}", "open sesame now")
        assertMasked("db:\n  password: \"open sesame now\"\n  port: 5432", "open sesame now")
        assertMasked("- secret_key: 'open sesame now'", "open sesame now")
    }

    @Test
    fun `other operators`() {
        assertMasked("password := \"open sesame now\"", "open sesame now")
        assertMasked("'password' => 'open sesame now'", "open sesame now")
        assertMasked("if (password == \"open sesame now\")", "open sesame now")
    }

    @Test
    fun `spanish and english keywords including keys`() {
        listOf(
            "passwd", "pwd", "passphrase", "contraseña", "CONTRASEÑA", "contrasena", "api key", "API_KEY", "apikey",
            "secret", "client_secret", "secret_key", "access_key", "private_key", "access token", "auth_token", "token",
            "clave", "clave de api", "clave secreta", "clave de acceso",
        ).forEach { assertMasked("$it = \"open sesame now\"", "open sesame now") }
    }

    @Test
    fun `prefixed names`() {
        assertMasked("DB_PASSWORD=\"open sesame now\"", "open sesame now")
        assertMasked("export OPENAI_API_KEY='ab cd 12 ef'", "ab cd 12 ef")
        assertMasked("DB_PASSWORD=hunter2!", "hunter2!")
    }

    @Test
    fun `an address link or provider key inside the quotes does not split the value`() {
        assertMasked("password: \"mail me ana@example.com ok\"", "mail me ana@example.com ok")
        assertMasked("password: \"see https://x.example.com/a?token=abcd1234 now\"", "see https://x.example.com/a?token=abcd1234 now")
        assertMasked("secret: \"sk-proj-AbCdEfGhIjKlMnOpQrStUvWx and more\"", "sk-proj-AbCdEfGhIjKlMnOpQrStUvWx and more")
        assertMasked("password: \"my card 4111 1111 1111 1111\"", "my card 4111 1111 1111 1111")
    }

    @Test
    fun `an already masked text is not flagged again`() {
        listOf("password: hunter2!", "password: \"<SECRET_1>\"", "token=<SECRET_12>", "api_key = <URL_1>")
            .forEach { assertEquals(it, emptyList<PiiMatch>(), PiiGateway.residual(PiiGateway.redact(it).redacted)) }
        assertEquals(listOf("<SECRET_1> plus the rest"), secrets("password: \"<SECRET_1> plus the rest\""))
    }

    @Test
    fun `ordinary quoted text is not flagged`() {
        assertClean("He said \"open the window, please\" and left.")
        assertClean("Tradúceme \"Buenos días a todos\" al inglés.")
        assertClean("password: \"required\"")
        assertClean("The secret: 'eat more vegetables'")
        assertClean("La clave: \"ser constante\"")
        assertClean("La clave: \"Ser constante, siempre.\"")
        assertClean("el token: “una unidad de texto”")
        assertClean("the password field says \"open sesame now\"")
        assertClean("password: \"\"")
        assertClean("password: \"ab c\"")
    }

    // No time limits here: they depend on how busy the machine is. Instead the characters read are counted, which
    // is the same everywhere and grows far past the budget as soon as a scan backtracks or turns quadratic.

    @Test
    fun `long and hostile input is read a bounded number of times`() {
        val words = "a ".repeat(10_000)
        assertEquals(listOf(words), secretsWithinBudget("password: \"$words\""))
        assertEquals(1, secretsWithinBudget("password: \"$words").size)
        listOf(
            "password: \"".repeat(2_000),
            "password: \"open\n".repeat(1_250),
            "password: \"" + "\\".repeat(20_000),
            "password" + " ".repeat(20_000) + "x",
            "api ".repeat(2_500) + "password: \"" + "''".repeat(5_000),
        ).forEach { secretsWithinBudget(it) }
    }

    @Test(expected = ReadBudgetExceeded::class)
    fun `the read budget stops a backtracking expression`() {
        val text = "a".repeat(40)
        Regex("(.*a){12}b").find(CountingText(text, budget = READS_PER_CHAR * text.length))
    }

    private fun secretsWithinBudget(text: String): List<String> =
        PiiDetector.detect(CountingText(text, budget = READS_PER_CHAR * text.length))
            .filter { it.kind == PiiKind.SECRET }
            .map { it.value }

    private companion object {
        /** The detectors read each character up to about 300 times today; a runaway scan needs thousands. */
        const val READS_PER_CHAR = 1_000L
    }
}

private class ReadBudgetExceeded(message: String) : AssertionError(message)

/** Counts how many characters are read and gives up past [budget], so a runaway scan fails instead of hanging. */
private class CountingText(private val text: String, private val budget: Long) : CharSequence {
    private var reads = 0L

    override val length: Int get() = text.length

    override fun get(index: Int): Char {
        if (++reads > budget) throw ReadBudgetExceeded("read more than $budget characters of a text of $length")
        return text[index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = text.substring(startIndex, endIndex)

    override fun toString(): String = text
}

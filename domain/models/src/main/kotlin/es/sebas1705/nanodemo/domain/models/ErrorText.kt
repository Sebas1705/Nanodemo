package es.sebas1705.nanodemo.domain.models

private val HTTP_JSON = Regex("^(HTTP \\d{3}):\\s*[\\[{]")
private val MESSAGE_KEY = Regex("\"message\"\\s*:\\s*\"")
private const val MAX_ERROR_CHARS = 280

/**
 * What a person should read of a backend error: an HTTP error with a JSON body becomes its status and message. Other
 * texts are returned unchanged. Only for display: retry logic reads the raw error.
 */
fun readableError(raw: String): String {
    val status = HTTP_JSON.find(raw)?.groupValues?.get(1) ?: return raw
    val key = MESSAGE_KEY.find(raw) ?: return raw
    val message = jsonString(raw, key.range.last + 1)?.replace(Regex("\\s+"), " ")?.trim() ?: return raw
    val short = if (message.length > MAX_ERROR_CHARS) message.take(MAX_ERROR_CHARS).trimEnd() + "…" else message
    return "$status: $short"
}

/**
 * The JSON string that starts at [from], unescaped, or null if it never closes. Read by hand: a regular expression
 * over it recurses once per character and overflows the stack on a long message.
 */
private fun jsonString(text: String, from: Int): String? {
    val out = StringBuilder()
    var i = from
    while (i < text.length) {
        when (val c = text[i]) {
            '"' -> return out.toString()
            '\\' -> {
                val escaped = text.getOrNull(++i) ?: return null
                out.append(if (escaped == 'n') ' ' else escaped)
            }
            else -> out.append(c)
        }
        i++
    }
    return null
}

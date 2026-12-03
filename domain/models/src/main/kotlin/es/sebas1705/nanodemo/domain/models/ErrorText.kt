package es.sebas1705.nanodemo.domain.models

private val HTTP_JSON = Regex("^(HTTP \\d{3}):\\s*[\\[{]")
private val JSON_MESSAGE = Regex("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
private val JSON_ESCAPE = Regex("\\\\(.)")
private const val MAX_ERROR_CHARS = 280

/**
 * What a person should read of a backend error: an HTTP error with a JSON body becomes its status and message. Other
 * texts are returned unchanged. Only for display: retry logic reads the raw error.
 */
fun readableError(raw: String): String {
    val status = HTTP_JSON.find(raw)?.groupValues?.get(1) ?: return raw
    val escaped = JSON_MESSAGE.find(raw)?.groupValues?.get(1) ?: return raw
    val message = JSON_ESCAPE.replace(escaped) { if (it.groupValues[1] == "n") " " else it.groupValues[1] }
        .replace(Regex("\\s+"), " ")
        .trim()
    val short = if (message.length > MAX_ERROR_CHARS) message.take(MAX_ERROR_CHARS).trimEnd() + "…" else message
    return "$status: $short"
}

package es.sebas1705.nanodemo.domain.models

/** Extra output tokens granted to cloud models for their hidden reasoning; observed use is a few hundred. */
const val CLOUD_REASONING_HEADROOM = 2_048

/**
 * The output limit to send to a cloud model so that [GenerationConfig.maxOutputTokens] stays room for the answer.
 * Cloud Gemini counts its reasoning against the limit, so sending the requested value as is cuts short answers off
 * (or leaves them empty). The visible answer may therefore run somewhat past the requested length.
 */
fun cloudOutputLimit(requested: Int?): Int? = requested?.let { it + CLOUD_REASONING_HEADROOM }

package es.sebas1705.nanodemo.feature.lab.vision

/** Mean, spread and median of repeated latency samples in milliseconds. */
data class LatencyStats(val count: Int, val meanMs: Double, val minMs: Long, val maxMs: Long, val medianMs: Double)

/** `null` for an empty list; otherwise the usual summary (the median of an even count is the mean of the middle two). */
fun latencyStats(samples: List<Long>): LatencyStats? {
    if (samples.isEmpty()) return null
    val sorted = samples.sorted()
    val mid = sorted.size / 2
    val median = if (sorted.size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
    return LatencyStats(sorted.size, sorted.average(), sorted.first(), sorted.last(), median)
}

/** How many times slower `slow` is than `fast`; `null` when either is not positive so no division by zero reaches the UI. */
fun slowdown(slowMs: Long, fastMs: Long): Double? =
    if (slowMs <= 0L || fastMs <= 0L) null else slowMs.toDouble() / fastMs

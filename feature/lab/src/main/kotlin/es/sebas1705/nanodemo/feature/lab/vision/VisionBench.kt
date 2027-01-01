package es.sebas1705.nanodemo.feature.lab.vision

import es.sebas1705.nanodemo.domain.models.ChatMessage
import es.sebas1705.nanodemo.domain.models.GenerationConfig
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.Role
import es.sebas1705.nanodemo.domain.models.readableError
import es.sebas1705.nanodemo.feature.lab.trace.StepExecutor
import kotlinx.coroutines.withTimeoutOrNull

/** Turns a [Scene] into an image of `side` x `side` pixels the engines can read. */
fun interface SceneRenderer {
    suspend fun render(scene: Scene, side: Int, name: String): VisionFrame
}

/** Image sides offered: tiny, medium and large uploads of the same scene. */
val BENCH_SIDES = listOf(256, 512, 1024)

data class VisionBenchSample(
    val tier: InferenceTier,
    val side: Int,
    val taskId: String,
    val score: Double,
    val latencyMs: Long,
    val tokens: Int,
    val uploadBytes: Long,
    val answer: String,
    val error: String? = null,
) {
    val passed: Boolean get() = error == null && score >= 0.999
}

/** One engine at one resolution, over every task it ran. Latency and upload average only the answered tasks. */
data class VisionBenchRow(
    val tier: InferenceTier,
    val side: Int,
    val total: Int,
    val passed: Int,
    val errors: Int,
    val meanScore: Double,
    val meanLatencyMs: Long,
    val meanUploadBytes: Long,
)

fun summarize(samples: List<VisionBenchSample>): List<VisionBenchRow> =
    samples.groupBy { it.tier to it.side }
        .map { (key, group) ->
            val answered = group.filter { it.error == null }
            VisionBenchRow(
                tier = key.first,
                side = key.second,
                total = group.size,
                passed = group.count { it.passed },
                errors = group.size - answered.size,
                // Errors are not wrong answers: the score is the quality of what the model did answer.
                meanScore = if (answered.isEmpty()) 0.0 else answered.sumOf { it.score } / answered.size,
                meanLatencyMs = if (answered.isEmpty()) 0L else answered.sumOf { it.latencyMs } / answered.size,
                meanUploadBytes = group.sumOf { it.uploadBytes } / group.size,
            )
        }
        .sortedWith(compareBy({ it.tier.ordinal }, { it.side }))

private fun csvCell(value: String): String = "\"" + value.replace("\"", "\"\"").replace('\n', ' ') + "\""

/** One line per sample, for a spreadsheet. */
fun toCsv(samples: List<VisionBenchSample>): String = buildString {
    appendLine("tier,side,task,score,passed,latency_ms,tokens,upload_bytes,error,answer")
    for (s in samples) {
        appendLine(
            listOf(
                s.tier.name, s.side.toString(), s.taskId, s.score.toString(), s.passed.toString(), s.latencyMs.toString(),
                s.tokens.toString(), s.uploadBytes.toString(), csvCell(s.error?.let(::readableError).orEmpty()), csvCell(s.answer),
            ).joinToString(","),
        )
    }
}

/**
 * Every selected engine answers every scene at every selected size, one request at a time so timings are comparable.
 * A failure or timeout is recorded and the run goes on.
 */
class VisionBenchRunner(
    private val executor: StepExecutor,
    private val renderer: SceneRenderer,
    private val timeoutMs: Long = 240_000L, // room for a rate-limit wait and its retries
    private val tasks: List<VisionTask> = VisionTasks.all,
) {
    fun requestCount(tiers: Int, sides: Int): Int = tiers * sides * tasks.size

    suspend fun run(
        tiers: List<InferenceTier>,
        sides: List<Int>,
        onProgress: (done: Int, total: Int, tier: InferenceTier?, taskId: String?) -> Unit = { _, _, _, _ -> },
        onSample: (VisionBenchSample) -> Unit = {},
    ): List<VisionBenchSample> {
        val total = requestCount(tiers.size, sides.size)
        val samples = mutableListOf<VisionBenchSample>()
        for (tier in tiers) {
            for (side in sides) {
                for (task in tasks) {
                    onProgress(samples.size, total, tier, task.id)
                    val frame = renderer.render(task.scene, side, "${task.id}-$side")
                    val sample = runOne(tier, side, task, frame)
                    samples += sample
                    onSample(sample)
                }
            }
        }
        onProgress(samples.size, total, null, null)
        return samples
    }

    private suspend fun runOne(tier: InferenceTier, side: Int, task: VisionTask, frame: VisionFrame): VisionBenchSample {
        val result = withTimeoutOrNull(timeoutMs) {
            executor.run(tier, listOf(ChatMessage(Role.USER, task.prompt, frame.uri)), GenerationConfig(temperature = 0f, maxOutputTokens = 200)) {}
        }
        val failure = when {
            result == null -> "timeout"
            !result.ok -> result.error ?: "error"
            else -> null
        }
        return VisionBenchSample(
            tier = tier,
            side = side,
            taskId = task.id,
            score = if (failure == null) task.checker.score(result!!.text) else 0.0,
            latencyMs = result?.metric?.totalDurationMs ?: 0L,
            tokens = result?.metric?.responseTokens ?: 0,
            uploadBytes = frame.uploadBytes,
            answer = result?.text.orEmpty().take(200),
            error = failure,
        )
    }
}

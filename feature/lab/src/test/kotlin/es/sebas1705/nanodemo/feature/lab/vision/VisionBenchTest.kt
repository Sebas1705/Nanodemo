package es.sebas1705.nanodemo.feature.lab.vision

import es.sebas1705.nanodemo.domain.models.ChatMessage
import es.sebas1705.nanodemo.domain.models.GenerationConfig
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.StepResult
import es.sebas1705.nanodemo.feature.lab.trace.StepExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private fun task(id: String) = VisionTasks.all.first { it.id == id }

class VisionTasksTest {
    @Test
    fun `ids are unique`() {
        assertEquals(VisionTasks.all.size, VisionTasks.all.map { it.id }.toSet().size)
    }

    @Test
    fun `the counting scene really has the expected number of red circles`() {
        val circles = task("count-red").scene.items.filterIsInstance<SceneItem.Shape>()
            .filter { it.kind == ShapeKind.CIRCLE && it.color == SceneColor.RED }
        assertEquals(5, circles.size)
        assertTrue(task("count-red").checker.score(circles.size.toString()) >= 1.0)
    }

    @Test
    fun `the leftmost shape of the spatial scene is the square`() {
        val leftmost = task("spatial").scene.items.filterIsInstance<SceneItem.Shape>().minBy { it.x }
        assertEquals(ShapeKind.SQUARE, leftmost.kind)
    }

    @Test
    fun `the tallest chart bar is the expected letter`() {
        assertEquals("C", VisionTasks.CHART_HEIGHTS.maxBy { it.value }.key)
    }

    @Test
    fun `the receipt lines add up to its total`() {
        val cents = task("receipt").scene.items.filterIsInstance<SceneItem.Label>()
            .mapNotNull { Regex("(\\d+),(\\d\\d)$").find(it.text) }
            .map { it.groupValues[1].toInt() * 100 + it.groupValues[2].toInt() }
        assertEquals(cents.last(), cents.dropLast(1).sum())
        assertTrue(task("receipt").checker.score("6,50") >= 1.0)
    }

    @Test
    fun `everything fits inside the canvas`() {
        for (t in VisionTasks.all) {
            for (item in t.scene.items) {
                when (item) {
                    is SceneItem.Shape -> {
                        val half = item.size / 2
                        assertTrue(t.id, item.x - half >= 0f && item.x + half <= 1f && item.y - half >= 0f && item.y + half <= 1f)
                    }
                    // Monospaced glyphs advance about 0.6 of the text size.
                    is SceneItem.Label -> assertTrue("${t.id}: ${item.text}", item.x + item.text.length * 0.61f * item.size <= 1f && item.y <= 1f)
                    is SceneItem.Bar -> assertTrue(t.id, item.left >= 0f && item.right <= 1f && item.top >= 0f && item.bottom <= 1f)
                }
            }
        }
    }

    @Test
    fun `wrong answers do not pass`() {
        assertTrue(task("sum").checker.score("43") < 1.0)
        assertTrue(task("color").checker.score("rojo") < 1.0)
        assertTrue(task("chart").checker.score("B") < 1.0)
    }
}

class VisionBenchRunnerTest {
    private val renderer = SceneRenderer { _, side, _ -> FakeFrame("scene", uploadBytes = side.toLong()) }
    private val tasks = listOf(task("sum"), task("color"))

    @Test
    fun `runs every engine size and task and summarises them`() = runBlocking {
        val executor = RecordingExecutor(listOf("42"))
        val runner = VisionBenchRunner(executor, renderer, tasks = tasks)
        val progress = mutableListOf<Int>()

        val samples = runner.run(listOf(InferenceTier.CLOUD_GEMINI), listOf(256, 1024), onProgress = { done, _, _, _ -> progress += done })

        assertEquals(runner.requestCount(1, 2), samples.size)
        assertEquals(listOf(0, 1, 2, 3, 4), progress)
        val rows = summarize(samples)
        assertEquals(listOf(256, 1024), rows.map { it.side })
        assertEquals(1, rows[0].passed) // "42" answers the sum and not the colour
        assertEquals(1024L, rows[1].meanUploadBytes)
    }

    @Test
    fun `errors and timeouts are recorded and do not stop the run`() = runBlocking {
        var calls = 0
        val executor = object : StepExecutor {
            override suspend fun run(tier: InferenceTier, messages: List<ChatMessage>, config: GenerationConfig, onPartial: (String) -> Unit): StepResult {
                if (calls++ == 0) return StepResult("", null, error = "503")
                delay(5_000)
                return StepResult("verde", null)
            }
        }

        val samples = VisionBenchRunner(executor, renderer, timeoutMs = 20, tasks = tasks).run(listOf(InferenceTier.CLOUD_GEMINI), listOf(512))

        assertEquals(listOf("503", "timeout"), samples.map { it.error })
        assertFalse(samples.any { it.passed })
        val row = summarize(samples).single()
        assertEquals(2, row.errors)
        assertEquals(0.0, row.meanScore, 0.0)
        assertEquals(0L, row.meanLatencyMs)
    }

    @Test
    fun `csv quotes answers with commas quotes and line breaks`() {
        val sample = VisionBenchSample(InferenceTier.CLOUD_GEMINI, 512, "sum", 1.0, 10, 3, 99, "son \"42\",\nclaro")
        val lines = toCsv(listOf(sample)).trim().lines()
        assertEquals(2, lines.size)
        assertTrue(lines[1].endsWith("\"son \"\"42\"\", claro\""))
    }
}

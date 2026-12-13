package es.sebas1705.nanodemo.feature.lab.vision

import es.sebas1705.nanodemo.data.vision.VisionLabel
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.StepKind
import es.sebas1705.nanodemo.feature.lab.trace.PipelineRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun photo(number: Int, text: FloatArray?, image: FloatArray? = text) =
    IndexedPhoto(number, FakeFrame("p$number", uploadBytes = 100), "label$number", image, text)

private val CAT_PHOTO = photo(1, floatArrayOf(1f, 0f))
private val CAR_PHOTO = photo(2, floatArrayOf(0f, 1f))
private val KITTEN_PHOTO = photo(3, floatArrayOf(0.9f, 0.1f))
private val ALL = listOf(CAT_PHOTO, CAR_PHOTO, KITTEN_PHOTO)

class PhotoRankingTest {
    @Test
    fun `text ranking returns the closest first and skips photos without vector`() {
        val hits = rankByText(ALL + photo(4, null), floatArrayOf(1f, 0f), k = 5)
        assertEquals(listOf(1, 3, 2), hits.map { it.photo.number })
    }

    @Test
    fun `similarity never returns the example itself`() {
        assertEquals(listOf(3), rankBySimilarity(ALL, CAT_PHOTO, k = 1).map { it.photo.number })
        assertTrue(rankBySimilarity(ALL, photo(9, null), k = 2).isEmpty())
    }

    @Test
    fun `citations keep only photos that were sent`() {
        assertEquals(listOf(3, 1), citedNumbers("See [3] and [1], also [3] and [8].", listOf(1, 3)))
    }
}

class PhotoRagRunnerTest {
    private val port = FakePort(scene = listOf(VisionLabel("tabby", 0.7f))).also { it.vectorOf = { floatArrayOf(1f) } }

    private fun runner(executor: RecordingExecutor, vectors: TextVectors, pipeline: PipelineRunner = PipelineRunner(executor)) =
        PhotoRagRunner(pipeline, port, vectors)

    @Test
    fun `indexing turns local labels into a description and vectors`() = runBlocking {
        val indexed = runner(RecordingExecutor(), { floatArrayOf(2f) }).index(1, FakeFrame("a", 10))
        assertEquals("tabby", indexed.description)
        assertNotNull(indexed.imageVector)
        assertNotNull(indexed.textVector)
    }

    @Test
    fun `only the retrieved photos are sent`() = runBlocking {
        val executor = RecordingExecutor(listOf("A cat in [1]."))
        val report = runner(executor, { floatArrayOf(1f, 0f) }).ask(ALL, "cat?", InferenceTier.CLOUD_GEMINI, k = 2, rewrite = false, compareWithAll = false)

        assertEquals(listOf(1, 3), report.retrieved!!.sent)
        assertEquals(listOf(1), report.retrieved!!.cited)
        assertNull(report.everything)
        assertEquals(1, executor.calls)
        assertTrue(executor.prompts.single().contains("[3] label3"))
        assertFalse(executor.prompts.single().contains("label2"))
    }

    @Test
    fun `rewrite changes the searched query and the baseline sends everything`() = runBlocking {
        val executor = RecordingExecutor(listOf("a cat", "[1]", "[2]"))
        val searched = mutableListOf<String>()
        val pipeline = PipelineRunner(executor)
        val report = runner(executor, { searched += it; floatArrayOf(1f, 0f) }, pipeline)
            .ask(ALL, "¿hay un gato?", InferenceTier.CLOUD_GEMINI, k = 1, rewrite = true, compareWithAll = true)

        assertEquals("a cat", report.searchQuery)
        assertFalse(report.rewriteFailed)
        assertEquals(listOf("a cat"), searched)
        assertEquals(listOf(1), report.retrieved!!.sent)
        assertEquals(listOf(1, 2, 3), report.everything!!.sent)
        assertTrue(report.everything!!.uploadedBytes > report.retrieved!!.uploadedBytes)
        // The question itself, not the search query, is what the model answers.
        assertTrue(executor.prompts[1].contains("¿hay un gato?"))
        assertEquals(StepKind.PLAN, pipeline.recorder.trace.value.steps.first().kind)
    }

    @Test
    fun `a failed rewrite searches the question as typed and says so`() = runBlocking {
        val executor = RecordingExecutor(listOf("", "No cat."))
        val report = runner(executor, { floatArrayOf(1f, 0f) }).ask(ALL, "¿gato?", InferenceTier.CLOUD_GEMINI, k = 1, rewrite = true, compareWithAll = false)

        assertTrue(report.rewriteFailed)
        assertEquals("¿gato?", report.searchQuery)
        assertEquals("No cat.", report.retrieved!!.answer)
    }

    @Test
    fun `without the text model nothing is sent`() = runBlocking {
        val executor = RecordingExecutor()
        val report = runner(executor, { null }).ask(ALL, "cat?", InferenceTier.CLOUD_GEMINI, k = 2, rewrite = false, compareWithAll = true)

        assertEquals(EnglishPhotoRagTexts.noTextModel(), report.failure)
        assertEquals(0, executor.calls)
    }

    @Test
    fun `search by example calls no model`() = runBlocking {
        val executor = RecordingExecutor()
        val hits = runner(executor, { null }).similar(ALL, CAR_PHOTO, k = 2)
        assertEquals(2, hits.size)
        assertEquals(0, executor.calls)
    }
}

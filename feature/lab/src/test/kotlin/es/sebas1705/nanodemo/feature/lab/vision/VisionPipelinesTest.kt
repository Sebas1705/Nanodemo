package es.sebas1705.nanodemo.feature.lab.vision

import android.net.Uri
import es.sebas1705.nanodemo.data.vision.NormBox
import es.sebas1705.nanodemo.data.vision.Timed
import es.sebas1705.nanodemo.data.vision.VisionDetection
import es.sebas1705.nanodemo.data.vision.VisionLabel
import es.sebas1705.nanodemo.domain.models.ChatMessage
import es.sebas1705.nanodemo.domain.models.GenerationConfig
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.StepKind
import es.sebas1705.nanodemo.domain.models.StepResult
import es.sebas1705.nanodemo.domain.models.StepStatus
import es.sebas1705.nanodemo.feature.lab.trace.PipelineRunner
import es.sebas1705.nanodemo.feature.lab.trace.StepExecutor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A frame without pixels: only its size in bytes and an id matter to the pipelines. */
internal class FakeFrame(val id: String, override val uploadBytes: Long, override val width: Int = 100, override val height: Int = 100) : VisionFrame {
    override val uri: Uri? = null
}

internal class FakePort(
    var objects: List<VisionDetection>? = emptyList(),
    var faces: List<VisionDetection>? = emptyList(),
    /** Faces the detector still finds on a mosaicked frame. */
    var facesAfterMosaic: List<VisionDetection> = emptyList(),
    var scene: List<VisionLabel>? = emptyList(),
) : VisionPort {
    var vectorOf: (VisionFrame) -> FloatArray? = { null }
    val crops = mutableListOf<NormBox>()
    val mosaics = mutableListOf<List<NormBox>>()

    override suspend fun detectObjects(frame: VisionFrame) = objects?.let { Timed(it, 12L) }
    override suspend fun detectFaces(frame: VisionFrame): Timed<List<VisionDetection>>? {
        val list = if ((frame as? FakeFrame)?.id?.startsWith("mosaic") == true) facesAfterMosaic else faces
        return list?.let { Timed(it, 5L) }
    }
    override suspend fun classify(frame: VisionFrame) = scene?.let { Timed(it, 8L) }
    override suspend fun embed(frame: VisionFrame): Timed<FloatArray>? = vectorOf(frame)?.let { Timed(it, 3L) }
    override suspend fun crop(frame: VisionFrame, box: NormBox, margin: Float): VisionFrame {
        crops += box
        return FakeFrame("crop", uploadBytes = 10_000)
    }
    override suspend fun contactSheet(frames: List<VisionFrame>, numbers: List<Int>): VisionFrame =
        FakeFrame("sheet", uploadBytes = 1_000L * frames.size)
    override suspend fun mosaic(frame: VisionFrame, boxes: List<NormBox>): VisionFrame {
        mosaics += boxes
        return FakeFrame("mosaic", uploadBytes = 50_000)
    }
}

/** Records every request and answers with the next scripted text. */
internal class RecordingExecutor(private val answers: List<String> = listOf("ok")) : StepExecutor {
    val prompts = mutableListOf<String>()
    var calls = 0
    override suspend fun run(tier: InferenceTier, messages: List<ChatMessage>, config: GenerationConfig, onPartial: (String) -> Unit): StepResult {
        prompts += messages.last().text
        val text = answers[minOf(calls, answers.lastIndex)]
        calls++
        return StepResult(text = text, metric = null)
    }
}

private fun det(label: String, score: Float, box: NormBox) = VisionDetection(label, score, box)

private val CAT = det("cat", 0.9f, NormBox(0.1f, 0.1f, 0.4f, 0.4f))
private val SOFA = det("couch", 0.8f, NormBox(0f, 0.3f, 1f, 1f))
private val PERSON = det("person", 0.85f, NormBox(0.5f, 0.1f, 0.8f, 0.9f))
private val FACE = det("face", 0.95f, NormBox(0.55f, 0.1f, 0.7f, 0.3f))

class PickRegionTest {
    @Test
    fun `empty detections give no region`() {
        assertNull(pickRegion(emptyList(), "what is it?"))
    }

    @Test
    fun `a label mentioned in the question wins over a bigger object`() {
        assertEquals(CAT, pickRegion(listOf(SOFA, CAT), "What colour is the cat?"))
    }

    @Test
    fun `without a mention the most prominent object wins`() {
        // the couch is lower scored but far larger: 0.8 * sqrt(0.7) beats 0.9 * sqrt(0.09)
        assertEquals(SOFA, pickRegion(listOf(CAT, SOFA), "What is in the picture?"))
    }
}

class HybridRunnerTest {
    private val tier = InferenceTier.CLOUD_GEMINI

    private fun harness(port: VisionPort, executor: StepExecutor): Pair<HybridRunner, PipelineRunner> {
        val pipeline = PipelineRunner(executor)
        return HybridRunner(pipeline, port) to pipeline
    }

    @Test
    fun `crop strategy sends only the crop and uploads far fewer bytes than the full photo`() = runBlocking {
        val port = FakePort(objects = listOf(CAT, SOFA), scene = listOf(VisionLabel("living room", 0.7f)))
        val executor = RecordingExecutor()
        val (hybrid, _) = harness(port, executor)
        val frame = FakeFrame("full", uploadBytes = 400_000)

        val analysis = hybrid.analyse(frame)
        val full = hybrid.run(HybridStrategy.FULL_IMAGE, frame, "What colour is the cat?", tier, analysis)
        val crop = hybrid.run(HybridStrategy.CROP, frame, "What colour is the cat?", tier, analysis)

        assertEquals(listOf(CAT.box), port.crops)
        assertEquals("cat", crop.region)
        assertFalse(crop.fellBack)
        assertTrue(crop.uploadedBytes < full.uploadedBytes)
        assertTrue(crop.savingsVs(full) > 0.9)
        assertEquals(analysis.objectsMs, crop.localMs)
        assertTrue(executor.prompts.last().contains("cat"))
    }

    @Test
    fun `crop falls back to the whole photo when nothing is detected`() = runBlocking {
        val port = FakePort(objects = emptyList())
        val (hybrid, pipeline) = harness(port, RecordingExecutor())
        val frame = FakeFrame("full", uploadBytes = 400_000)

        val analysis = hybrid.analyse(frame)
        val crop = hybrid.run(HybridStrategy.CROP, frame, "What is it?", tier, analysis)

        assertTrue(crop.fellBack)
        assertTrue(port.crops.isEmpty())
        assertTrue(crop.uploadedBytes >= 400_000)
        assertTrue(pipeline.recorder.trace.value.steps.any { it.status == StepStatus.SKIPPED })
    }

    @Test
    fun `text only strategy uploads no pixels and puts the detections in the prompt`() = runBlocking {
        val port = FakePort(objects = listOf(CAT), scene = listOf(VisionLabel("tabby", 0.6f)))
        val executor = RecordingExecutor()
        val (hybrid, _) = harness(port, executor)
        val frame = FakeFrame("full", uploadBytes = 400_000)

        val analysis = hybrid.analyse(frame)
        val text = hybrid.run(HybridStrategy.TEXT_ONLY, frame, "What is here?", tier, analysis)

        assertTrue(text.uploadedBytes < 1_000)
        assertTrue(executor.prompts.last().contains("cat 90%"))
        assertTrue(executor.prompts.last().contains("tabby 60%"))
        assertEquals(analysis.objectsMs + analysis.sceneMs, text.localMs)
    }

    @Test
    fun `missing models are reported and the strategies still run`() = runBlocking {
        val port = FakePort(objects = null, scene = null)
        val (hybrid, _) = harness(port, RecordingExecutor())
        val analysis = hybrid.analyse(FakeFrame("full", 1_000))
        assertTrue(analysis.detectorMissing)
        assertTrue(analysis.classifierMissing)
        assertTrue(hybrid.run(HybridStrategy.TEXT_ONLY, FakeFrame("full", 1_000), "q", tier, analysis).ok)
    }

    @Test
    fun `local steps are recorded as vision steps in the trace`() = runBlocking {
        val (hybrid, pipeline) = harness(FakePort(objects = listOf(CAT)), RecordingExecutor())
        hybrid.analyse(FakeFrame("full", 1_000))
        assertTrue(pipeline.recorder.trace.value.steps.all { it.kind == StepKind.VISION })
    }
}

class PrivacyRunnerTest {
    private val tier = InferenceTier.CLOUD_GEMINI

    private fun harness(port: VisionPort, executor: StepExecutor): PrivacyRunner = PrivacyRunner(PipelineRunner(executor), port)

    @Test
    fun `regions to hide are faces only or faces plus people`() {
        assertEquals(listOf(FACE.box), regionsToHide(listOf(FACE), listOf(PERSON, CAT), HideMode.FACES))
        assertEquals(listOf(FACE.box, PERSON.box), regionsToHide(listOf(FACE), listOf(PERSON, CAT), HideMode.FACES_AND_PEOPLE))
    }

    @Test
    fun `faces are hidden and the check passes when none is left`() = runBlocking {
        val port = FakePort(faces = listOf(FACE))
        val executor = RecordingExecutor(listOf("a person smiles", "a person at a table"))
        val report = harness(port, executor).run(FakeFrame("full", 400_000), tier, HideMode.FACES, compareWithOriginal = true)

        assertEquals(1, report.facesFound)
        assertEquals(1, report.hiddenRegions)
        assertEquals(listOf(listOf(FACE.box)), port.mosaics)
        assertEquals(0, report.facesRemaining)
        assertTrue(report.verified)
        assertEquals("a person smiles", report.redactedAnswer)
        assertEquals("a person at a table", report.originalAnswer)
        assertEquals(2, executor.calls)
    }

    @Test
    fun `when a face is still found after hiding nothing is sent`() = runBlocking {
        val port = FakePort(faces = listOf(FACE), facesAfterMosaic = listOf(FACE))
        val executor = RecordingExecutor()
        val report = harness(port, executor).run(FakeFrame("full", 1_000), tier, HideMode.FACES, compareWithOriginal = true)
        assertEquals(1, report.facesRemaining)
        assertFalse(report.verified)
        assertTrue(report.blocked)
        assertEquals(0, executor.calls)
    }

    @Test
    fun `people mode without the object detector sends nothing`() = runBlocking {
        val executor = RecordingExecutor()
        val port = FakePort(faces = listOf(FACE), objects = null)
        val report = harness(port, executor).run(FakeFrame("full", 1_000), tier, HideMode.FACES_AND_PEOPLE, compareWithOriginal = true)
        assertTrue(report.modelMissing)
        assertEquals(0, executor.calls)
    }

    @Test
    fun `without comparison only one model call is made`() = runBlocking {
        val executor = RecordingExecutor()
        val report = harness(FakePort(faces = listOf(FACE)), executor).run(FakeFrame("full", 1_000), tier, HideMode.FACES, compareWithOriginal = false)
        assertEquals(1, executor.calls)
        assertNull(report.originalAnswer)
    }

    @Test
    fun `no faces means nothing is hidden and the original frame is sent`() = runBlocking {
        val port = FakePort(faces = emptyList())
        val report = harness(port, RecordingExecutor()).run(FakeFrame("full", 1_000), tier, HideMode.FACES, compareWithOriginal = false)
        assertTrue(port.mosaics.isEmpty())
        assertEquals(0, report.hiddenRegions)
        assertTrue(report.verified)
        assertEquals(report.originalBytes, report.redactedBytes)
    }

    @Test
    fun `a missing face model stops before any model call`() = runBlocking {
        val executor = RecordingExecutor()
        val report = harness(FakePort(faces = null), executor).run(FakeFrame("full", 1_000), tier, HideMode.FACES, compareWithOriginal = true)
        assertTrue(report.modelMissing)
        assertFalse(report.verified)
        assertEquals(0, executor.calls)
    }

    @Test
    fun `people mode also runs the object detector`() = runBlocking {
        val port = FakePort(faces = listOf(FACE), objects = listOf(PERSON, CAT))
        val report = harness(port, RecordingExecutor()).run(FakeFrame("full", 1_000), tier, HideMode.FACES_AND_PEOPLE, compareWithOriginal = false)
        assertEquals(1, report.peopleFound)
        assertEquals(2, report.hiddenRegions)
    }
}

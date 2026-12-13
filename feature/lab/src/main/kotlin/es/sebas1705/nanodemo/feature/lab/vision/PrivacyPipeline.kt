package es.sebas1705.nanodemo.feature.lab.vision

import es.sebas1705.nanodemo.data.vision.NormBox
import es.sebas1705.nanodemo.data.vision.VisionDetection
import es.sebas1705.nanodemo.data.vision.mosaicRegion
import es.sebas1705.nanodemo.domain.models.ChatMessage
import es.sebas1705.nanodemo.domain.models.GenerationConfig
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.Role
import es.sebas1705.nanodemo.domain.models.StepKind
import es.sebas1705.nanodemo.feature.lab.trace.LocalOutcome
import es.sebas1705.nanodemo.feature.lab.trace.PipelineRunner

/** What the privacy filter hides before the photo leaves the phone. */
enum class HideMode {
    /** Only faces. */
    FACES,

    /** Faces and every detected person, including bodies seen from behind. */
    FACES_AND_PEOPLE,
}

/** Outcome of one run of the image privacy filter. */
data class PrivacyReport(
    val facesFound: Int,
    val peopleFound: Int,
    val hiddenRegions: Int,
    val facesRemaining: Int,
    /** People detected outside the mosaic coverage threshold. */
    val peopleRemaining: Int,
    val originalBytes: Long,
    val redactedBytes: Long,
    val detectMs: Long,
    val redactedAnswer: String?,
    val redactedError: String?,
    /** `null` when the comparison with the unfiltered photo was not requested. */
    val originalAnswer: String?,
    val originalError: String?,
    /** The photo the model received, so the screen can show exactly what left the phone. */
    val redacted: VisionFrame?,
    val modelMissing: Boolean,
) {
    val verified: Boolean get() = !modelMissing && !blocked

    /** Verification found a face or a person with too little mosaic coverage. */
    val blocked: Boolean get() = !modelMissing && (facesRemaining > 0 || peopleRemaining > 0)
}

interface PrivacyTexts {
    fun stepFaces(): String
    fun stepPeople(): String
    fun stepMosaic(): String
    fun stepVerify(): String
    fun stepAnswerRedacted(): String
    fun stepAnswerOriginal(): String
    fun facesDetail(count: Int, ms: Long): String
    fun mosaicDetail(regions: Int, before: String, after: String): String
    fun verifyDetail(facesRemaining: Int, peopleRemaining: Int): String
    fun noModels(): String
    fun notSent(): String
    fun prompt(): String
}

object EnglishPrivacyTexts : PrivacyTexts {
    override fun stepFaces() = "Detect faces"
    override fun stepPeople() = "Detect people"
    override fun stepMosaic() = "Hide regions"
    override fun stepVerify() = "Verify nothing is left"
    override fun stepAnswerRedacted() = "Answer on the filtered photo"
    override fun stepAnswerOriginal() = "Answer on the original photo"
    override fun facesDetail(count: Int, ms: Long) = "$count in $ms ms"
    override fun mosaicDetail(regions: Int, before: String, after: String) = "$regions regions, $before -> $after"
    override fun verifyDetail(facesRemaining: Int, peopleRemaining: Int) =
        "Remaining faces: $facesRemaining · Insufficiently hidden people: $peopleRemaining"
    override fun noModels() = "A detection model this mode needs is not downloaded"
    override fun notSent() = "A face or insufficiently hidden person is still detected"
    override fun prompt() = "Describe this photo in two sentences. Mention how many people you can see."
}

/** The regions to hide for `mode`: every face, plus every `person` detection when `mode` asks for it. */
fun regionsToHide(faces: List<VisionDetection>, objects: List<VisionDetection>, mode: HideMode): List<NormBox> {
    val people = if (mode == HideMode.FACES_AND_PEOPLE) objects.filter { it.label.equals("person", ignoreCase = true) } else emptyList()
    return (faces + people).map { it.box }
}

/** Tests the union of the hidden rectangles so overlapping mosaics count only once. */
internal fun NormBox.isMostlyHidden(regions: List<NormBox>): Boolean {
    if (area <= 0f) return false
    val intersections = regions.map { region ->
        NormBox(maxOf(left, region.left), maxOf(top, region.top), minOf(right, region.right), minOf(bottom, region.bottom))
    }.filter { it.area > 0f }
    val edges = intersections.flatMap { listOf(it.left, it.right) }.distinct().sorted()
    val covered = edges.zipWithNext().sumOf { (start, end) ->
        val spans = intersections.filter { it.left <= start && it.right >= end }.sortedBy { it.top }
        var bottomEdge = top
        var height = 0f
        for (span in spans) {
            height += (span.bottom - maxOf(bottomEdge, span.top)).coerceAtLeast(0f)
            bottomEdge = maxOf(bottomEdge, span.bottom)
        }
        ((end - start) * height).toDouble()
    }
    return covered >= area * 0.8f
}

/** Mosaics detections on the phone and verifies the filtered photo before asking the model. */
class PrivacyRunner(
    private val runner: PipelineRunner,
    private val port: VisionPort,
    private val texts: PrivacyTexts = EnglishPrivacyTexts,
) {
    suspend fun run(frame: VisionFrame, tier: InferenceTier, mode: HideMode, compareWithOriginal: Boolean): PrivacyReport {
        val faces = runner.local(StepKind.VISION, texts.stepFaces()) {
            val r = port.detectFaces(frame)
            LocalOutcome(r, r?.value?.describe() ?: texts.noModels(), r?.let { texts.facesDetail(it.value.size, it.inferenceMs) })
        } ?: return missingModel(frame)

        val people = if (mode == HideMode.FACES_AND_PEOPLE) {
            runner.local(StepKind.VISION, texts.stepPeople()) {
                val r = port.detectPeople(frame)
                LocalOutcome(r, r?.value?.describe() ?: texts.noModels(), r?.let { texts.facesDetail(it.value.size, it.inferenceMs) })
            } ?: return missingModel(frame)
        } else null
        val objects = people?.value.orEmpty()
        val boxes = regionsToHide(faces.value, objects, mode)

        val redacted = runner.local(StepKind.REDACT, texts.stepMosaic(), input = "${boxes.size}") {
            val out = if (boxes.isEmpty()) frame else port.mosaic(frame, boxes)
            LocalOutcome(out, detail = texts.mosaicDetail(boxes.size, formatBytes(frame.uploadBytes), formatBytes(out.uploadBytes)))
        }

        val (facesRemaining, peopleRemaining) = runner.local<Pair<Int, Int>?>(StepKind.VALIDATE, texts.stepVerify()) {
            val remainingFaces = if (boxes.isEmpty()) 0 else port.detectFaces(redacted)?.value?.size
            val remainingPeople = if (mode == HideMode.FACES_AND_PEOPLE) {
                val regions = boxes.map { it.mosaicRegion(frame.width, frame.height) }
                port.detectPeople(redacted)?.value?.count { !it.box.isMostlyHidden(regions) }
            } else 0
            if (remainingFaces == null || remainingPeople == null) {
                LocalOutcome(null, detail = texts.noModels())
            } else {
                LocalOutcome(remainingFaces to remainingPeople, detail = texts.verifyDetail(remainingFaces, remainingPeople))
            }
        } ?: return missingModel(frame)

        val report = PrivacyReport(
            facesFound = faces.value.size,
            peopleFound = objects.size,
            hiddenRegions = boxes.size,
            facesRemaining = facesRemaining,
            peopleRemaining = peopleRemaining,
            originalBytes = frame.uploadBytes,
            redactedBytes = redacted.uploadBytes,
            detectMs = faces.inferenceMs + (people?.inferenceMs ?: 0L),
            redactedAnswer = null,
            redactedError = null,
            originalAnswer = null,
            originalError = null,
            redacted = redacted,
            modelMissing = false,
        )
        if (report.blocked) {
            runner.recorder.skip(StepKind.GENERATE, texts.stepAnswerRedacted(), texts.notSent(), tier)
            return report
        }

        val redactedResult = runner.generate(
            kind = StepKind.GENERATE,
            title = texts.stepAnswerRedacted(),
            tier = tier,
            messages = listOf(ChatMessage(Role.USER, texts.prompt(), redacted.uri)),
            config = GenerationConfig(maxOutputTokens = 160),
        )
        val originalResult = if (compareWithOriginal) {
            runner.generate(
                kind = StepKind.GENERATE,
                title = texts.stepAnswerOriginal(),
                tier = tier,
                messages = listOf(ChatMessage(Role.USER, texts.prompt(), frame.uri)),
                config = GenerationConfig(maxOutputTokens = 160),
            )
        } else null

        return report.copy(
            redactedAnswer = redactedResult.text.takeIf { redactedResult.ok },
            redactedError = redactedResult.error,
            originalAnswer = originalResult?.text?.takeIf { originalResult.ok },
            originalError = originalResult?.error,
        )
    }

    private fun missingModel(frame: VisionFrame) = PrivacyReport(
        facesFound = 0, peopleFound = 0, hiddenRegions = 0, facesRemaining = 0, peopleRemaining = 0,
        originalBytes = frame.uploadBytes, redactedBytes = 0L, detectMs = 0L,
        redactedAnswer = null, redactedError = texts.noModels(), originalAnswer = null, originalError = null,
        redacted = null, modelMissing = true,
    )
}

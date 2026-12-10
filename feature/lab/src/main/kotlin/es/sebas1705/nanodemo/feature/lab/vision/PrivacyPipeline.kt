package es.sebas1705.nanodemo.feature.lab.vision

import es.sebas1705.nanodemo.data.vision.NormBox
import es.sebas1705.nanodemo.data.vision.VisionDetection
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
    /** Faces still detected after hiding; zero means the filter did its job. */
    val facesRemaining: Int,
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
    val verified: Boolean get() = !modelMissing && facesRemaining == 0

    /** The check still found a face, so neither photo was sent to the model. */
    val blocked: Boolean get() = !modelMissing && facesRemaining > 0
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
    fun verifyDetail(remaining: Int): String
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
    override fun verifyDetail(remaining: Int) = if (remaining == 0) "no face detected after hiding" else "$remaining faces still detected"
    override fun noModels() = "A detection model this mode needs is not downloaded"
    override fun notSent() = "A face is still detected: nothing is sent"
    override fun prompt() = "Describe this photo in two sentences. Mention how many people you can see."
}

/** The regions to hide for `mode`: every face, plus every `person` detection when `mode` asks for it. */
fun regionsToHide(faces: List<VisionDetection>, objects: List<VisionDetection>, mode: HideMode): List<NormBox> {
    val people = if (mode == HideMode.FACES_AND_PEOPLE) objects.filter { it.label.equals("person", ignoreCase = true) } else emptyList()
    return (faces + people).map { it.box }
}

/**
 * Image privacy as a pipeline step in front of a cloud model: find the faces (and optionally the people) on the
 * phone, replace them with a mosaic, check with the same detector that none survives, and only then ask the model.
 * If a needed model is missing or a face is still found, nothing is sent. The check cannot find a face the detector
 * missed in the first place.
 * It can also ask the model about the untouched photo, to show what the filter changes in the answer.
 */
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
                val r = port.detectObjects(frame)
                LocalOutcome(r, r?.value?.filter { it.label.equals("person", true) }?.describe() ?: texts.noModels(), r?.let { "${it.inferenceMs} ms" })
            } ?: return missingModel(frame)
        } else null
        val objects = people?.value.orEmpty()
        val boxes = regionsToHide(faces.value, objects, mode)

        val redacted = runner.local(StepKind.REDACT, texts.stepMosaic(), input = "${boxes.size}") {
            val out = if (boxes.isEmpty()) frame else port.mosaic(frame, boxes)
            LocalOutcome(out, detail = texts.mosaicDetail(boxes.size, formatBytes(frame.uploadBytes), formatBytes(out.uploadBytes)))
        }

        val remaining = runner.local(StepKind.VALIDATE, texts.stepVerify()) {
            val again = if (boxes.isEmpty()) faces.value.size else port.detectFaces(redacted)?.value?.size
            LocalOutcome(again, detail = again?.let(texts::verifyDetail) ?: texts.noModels())
        } ?: return missingModel(frame)

        val report = PrivacyReport(
            facesFound = faces.value.size,
            peopleFound = objects.count { it.label.equals("person", true) },
            hiddenRegions = boxes.size,
            facesRemaining = remaining,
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
        // Without hiding anything there is nothing the check could add: a photo with no faces goes through.
        if (remaining > 0) {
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
        facesFound = 0, peopleFound = 0, hiddenRegions = 0, facesRemaining = 0,
        originalBytes = frame.uploadBytes, redactedBytes = 0L, detectMs = 0L,
        redactedAnswer = null, redactedError = texts.noModels(), originalAnswer = null, originalError = null,
        redacted = null, modelMissing = true,
    )
}

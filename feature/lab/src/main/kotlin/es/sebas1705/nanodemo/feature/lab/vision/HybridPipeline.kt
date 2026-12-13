package es.sebas1705.nanodemo.feature.lab.vision

import androidx.annotation.StringRes
import es.sebas1705.nanodemo.data.vision.VisionDetection
import es.sebas1705.nanodemo.data.vision.VisionLabel
import es.sebas1705.nanodemo.domain.models.ChatMessage
import es.sebas1705.nanodemo.domain.models.GenerationConfig
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.Role
import es.sebas1705.nanodemo.domain.models.StepKind
import es.sebas1705.nanodemo.feature.lab.R
import es.sebas1705.nanodemo.feature.lab.trace.LocalOutcome
import es.sebas1705.nanodemo.feature.lab.trace.PipelineRunner
import kotlin.math.sqrt

/** The three ways of letting a language model answer a question about a photo that the experiment compares. */
enum class HybridStrategy(@StringRes val label: Int, @StringRes val description: Int) {
    /** The whole photo goes to the model: the baseline. */
    FULL_IMAGE(R.string.hybrid_strategy_full, R.string.hybrid_strategy_full_desc),

    /** A local detector finds the relevant object and only that crop goes to the model. */
    CROP(R.string.hybrid_strategy_crop, R.string.hybrid_strategy_crop_desc),

    /** Local models describe the photo as text; the language model never sees a pixel. */
    TEXT_ONLY(R.string.hybrid_strategy_text, R.string.hybrid_strategy_text_desc),
}

/** What the local models found in the photo; shared by the strategies that need it so it is computed once. */
data class LocalAnalysis(
    val objects: List<VisionDetection>,
    val scene: List<VisionLabel>,
    val objectsMs: Long,
    val sceneMs: Long,
    val detectorMissing: Boolean,
    val classifierMissing: Boolean,
)

/** Result of one strategy. `uploadedBytes` is what leaves the phone: image bytes plus the prompt text. */
data class HybridResult(
    val strategy: HybridStrategy,
    val answer: String,
    val error: String?,
    val uploadedBytes: Long,
    val localMs: Long,
    val modelMs: Long,
    val tokens: Int?,
    /** The crop strategy found nothing to crop and sent the whole photo instead. */
    val fellBack: Boolean = false,
    val region: String? = null,
    /** The image the model received (the whole photo or the crop); `null` when no pixels were sent. */
    val sentFrame: VisionFrame? = null,
) {
    val ok: Boolean get() = error == null
    val totalMs: Long get() = localMs + modelMs

    /** How much less than `baseline` this strategy uploads, as a fraction (0.9 = 90 % less); 0 when it is not smaller. */
    fun savingsVs(baseline: HybridResult): Double =
        if (baseline.uploadedBytes <= 0L) 0.0 else (1.0 - uploadedBytes.toDouble() / baseline.uploadedBytes).coerceAtLeast(0.0)
}

/** Text the pipeline produces outside Compose; the Android build answers from string resources. */
interface HybridTexts {
    fun stepObjects(): String
    fun stepScene(): String
    fun stepCrop(): String
    fun stepAnswer(strategy: HybridStrategy): String
    fun objectsDetail(count: Int, ms: Long): String
    fun cropDetail(label: String, widthPx: Int, heightPx: Int, bytes: String): String
    fun cropFallback(): String
    fun noModels(): String
    fun fullPrompt(question: String): String
    fun cropPrompt(question: String, region: String, objects: String): String
    fun textPrompt(question: String, objects: String, scene: String): String
}

object EnglishHybridTexts : HybridTexts {
    override fun stepObjects() = "Detect objects"
    override fun stepScene() = "Classify the scene"
    override fun stepCrop() = "Crop the region"
    override fun stepAnswer(strategy: HybridStrategy) = "Answer (${strategy.name.lowercase()})"
    override fun objectsDetail(count: Int, ms: Long) = "$count objects in $ms ms"
    override fun cropDetail(label: String, widthPx: Int, heightPx: Int, bytes: String) = "$label, ${widthPx}x$heightPx px, $bytes"
    override fun cropFallback() = "Nothing to crop: the whole photo is sent"
    override fun noModels() = "The detection models are not downloaded"
    override fun fullPrompt(question: String) = question
    override fun cropPrompt(question: String, region: String, objects: String) =
        "The image is a crop of a larger photo, showing: $region. A detector found in the full photo: $objects. Question: $question"
    override fun textPrompt(question: String, objects: String, scene: String) =
        "You cannot see the photo, but local vision models describe it. Objects: $objects. Scene: $scene. Question: $question"
}

/**
 * Picks the detection a question is about: the one whose label the question mentions, else the one that is most
 * prominent (confident and large). `null` when nothing was detected.
 */
fun pickRegion(detections: List<VisionDetection>, question: String): VisionDetection? {
    if (detections.isEmpty()) return null
    val q = question.lowercase()
    val mentioned = detections.filter { d -> d.label.lowercase().replace('_', ' ').let { it.isNotBlank() && it in q } }
    val pool = mentioned.ifEmpty { detections }
    return pool.maxByOrNull { it.score * sqrt(it.box.area) }
}

/**
 * Compares sending a photo to a language model whole, as a detector-chosen crop, or as text only. All strategies
 * share one local analysis, and every step lands in the pipeline's trace.
 */
class HybridRunner(
    private val runner: PipelineRunner,
    private val port: VisionPort,
    private val texts: HybridTexts = EnglishHybridTexts,
) {
    suspend fun analyse(frame: VisionFrame): LocalAnalysis {
        val objects = runner.local(StepKind.VISION, texts.stepObjects()) {
            val r = port.detectObjects(frame)
            LocalOutcome(r, r?.value?.describe() ?: texts.noModels(), r?.let { texts.objectsDetail(it.value.size, it.inferenceMs) })
        }
        val scene = runner.local(StepKind.VISION, texts.stepScene()) {
            val r = port.classify(frame)
            LocalOutcome(r, r?.value?.describeLabels() ?: texts.noModels(), r?.let { "${it.inferenceMs} ms" })
        }
        return LocalAnalysis(
            objects = objects?.value.orEmpty(),
            scene = scene?.value.orEmpty(),
            objectsMs = objects?.inferenceMs ?: 0L,
            sceneMs = scene?.inferenceMs ?: 0L,
            detectorMissing = objects == null,
            classifierMissing = scene == null,
        )
    }

    suspend fun run(
        strategy: HybridStrategy,
        frame: VisionFrame,
        question: String,
        tier: InferenceTier,
        analysis: LocalAnalysis,
    ): HybridResult = when (strategy) {
        HybridStrategy.FULL_IMAGE -> ask(strategy, frame, texts.fullPrompt(question), tier, localMs = 0L, region = null, fellBack = false)
        HybridStrategy.CROP -> crop(frame, question, tier, analysis)
        HybridStrategy.TEXT_ONLY -> textOnly(question, tier, analysis)
    }

    private suspend fun crop(frame: VisionFrame, question: String, tier: InferenceTier, analysis: LocalAnalysis): HybridResult {
        val target = pickRegion(analysis.objects, question)
        if (target == null) {
            runner.recorder.skip(StepKind.VISION, texts.stepCrop(), texts.cropFallback())
            return ask(HybridStrategy.CROP, frame, texts.fullPrompt(question), tier, analysis.objectsMs, region = null, fellBack = true)
        }
        val cropped = runner.local(StepKind.VISION, texts.stepCrop(), input = target.label) {
            val c = port.crop(frame, target.box, CROP_MARGIN)
            LocalOutcome(c, detail = texts.cropDetail(target.label, c.width, c.height, formatBytes(c.uploadBytes)))
        }
        val prompt = texts.cropPrompt(question, target.label, analysis.objects.describe())
        return ask(HybridStrategy.CROP, cropped, prompt, tier, analysis.objectsMs, region = target.label, fellBack = false)
    }

    private suspend fun textOnly(question: String, tier: InferenceTier, analysis: LocalAnalysis): HybridResult {
        val prompt = texts.textPrompt(question, analysis.objects.describe().ifBlank { "-" }, analysis.scene.describeLabels().ifBlank { "-" })
        return ask(HybridStrategy.TEXT_ONLY, frame = null, prompt = prompt, tier = tier, localMs = analysis.objectsMs + analysis.sceneMs, region = null, fellBack = false)
    }

    private suspend fun ask(
        strategy: HybridStrategy,
        frame: VisionFrame?,
        prompt: String,
        tier: InferenceTier,
        localMs: Long,
        region: String?,
        fellBack: Boolean,
    ): HybridResult {
        val result = runner.generate(
            kind = StepKind.GENERATE,
            title = texts.stepAnswer(strategy),
            tier = tier,
            messages = listOf(ChatMessage(Role.USER, prompt, frame?.uri)),
            config = GenerationConfig(maxOutputTokens = 200),
        )
        return HybridResult(
            strategy = strategy,
            answer = result.text,
            error = result.error,
            uploadedBytes = (frame?.uploadBytes ?: 0L) + prompt.toByteArray().size,
            localMs = localMs,
            modelMs = result.metric?.totalDurationMs ?: 0L,
            tokens = result.metric?.responseTokens,
            fellBack = fellBack,
            region = region,
            sentFrame = frame,
        )
    }

    private companion object {
        const val CROP_MARGIN = 0.15f
    }
}

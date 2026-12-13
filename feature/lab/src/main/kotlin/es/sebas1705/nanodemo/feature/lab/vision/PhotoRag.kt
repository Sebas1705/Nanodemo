package es.sebas1705.nanodemo.feature.lab.vision

import es.sebas1705.nanodemo.data.vision.cosine
import es.sebas1705.nanodemo.domain.models.ChatMessage
import es.sebas1705.nanodemo.domain.models.GenerationConfig
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.Role
import es.sebas1705.nanodemo.domain.models.StepKind
import es.sebas1705.nanodemo.feature.lab.trace.LocalOutcome
import es.sebas1705.nanodemo.feature.lab.trace.PipelineRunner

/** The text embedding model as visual RAG needs it; `null` means the model is missing or failed. */
fun interface TextVectors {
    suspend fun embed(text: String): FloatArray?
}

/**
 * One photo of the visual index: what the local models saw in it, as text (`description`) and as two vectors, one of
 * the pixels (to search by example photo) and one of the description (to search by words).
 */
class IndexedPhoto(
    val number: Int,
    val frame: VisionFrame,
    val description: String,
    val imageVector: FloatArray?,
    val textVector: FloatArray?,
)

data class PhotoHit(val photo: IndexedPhoto, val score: Double)

/** Best `k` photos by cosine similarity of the description with the query vector. */
fun rankByText(photos: List<IndexedPhoto>, query: FloatArray, k: Int): List<PhotoHit> =
    photos.mapNotNull { p -> p.textVector?.let { PhotoHit(p, cosine(query, it)) } }.sortedByDescending { it.score }.take(k)

/** Best `k` photos that look like `example`, which is never returned itself. */
fun rankBySimilarity(photos: List<IndexedPhoto>, example: IndexedPhoto, k: Int): List<PhotoHit> {
    val query = example.imageVector ?: return emptyList()
    return photos.filter { it.number != example.number }
        .mapNotNull { p -> p.imageVector?.let { PhotoHit(p, cosine(query, it)) } }
        .sortedByDescending { it.score }
        .take(k)
}

/** "[2] dog 91%; scene: golden retriever 60%" lines, so the model can cite photos by number. */
fun catalogue(photos: List<IndexedPhoto>): String = photos.joinToString("\n") { "[${it.number}] ${it.description}" }

/** Photo numbers the answer cites as `[n]` that exist in what was sent. */
fun citedNumbers(answer: String, sent: List<Int>): List<Int> =
    Regex("\\[(\\d+)]").findAll(answer).mapNotNull { it.groupValues[1].toIntOrNull() }.filter { it in sent }.distinct().toList()

data class PhotoAnswer(
    val sent: List<Int>,
    val sheet: VisionFrame?,
    val answer: String,
    val error: String?,
    val uploadedBytes: Long,
    val modelMs: Long,
    val tokens: Int?,
    val cited: List<Int>,
)

data class PhotoRagReport(
    /** The query actually searched for (after rewriting, if it ran). */
    val searchQuery: String,
    val hits: List<PhotoHit>,
    val retrieved: PhotoAnswer?,
    val everything: PhotoAnswer?,
    /** Set when nothing could be retrieved (missing model or empty index). */
    val failure: String? = null,
    /** A rewrite was asked for and gave nothing, so the question was searched as typed. */
    val rewriteFailed: Boolean = false,
)

/** Texts the pipeline writes into the trace and sends to models; Android uses string resources. */
interface PhotoRagTexts {
    fun stepIndex(number: Int): String
    fun stepRewrite(): String
    fun stepRetrieve(): String
    fun stepSheet(): String
    fun stepAnswerRetrieved(): String
    fun stepAnswerAll(): String
    fun retrieveDetail(hits: String): String
    fun sheetDetail(count: Int, bytes: String): String
    fun noTextModel(): String
    fun nothingFound(): String
    fun nothingSeen(): String
    fun rewritePrompt(question: String): String
    fun answerPrompt(question: String, catalogue: String): String
}

object EnglishPhotoRagTexts : PhotoRagTexts {
    override fun stepIndex(number: Int) = "Index photo $number"
    override fun stepRewrite() = "Rewrite the query"
    override fun stepRetrieve() = "Retrieve photos"
    override fun stepSheet() = "Build the contact sheet"
    override fun stepAnswerRetrieved() = "Answer over the retrieved photos"
    override fun stepAnswerAll() = "Answer over all photos"
    override fun retrieveDetail(hits: String) = "best: $hits"
    override fun sheetDetail(count: Int, bytes: String) = "$count photos, $bytes"
    override fun noTextModel() = "The text embedding model is not downloaded"
    override fun nothingFound() = "No photo could be retrieved"
    override fun nothingSeen() = "nothing recognised"
    override fun rewritePrompt(question: String) = "Write a short English description of the photo that would answer this. Do not add details the question does not mention. Only the description: $question"
    override fun answerPrompt(question: String, catalogue: String) =
        "The image is a contact sheet of numbered photos. Local models saw:\n$catalogue\nAnswer and cite photos as [n]. Question: $question"
}

/**
 * Retrieval-augmented generation over photos: each photo is indexed on the phone, a question retrieves the closest
 * ones, and only a contact sheet of those goes to the model. The same question over every photo is the baseline.
 */
class PhotoRagRunner(
    private val runner: PipelineRunner,
    private val port: VisionPort,
    private val vectors: TextVectors,
    private val texts: PhotoRagTexts = EnglishPhotoRagTexts,
) {
    suspend fun index(number: Int, frame: VisionFrame): IndexedPhoto =
        runner.local(StepKind.VISION, texts.stepIndex(number)) {
            val objects = port.detectObjects(frame)?.value?.map { it.label }.orEmpty()
            val scene = port.classify(frame)?.value?.take(SCENE_LABELS)?.map { it.label }.orEmpty()
            val description = (objects + scene).distinct().joinToString(", ").ifBlank { texts.nothingSeen() }
            val photo = IndexedPhoto(number, frame, description, port.embed(frame)?.value, vectors.embed(description))
            LocalOutcome(photo, output = description)
        }

    /** Search by words. `rewrite` asks the engine to turn the question into the English the local labels are in. */
    suspend fun ask(
        photos: List<IndexedPhoto>,
        question: String,
        tier: InferenceTier,
        k: Int,
        rewrite: Boolean,
        compareWithAll: Boolean,
    ): PhotoRagReport {
        var query = question
        var rewriteFailed = false
        if (rewrite) {
            val r = runner.generate(StepKind.PLAN, texts.stepRewrite(), tier, listOf(ChatMessage(Role.USER, texts.rewritePrompt(question))), GenerationConfig(maxOutputTokens = 250))
            if (r.ok && r.text.isNotBlank()) query = r.text.trim() else rewriteFailed = true
        }
        var missingModel = false
        val hits = runner.local(StepKind.RETRIEVE, texts.stepRetrieve(), input = query) {
            val vector = vectors.embed(query)
            missingModel = vector == null
            val found = if (vector == null) emptyList() else rankByText(photos, vector, k)
            LocalOutcome(found, detail = if (vector == null) texts.noTextModel() else texts.retrieveDetail(describeHits(found)))
        }
        if (hits.isEmpty()) return PhotoRagReport(query, hits, null, null, if (missingModel) texts.noTextModel() else texts.nothingFound(), rewriteFailed)
        val retrieved = answer(hits.map { it.photo }, question, tier, texts.stepAnswerRetrieved())
        val everything = if (compareWithAll) answer(photos, question, tier, texts.stepAnswerAll()) else null
        return PhotoRagReport(query, hits, retrieved, everything, rewriteFailed = rewriteFailed)
    }

    /** Search by example: purely local, no model call. */
    suspend fun similar(photos: List<IndexedPhoto>, example: IndexedPhoto, k: Int): List<PhotoHit> =
        runner.local(StepKind.RETRIEVE, texts.stepRetrieve(), input = "[${example.number}]") {
            val found = rankBySimilarity(photos, example, k)
            LocalOutcome(found, detail = texts.retrieveDetail(describeHits(found)))
        }

    private suspend fun answer(photos: List<IndexedPhoto>, question: String, tier: InferenceTier, title: String): PhotoAnswer {
        val sheet = runner.local(StepKind.VISION, texts.stepSheet()) {
            val s = port.contactSheet(photos.map { it.frame }, photos.map { it.number })
            LocalOutcome(s, detail = texts.sheetDetail(photos.size, formatBytes(s.uploadBytes)))
        }
        val prompt = texts.answerPrompt(question, catalogue(photos))
        val result = runner.generate(StepKind.GENERATE, title, tier, listOf(ChatMessage(Role.USER, prompt, sheet.uri)), GenerationConfig(maxOutputTokens = 250))
        val numbers = photos.map { it.number }
        return PhotoAnswer(
            sent = numbers,
            sheet = sheet,
            answer = result.text,
            error = result.error,
            uploadedBytes = sheet.uploadBytes + prompt.toByteArray().size,
            modelMs = result.metric?.totalDurationMs ?: 0L,
            tokens = result.metric?.responseTokens,
            cited = citedNumbers(result.text, numbers),
        )
    }

    private fun describeHits(hits: List<PhotoHit>): String =
        hits.joinToString(", ") { "[${it.photo.number}] ${(it.score * 100).toInt()}%" }.ifBlank { "-" }

    private companion object {
        const val SCENE_LABELS = 3
    }
}

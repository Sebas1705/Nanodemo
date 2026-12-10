package es.sebas1705.nanodemo.data.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector
import com.google.mediapipe.tasks.vision.imageclassifier.ImageClassifier
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "NanoDemo.Vision"

/** The model server answered with a non-2xx status. */
class VisionDownloadException(val httpStatus: Int) : IOException("HTTP $httpStatus")

/**
 * The on-device computer-vision models of the lab, all MediaPipe Tasks Vision: object detection, whole-image
 * classification, face detection and image embeddings. Nothing leaves the phone. Each model is a small public
 * `.tflite` file downloaded on demand into the app's external files folder (no token needed), then loaded lazily on
 * first use; loading is measured apart from inference so latency numbers are not polluted by the one-time cost.
 *
 * Calls are serialized: one model runs at a time, which also keeps the timings comparable.
 */
@Singleton
class LocalVisionService @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val lock = Mutex()
    private var detector: ObjectDetector? = null
    private var classifier: ImageClassifier? = null
    private var faces: FaceDetector? = null
    private var embedder: ImageEmbedder? = null

    /** Load time of the model the current call had to load, consumed by [timed]. Guarded by [lock]. */
    private var freshLoadMs: Long? = null

    fun file(model: VisionModel): File = File(context.getExternalFilesDir(null), model.fileName)

    fun isAvailable(model: VisionModel): Boolean = looksLikeModel(file(model))

    /** Downloads `model`, emitting the percentage as it goes. Throws [VisionDownloadException] on a bad HTTP status. */
    fun download(model: VisionModel): Flow<Int> = flow {
        val target = file(model)
        val temp = File(target.parentFile, model.fileName + ".part")
        val connection = (URL(model.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
        }
        Log.d(TAG, "download: GET ${model.url}")
        try {
            if (connection.responseCode !in 200..299) throw VisionDownloadException(connection.responseCode)
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: model.approxBytes
            var done = 0L
            var last = -1
            connection.inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        done += read
                        val percent = ((done * 100) / total).toInt().coerceIn(0, 100)
                        if (percent != last) {
                            last = percent
                            emit(percent)
                        }
                    }
                }
            }
            if (!looksLikeModel(temp)) throw IOException("the downloaded file is not a TensorFlow Lite model")
            if (!temp.renameTo(target)) throw IOException("could not move the downloaded model into place")
        } finally {
            connection.disconnect()
            temp.delete() // no-op once it was renamed
        }
    }.flowOn(Dispatchers.IO)

    /** Objects in `bitmap` with a score of at least `threshold`, best first. `null` if the model is not downloaded. */
    suspend fun detectObjects(bitmap: Bitmap, maxResults: Int = 10, threshold: Float = 0.3f): Timed<List<VisionDetection>>? =
        run(VisionModel.OBJECT_DETECTOR) {
            val d = detector ?: loadTimed {
                val options = ObjectDetector.ObjectDetectorOptions.builder()
                    .setBaseOptions(baseOptions(VisionModel.OBJECT_DETECTOR))
                    .setMaxResults(maxResults)
                    .setScoreThreshold(threshold)
                    .build()
                ObjectDetector.createFromOptions(context, options)
            }.also { detector = it }
            timed {
                d.detect(BitmapImageBuilder(bitmap).build()).detections().mapNotNull { it.toDetection(bitmap, threshold) }
            }
        }

    /** The `topK` most likely classes of the whole image. `null` if the model is not downloaded. */
    suspend fun classify(bitmap: Bitmap, topK: Int = 5): Timed<List<VisionLabel>>? =
        run(VisionModel.IMAGE_CLASSIFIER) {
            val c = classifier ?: loadTimed {
                val options = ImageClassifier.ImageClassifierOptions.builder()
                    .setBaseOptions(baseOptions(VisionModel.IMAGE_CLASSIFIER))
                    .setMaxResults(topK)
                    .build()
                ImageClassifier.createFromOptions(context, options)
            }.also { classifier = it }
            timed {
                c.classify(BitmapImageBuilder(bitmap).build()).classificationResult().classifications()
                    .firstOrNull()?.categories().orEmpty()
                    .map { VisionLabel(it.categoryName().ifBlank { it.displayName() }, it.score()) }
            }
        }

    /** Faces in `bitmap`, best first. `null` if the model is not downloaded. */
    suspend fun detectFaces(bitmap: Bitmap, threshold: Float = 0.5f): Timed<List<VisionDetection>>? =
        run(VisionModel.FACE_DETECTOR) {
            val f = faces ?: loadTimed {
                val options = FaceDetector.FaceDetectorOptions.builder()
                    .setBaseOptions(baseOptions(VisionModel.FACE_DETECTOR))
                    .setMinDetectionConfidence(threshold)
                    .build()
                FaceDetector.createFromOptions(context, options)
            }.also { faces = it }
            timed {
                f.detect(BitmapImageBuilder(bitmap).build()).detections().mapNotNull { it.toDetection(bitmap, 0f, "face") }
            }
        }

    /** A feature vector describing the image content; compare two with [cosine]. `null` if the model is not downloaded. */
    suspend fun embed(bitmap: Bitmap): Timed<FloatArray>? =
        run(VisionModel.IMAGE_EMBEDDER) {
            val e = embedder ?: loadTimed {
                val options = ImageEmbedder.ImageEmbedderOptions.builder()
                    .setBaseOptions(baseOptions(VisionModel.IMAGE_EMBEDDER))
                    .setL2Normalize(true)
                    .build()
                ImageEmbedder.createFromOptions(context, options)
            }.also { embedder = it }
            timed {
                e.embed(BitmapImageBuilder(bitmap).build()).embeddingResult().embeddings().first().floatEmbedding()
            }
        }

    fun close() {
        detector?.close(); detector = null
        classifier?.close(); classifier = null
        faces?.close(); faces = null
        embedder?.close(); embedder = null
    }

    private fun looksLikeModel(file: File): Boolean = file.isFile && file.length() >= TFLITE_HEADER_BYTES &&
        file.inputStream().use { input -> ByteArray(TFLITE_HEADER_BYTES).let { input.read(it) == it.size && isTfliteHeader(it) } }

    private fun baseOptions(model: VisionModel): BaseOptions =
        BaseOptions.builder().setModelAssetPath(file(model).absolutePath).build()

    private suspend fun <T> run(model: VisionModel, block: () -> T): T? = withContext(Dispatchers.Default) {
        if (!isAvailable(model)) return@withContext null
        lock.withLock {
            freshLoadMs = null
            try {
                block()
            } catch (e: Exception) {
                Log.e(TAG, "$model failed", e)
                throw e
            }
        }
    }

    private fun <T> loadTimed(create: () -> T): T {
        val start = SystemClock.elapsedRealtime()
        return create().also { freshLoadMs = SystemClock.elapsedRealtime() - start }
    }

    private inline fun <T> timed(block: () -> T): Timed<T> {
        val start = SystemClock.elapsedRealtime()
        val value = block()
        return Timed(value, SystemClock.elapsedRealtime() - start, freshLoadMs).also { freshLoadMs = null }
    }

    private fun com.google.mediapipe.tasks.components.containers.Detection.toDetection(
        bitmap: Bitmap,
        minScore: Float,
        forcedLabel: String? = null,
    ): VisionDetection? {
        val category = categories().maxByOrNull { it.score() } ?: return null
        if (category.score() < minScore) return null
        val box = boundingBox()
        return VisionDetection(
            label = forcedLabel ?: category.categoryName().ifBlank { category.displayName() },
            score = category.score(),
            box = NormBox.fromPixels(box.left, box.top, box.right, box.bottom, bitmap.width, bitmap.height),
        )
    }
}

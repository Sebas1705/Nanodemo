package es.sebas1705.nanodemo.data.vision

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A rectangle in normalized image coordinates: every value is a fraction of the image size (0 = left/top edge,
 * 1 = right/bottom edge), so the same box works for the original photo and for any resized copy.
 */
data class NormBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val area: Float get() = max(0f, width) * max(0f, height)

    /** This box grown by `fraction` of its own size on every side (0.2 = 20 % more room), kept inside the image. */
    fun expand(fraction: Float): NormBox {
        val dx = width * fraction
        val dy = height * fraction
        return NormBox(left - dx, top - dy, right + dx, bottom + dy).clamped()
    }

    fun clamped(): NormBox = NormBox(left.coerceIn(0f, 1f), top.coerceIn(0f, 1f), right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f))

    /** Intersection over union with `other` (0 = disjoint, 1 = identical). */
    fun iou(other: NormBox): Float {
        val interW = min(right, other.right) - max(left, other.left)
        val interH = min(bottom, other.bottom) - max(top, other.top)
        if (interW <= 0f || interH <= 0f) return 0f
        val inter = interW * interH
        val union = area + other.area - inter
        return if (union <= 0f) 0f else inter / union
    }

    /** The box in pixels of a `width` x `height` image, at least 1 px wide and tall and inside the image. */
    fun toPixels(imageWidth: Int, imageHeight: Int): PixelRect {
        val c = clamped()
        val l = (c.left * imageWidth).roundToInt().coerceIn(0, imageWidth - 1)
        val t = (c.top * imageHeight).roundToInt().coerceIn(0, imageHeight - 1)
        val r = (c.right * imageWidth).roundToInt().coerceIn(l + 1, imageWidth)
        val b = (c.bottom * imageHeight).roundToInt().coerceIn(t + 1, imageHeight)
        return PixelRect(l, t, r, b)
    }

    companion object {
        /** From pixel coordinates of a `imageWidth` x `imageHeight` image (what MediaPipe reports). */
        fun fromPixels(left: Float, top: Float, right: Float, bottom: Float, imageWidth: Int, imageHeight: Int): NormBox =
            NormBox(left / imageWidth, top / imageHeight, right / imageWidth, bottom / imageHeight).clamped()
    }
}

/** The pixel-aligned area hidden by the default mosaic, in normalized coordinates. */
fun NormBox.mosaicRegion(imageWidth: Int, imageHeight: Int): NormBox {
    val rect = mosaicPixels(imageWidth, imageHeight)
    return NormBox.fromPixels(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat(), imageWidth, imageHeight)
}

internal const val MOSAIC_MARGIN = 0.25f

internal fun NormBox.mosaicPixels(imageWidth: Int, imageHeight: Int, margin: Float = MOSAIC_MARGIN): PixelRect =
    expand(margin).toPixels(imageWidth, imageHeight)

/** A rectangle in whole pixels; `right` and `bottom` are exclusive. */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** One object or face the detector found. */
data class VisionDetection(val label: String, val score: Float, val box: NormBox)

/** One class the classifier assigned to the whole image. */
data class VisionLabel(val label: String, val score: Float)

/**
 * A result together with how long the model took, measured around inference only. `loadMs` is set when this call also
 * had to load the model into memory.
 */
data class Timed<T>(val value: T, val inferenceMs: Long, val loadMs: Long? = null)

/** The on-device vision models the lab can download and run; each one is a small public MediaPipe `.tflite` file. */
enum class VisionModel(val fileName: String, val url: String, val approxBytes: Long) {
    OBJECT_DETECTOR(
        "vision-object-detector.tflite",
        "https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/float32/latest/efficientdet_lite0.tflite",
        13_836_895L,
    ),
    IMAGE_CLASSIFIER(
        "vision-image-classifier.tflite",
        "https://storage.googleapis.com/mediapipe-models/image_classifier/efficientnet_lite0/float32/latest/efficientnet_lite0.tflite",
        18_582_189L,
    ),
    FACE_DETECTOR(
        "vision-face-detector.tflite",
        "https://storage.googleapis.com/mediapipe-models/face_detector/blaze_face_short_range/float16/latest/blaze_face_short_range.tflite",
        229_746L,
    ),
    IMAGE_EMBEDDER(
        "vision-image-embedder.tflite",
        "https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/latest/mobilenet_v3_small.tflite",
        4_117_670L,
    ),
}

const val TFLITE_HEADER_BYTES = 8

/** Whether a file starting with `header` is a TensorFlow Lite flatbuffer (identifier `TFL3` at offset 4). */
fun isTfliteHeader(header: ByteArray): Boolean =
    header.size >= TFLITE_HEADER_BYTES && String(header, 4, 4, Charsets.US_ASCII) == "TFL3"

/**
 * Greedy non-maximum suppression: keeps the highest-scoring detection and drops any other whose box overlaps a kept
 * one by more than `iouThreshold`. Different labels never suppress each other.
 */
fun List<VisionDetection>.nonMaxSuppression(iouThreshold: Float = 0.5f): List<VisionDetection> {
    val kept = mutableListOf<VisionDetection>()
    for (d in sortedByDescending { it.score }) {
        if (kept.none { it.label == d.label && it.box.iou(d.box) > iouThreshold }) kept += d
    }
    return kept
}

/** Cosine similarity of two equal-length vectors (0 when either is all zeros). */
fun cosine(a: FloatArray, b: FloatArray): Double {
    require(a.size == b.size) { "vector sizes differ: ${a.size} vs ${b.size}" }
    var dot = 0.0
    var na = 0.0
    var nb = 0.0
    for (i in a.indices) {
        dot += a[i] * b[i]
        na += a[i] * a[i]
        nb += b[i] * b[i]
    }
    return if (na == 0.0 || nb == 0.0) 0.0 else dot / (kotlin.math.sqrt(na) * kotlin.math.sqrt(nb))
}

/** Columns of a near-square grid for `count` images: 1 -> 1, 2-4 -> 2, 5-9 -> 3. */
fun gridColumns(count: Int): Int {
    require(count > 0) { "nothing to lay out" }
    var columns = 1
    while (columns * columns < count) columns++
    return columns
}

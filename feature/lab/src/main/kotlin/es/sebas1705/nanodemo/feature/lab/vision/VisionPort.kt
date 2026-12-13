package es.sebas1705.nanodemo.feature.lab.vision

import android.net.Uri
import es.sebas1705.nanodemo.data.vision.NormBox
import es.sebas1705.nanodemo.data.vision.Timed
import es.sebas1705.nanodemo.data.vision.VisionDetection
import es.sebas1705.nanodemo.data.vision.VisionLabel

/**
 * An image as the vision pipelines see it. The Android implementation wraps a bitmap; unit tests use a fake with
 * no pixels, so the pipeline logic (which region to crop, what to hide, how many bytes leave the phone) is tested
 * on the JVM without a device.
 */
interface VisionFrame {
    val width: Int
    val height: Int

    /** Size in bytes of this image encoded as JPEG, which is what sending it to a cloud model would upload. */
    val uploadBytes: Long

    /** A `file:` Uri an inference engine can read, or `null` for frames that only exist in memory (tests). */
    val uri: Uri?
}

/** What a vision pipeline needs from the on-device models and image operations; `null` results mean "model missing". */
interface VisionPort {
    suspend fun detectObjects(frame: VisionFrame): Timed<List<VisionDetection>>?
    suspend fun detectPeople(frame: VisionFrame): Timed<List<VisionDetection>>? =
        detectObjects(frame)?.let { it.copy(value = it.value.filter { detection -> detection.label.equals("person", true) }) }
    suspend fun detectFaces(frame: VisionFrame): Timed<List<VisionDetection>>?
    suspend fun classify(frame: VisionFrame): Timed<List<VisionLabel>>?
    suspend fun embed(frame: VisionFrame): Timed<FloatArray>?
    suspend fun crop(frame: VisionFrame, box: NormBox, margin: Float): VisionFrame
    suspend fun mosaic(frame: VisionFrame, boxes: List<NormBox>): VisionFrame

    /** A grid with every frame, each tagged with its number, as one image. */
    suspend fun contactSheet(frames: List<VisionFrame>, numbers: List<Int>): VisionFrame
}

/** "cat 92%, dog 71%" for the trace and for the text a model receives. */
fun List<VisionDetection>.describe(): String =
    joinToString(", ") { "${it.label} ${(it.score * 100).toInt()}%" }

fun List<VisionLabel>.describeLabels(): String =
    joinToString(", ") { "${it.label} ${(it.score * 100).toInt()}%" }

/** "123 KB" / "1.4 MB" / "0 B". */
fun formatBytes(bytes: Long): String = when {
    bytes < 1_024 -> "$bytes B"
    bytes < 1_024 * 1_024 -> "${bytes / 1_024} KB"
    else -> "%.1f MB".format(bytes / (1_024.0 * 1_024.0))
}

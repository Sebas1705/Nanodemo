package es.sebas1705.nanodemo.feature.lab.vision

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ConcurrentLinkedQueue
import java.io.File
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import es.sebas1705.nanodemo.data.vision.ImageOps
import es.sebas1705.nanodemo.data.vision.LocalVisionService
import es.sebas1705.nanodemo.data.vision.NormBox
import es.sebas1705.nanodemo.data.vision.Timed
import es.sebas1705.nanodemo.data.vision.VisionDetection
import es.sebas1705.nanodemo.data.vision.VisionDownloadException
import es.sebas1705.nanodemo.data.vision.VisionLabel
import es.sebas1705.nanodemo.data.vision.VisionModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/** A [VisionFrame] backed by a bitmap. [AndroidVisionPort] produces the JPEG file and its size off the main thread. */
class BitmapFrame(
    val bitmap: Bitmap,
    private val context: Context,
    private val name: String,
) : VisionFrame {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height
    override val uploadBytes: Long by lazy { ImageOps.jpegSizeBytes(bitmap) }
    override val uri: Uri? by lazy { Uri.fromFile(ImageOps.saveJpeg(context, bitmap, name)) }
}

/** [VisionPort] over the on-device models and the bitmap helpers. */
class AndroidVisionPort(
    private val service: LocalVisionService,
    private val context: Context,
) : VisionPort {
    private val counter = AtomicInteger()
    private val written = ConcurrentLinkedQueue<File>()

    private fun bitmapOf(frame: VisionFrame): Bitmap = (frame as BitmapFrame).bitmap

    private fun frameOf(bitmap: Bitmap, prefix: String) = BitmapFrame(bitmap, context, "$prefix-${counter.incrementAndGet()}-${System.nanoTime()}.jpg")
        .also { frame ->
            // Both are lazy: reading them here keeps the encode and the disk write off the main thread.
            frame.uploadBytes
            frame.uri?.path?.let { written.add(File(it)) }
        }

    /** Deletes every image this port wrote, except the one behind [keep]; photos must not pile up in the cache. */
    fun clear(keep: VisionFrame? = null) {
        val kept = keep?.uri?.path?.let(::File)
        written.removeAll(written.filter { it != kept }.onEach { it.delete() }.toSet())
    }

    override suspend fun detectObjects(frame: VisionFrame): Timed<List<VisionDetection>>? = service.detectObjects(bitmapOf(frame))
    override suspend fun detectPeople(frame: VisionFrame): Timed<List<VisionDetection>>? = service.detectPeople(bitmapOf(frame))
    override suspend fun detectFaces(frame: VisionFrame): Timed<List<VisionDetection>>? = service.detectFaces(bitmapOf(frame))
    override suspend fun classify(frame: VisionFrame): Timed<List<VisionLabel>>? = service.classify(bitmapOf(frame))
    override suspend fun embed(frame: VisionFrame): Timed<FloatArray>? = service.embed(bitmapOf(frame))

    override suspend fun crop(frame: VisionFrame, box: NormBox, margin: Float): VisionFrame = withContext(Dispatchers.Default) {
        frameOf(ImageOps.crop(bitmapOf(frame), box, margin), "crop")
    }

    override suspend fun mosaic(frame: VisionFrame, boxes: List<NormBox>): VisionFrame = withContext(Dispatchers.Default) {
        frameOf(ImageOps.mosaic(bitmapOf(frame), boxes), "mosaic")
    }

    override suspend fun contactSheet(frames: List<VisionFrame>, numbers: List<Int>): VisionFrame = withContext(Dispatchers.Default) {
        frameOf(ImageOps.contactSheet(frames.map(::bitmapOf), numbers), "sheet")
    }

    /** A bitmap produced by the app itself (a rendered scene) as a frame. */
    fun wrap(bitmap: Bitmap, name: String): BitmapFrame = frameOf(bitmap, name)

    /** Decodes a picked photo into a frame. */
    suspend fun load(uri: Uri, maxSide: Int = ImageOps.MAX_SIDE): BitmapFrame = withContext(Dispatchers.IO) {
        deleteLeftovers(context)
        frameOf(ImageOps.decode(context, uri, maxSide), "photo")
    }
}

private val processStartMs = System.currentTimeMillis()
private val leftoversDeleted = AtomicBoolean()

/** Once per process, removes images an earlier run of the app left behind (it may have died before clearing). */
private fun deleteLeftovers(context: Context) {
    if (!leftoversDeleted.compareAndSet(false, true)) return
    File(context.cacheDir, "vision").listFiles()?.filter { it.lastModified() < processStartMs }?.forEach { it.delete() }
}

/** Where a model is in its download. */
sealed interface ModelState {
    data object Missing : ModelState
    data class Downloading(val percent: Int) : ModelState
    data object Ready : ModelState

    /** `httpStatus` is set when the server answered with an error; `message` is the exception text otherwise. */
    data class Failed(val httpStatus: Int?, val message: String?) : ModelState
}

/**
 * What every vision experiment needs besides its own logic: the model downloads and their state, and the photo the
 * user picked. Owned by a ViewModel, which passes its `viewModelScope`.
 */
class VisionWorkspace(
    private val service: LocalVisionService,
    context: Context,
    private val scope: CoroutineScope,
) {
    val port = AndroidVisionPort(service, context)

    private val _models = MutableStateFlow(VisionModel.entries.associateWith { stateOf(it) })
    val models: StateFlow<Map<VisionModel, ModelState>> = _models.asStateFlow()

    private val _frame = MutableStateFlow<BitmapFrame?>(null)
    val frame: StateFlow<BitmapFrame?> = _frame.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    /** Set when the picked file could not be decoded as an image. */
    private val _imageFailed = MutableStateFlow(false)
    val imageFailed: StateFlow<Boolean> = _imageFailed.asStateFlow()

    private val downloads = mutableMapOf<VisionModel, Job>()

    init {
        // The scope is the ViewModel's: when the screen is gone, so are its images.
        scope.coroutineContext[Job]?.invokeOnCompletion { port.clear() }
    }

    private fun stateOf(model: VisionModel): ModelState = if (service.isAvailable(model)) ModelState.Ready else ModelState.Missing

    fun isReady(model: VisionModel): Boolean = _models.value[model] == ModelState.Ready

    fun pick(uri: Uri) {
        scope.launch {
            _loading.value = true
            _imageFailed.value = false
            try {
                val loaded = port.load(uri)
                _frame.value = loaded
                // The previous photo and everything derived from it is no longer needed.
                port.clear(keep = loaded)
            } catch (e: Exception) {
                _imageFailed.value = true
            } finally {
                _loading.value = false
            }
        }
    }

    fun download(model: VisionModel) {
        if (downloads[model]?.isActive == true || isReady(model)) return
        set(model, ModelState.Downloading(0))
        downloads[model] = scope.launch {
            service.download(model)
                .catch { e ->
                    set(model, ModelState.Failed((e as? VisionDownloadException)?.httpStatus, e.message))
                }
                // 100 % only means the bytes arrived; the model is usable once the file is in place (flow completed).
                .collect { percent -> set(model, ModelState.Downloading(percent.coerceAtMost(99))) }
            if (service.isAvailable(model)) set(model, ModelState.Ready)
        }
    }

    fun downloadMissing(needed: Collection<VisionModel>) {
        needed.filter { !isReady(it) }.forEach(::download)
    }

    private fun set(model: VisionModel, state: ModelState) {
        _models.update { it + (model to state) }
    }
}

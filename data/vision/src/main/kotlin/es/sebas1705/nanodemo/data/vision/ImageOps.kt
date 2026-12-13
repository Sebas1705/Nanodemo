package es.sebas1705.nanodemo.data.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import java.io.File
import kotlin.math.max

/**
 * Image helpers the vision experiments share: decode a picked photo at a bounded size, crop a region, hide regions
 * behind a mosaic, and write a JPEG that an inference engine can read back through a `file:` Uri. The geometry that
 * decides what to crop or hide lives in [NormBox] and is unit-tested; this file only moves pixels.
 */
object ImageOps {

    /** Longest side the lab works at: detectors resize internally anyway, and bigger images only cost memory. */
    const val MAX_SIDE = 1_280

    /**
     * Decodes `uri` as a software ARGB_8888 bitmap whose longest side is at most `maxSide`, honouring the EXIF
     * rotation. Software because MediaPipe cannot read hardware bitmaps.
     */
    fun decode(context: Context, uri: Uri, maxSide: Int = MAX_SIDE): Bitmap {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = max(info.size.width, info.size.height)
            if (longest > maxSide) {
                val scale = maxSide.toFloat() / longest
                decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            }
        }.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }
    }

    /** The part of `source` inside `box` (with `margin` as a fraction of the box added on each side). */
    fun crop(source: Bitmap, box: NormBox, margin: Float = 0.1f): Bitmap {
        val r = box.mosaicPixels(source.width, source.height, margin)
        return Bitmap.createBitmap(source, r.left, r.top, r.width, r.height)
    }

    /**
     * A copy of `source` where every box is replaced by a coarse mosaic (about [blocksAcrossBox] blocks (3 by default: with 6 the BlazeFace detector still found the face) along the
     * longer side of the box), which destroys the detail of a face or a plate while the rest stays untouched.
     */
    fun mosaic(source: Bitmap, boxes: List<NormBox>, margin: Float = MOSAIC_MARGIN, blocksAcrossBox: Int = 3): Bitmap {
        val out = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val paint = Paint().apply { isFilterBitmap = false }
        for (box in boxes) {
            val r = box.expand(margin).toPixels(source.width, source.height)
            val region = Bitmap.createBitmap(source, r.left, r.top, r.width, r.height)
            val block = max(1, max(r.width, r.height) / blocksAcrossBox)
            val small = Bitmap.createScaledBitmap(region, max(1, r.width / block), max(1, r.height / block), true)
            canvas.drawBitmap(small, null, Rect(r.left, r.top, r.right, r.bottom), paint)
            if (small !== region) small.recycle()
            // A box covering a whole immutable bitmap makes createBitmap hand back the source: never recycle that.
            if (region !== source) region.recycle()
        }
        return out
    }

    /**
     * Every bitmap fitted into a cell of a grid (see [gridColumns]) with its number in the top-left corner, so one
     * image can carry several photos and the model can cite them.
     */
    fun contactSheet(bitmaps: List<Bitmap>, numbers: List<Int>, cell: Int = 384): Bitmap {
        require(bitmaps.isNotEmpty() && bitmaps.size == numbers.size)
        val columns = gridColumns(bitmaps.size)
        val rows = (bitmaps.size + columns - 1) / columns
        val out = Bitmap.createBitmap(columns * cell, rows * cell, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        val filter = Paint(Paint.FILTER_BITMAP_FLAG)
        val tag = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = cell * 0.12f; isFakeBoldText = true }
        val tagBack = Paint().apply { color = Color.BLACK }
        bitmaps.forEachIndexed { i, bitmap ->
            val left = (i % columns) * cell
            val top = (i / columns) * cell
            val scale = cell.toFloat() / max(bitmap.width, bitmap.height)
            val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
            val x = left + (cell - w) / 2
            val y = top + (cell - h) / 2
            canvas.drawBitmap(bitmap, null, Rect(x, y, x + w, y + h), filter)
            val text = "[${numbers[i]}]"
            canvas.drawRect(left.toFloat(), top.toFloat(), left + tag.measureText(text) + 12f, top + tag.textSize + 12f, tagBack)
            canvas.drawText(text, left + 6f, top + tag.textSize, tag)
        }
        return out
    }

    /** Writes `bitmap` as JPEG into the app cache and returns the file; its size is what a cloud upload would cost. */
    fun saveJpeg(context: Context, bitmap: Bitmap, name: String, quality: Int = 85): File {
        val dir = File(context.cacheDir, "vision").apply { mkdirs() }
        val file = File(dir, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        return file
    }

    /** `bitmap` re-encoded with the same settings [saveJpeg] uses, only to know the size in bytes. */
    fun jpegSizeBytes(bitmap: Bitmap, quality: Int = 85): Long {
        val sink = object : java.io.OutputStream() {
            var count = 0L
            override fun write(b: Int) { count++ }
            override fun write(b: ByteArray, off: Int, len: Int) { count += len }
        }
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, sink)
        return sink.count
    }
}

package es.sebas1705.nanodemo.feature.lab.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Draws a [Scene] on a white square canvas of [side] pixels. Monospaced text keeps the receipt columns aligned. */
fun drawScene(scene: Scene, side: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.WHITE)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    for (item in scene.items) {
        when (item) {
            is SceneItem.Shape -> {
                paint.color = item.color.argb.toInt()
                val cx = item.x * side
                val cy = item.y * side
                val half = item.size * side / 2
                when (item.kind) {
                    ShapeKind.CIRCLE -> canvas.drawCircle(cx, cy, half, paint)
                    ShapeKind.SQUARE -> canvas.drawRect(cx - half, cy - half, cx + half, cy + half, paint)
                    ShapeKind.TRIANGLE -> canvas.drawPath(
                        Path().apply {
                            moveTo(cx, cy - half)
                            lineTo(cx + half, cy + half)
                            lineTo(cx - half, cy + half)
                            close()
                        },
                        paint,
                    )
                }
            }

            is SceneItem.Bar -> {
                paint.color = item.color.argb.toInt()
                canvas.drawRect(item.left * side, item.top * side, item.right * side, item.bottom * side, paint)
            }

            is SceneItem.Label -> {
                paint.color = item.color.argb.toInt()
                paint.textSize = item.size * side
                paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                canvas.drawText(item.text, item.x * side, item.y * side, paint)
            }
        }
    }
    return bitmap
}

class AndroidSceneRenderer(private val port: AndroidVisionPort) : SceneRenderer {
    override suspend fun render(scene: Scene, side: Int, name: String): VisionFrame = withContext(Dispatchers.Default) {
        // wrap() writes the JPEG, so that cost is not counted inside the model request.
        port.wrap(drawScene(scene, side), "scene-$name")
    }
}

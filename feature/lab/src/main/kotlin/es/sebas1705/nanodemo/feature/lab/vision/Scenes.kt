package es.sebas1705.nanodemo.feature.lab.vision

import es.sebas1705.nanodemo.feature.lab.bench.Checker
import es.sebas1705.nanodemo.feature.lab.bench.Checkers

/**
 * The images of the multimodal benchmark are drawn from these descriptions instead of being photos: the right answer
 * is known by construction, nothing has to be bundled or licensed, and the same scene can be rendered at any size to
 * measure how much resolution a model really needs. Coordinates are fractions of the square canvas.
 */
enum class ShapeKind { CIRCLE, SQUARE, TRIANGLE }

enum class SceneColor(val argb: Long) {
    RED(0xFFD32F2F),
    BLUE(0xFF1976D2),
    GREEN(0xFF388E3C),
    YELLOW(0xFFFBC02D),
    BLACK(0xFF111111),
}

sealed interface SceneItem {
    /** A filled shape inside the square of side [size] centred on ([x], [y]). */
    data class Shape(val kind: ShapeKind, val color: SceneColor, val x: Float, val y: Float, val size: Float) : SceneItem

    /** Left-aligned text whose baseline starts at ([x], [y]); [size] is the text height as a fraction of the canvas. */
    data class Label(val text: String, val x: Float, val y: Float, val size: Float, val color: SceneColor = SceneColor.BLACK) : SceneItem

    /** A filled rectangle, for chart bars. */
    data class Bar(val left: Float, val top: Float, val right: Float, val bottom: Float, val color: SceneColor) : SceneItem
}

data class Scene(val items: List<SceneItem>)

/**
 * One question about one scene, with a deterministic checker. Prompts are in Spanish and deliberately not localized,
 * like the text benchmark: they are model input and the checkers expect Spanish answers.
 */
class VisionTask(val id: String, val scene: Scene, val prompt: String, val checker: Checker)

object VisionTasks {

    private fun circle(color: SceneColor, x: Float, y: Float, size: Float = 0.16f) = SceneItem.Shape(ShapeKind.CIRCLE, color, x, y, size)
    private fun square(color: SceneColor, x: Float, y: Float, size: Float = 0.16f) = SceneItem.Shape(ShapeKind.SQUARE, color, x, y, size)
    private fun triangle(color: SceneColor, x: Float, y: Float, size: Float = 0.2f) = SceneItem.Shape(ShapeKind.TRIANGLE, color, x, y, size)

    /** Chart bars A..D standing on the same baseline; heights are fractions of the canvas. */
    internal val CHART_HEIGHTS = linkedMapOf("A" to 0.30f, "B" to 0.45f, "C" to 0.62f, "D" to 0.20f)

    private fun chart(): Scene {
        val items = mutableListOf<SceneItem>()
        CHART_HEIGHTS.entries.forEachIndexed { index, (name, height) ->
            val left = 0.12f + index * 0.21f
            items += SceneItem.Bar(left, 0.80f - height, left + 0.13f, 0.80f, SceneColor.BLUE)
            items += SceneItem.Label(name, left + 0.04f, 0.91f, 0.08f)
        }
        return Scene(items)
    }

    val all: List<VisionTask> = listOf(
        VisionTask(
            "count-red",
            Scene(
                listOf(
                    circle(SceneColor.RED, 0.18f, 0.2f), circle(SceneColor.RED, 0.5f, 0.32f), circle(SceneColor.RED, 0.82f, 0.18f),
                    circle(SceneColor.RED, 0.3f, 0.75f), circle(SceneColor.RED, 0.72f, 0.7f),
                    square(SceneColor.BLUE, 0.16f, 0.5f), square(SceneColor.BLUE, 0.55f, 0.82f), square(SceneColor.BLUE, 0.84f, 0.45f),
                ),
            ),
            "¿Cuántos círculos rojos hay en la imagen? Responde solo con el número.",
            Checkers.number(5.0),
        ),
        VisionTask(
            "color",
            Scene(listOf(triangle(SceneColor.GREEN, 0.5f, 0.5f, 0.55f))),
            "¿De qué color es la figura de la imagen? Responde con una palabra.",
            Checkers.containsAny("verde", "green"),
        ),
        VisionTask(
            "spatial",
            Scene(listOf(square(SceneColor.BLUE, 0.22f, 0.5f, 0.24f), circle(SceneColor.RED, 0.5f, 0.5f, 0.24f), triangle(SceneColor.YELLOW, 0.8f, 0.5f, 0.26f))),
            "¿Qué figura está más a la izquierda: círculo, cuadrado o triángulo? Responde con una palabra.",
            Checkers.containsAny("cuadrado", "square"),
        ),
        VisionTask(
            "ocr-word",
            Scene(listOf(SceneItem.Label("MANDARINA", 0.1f, 0.45f, 0.13f), SceneItem.Label("4821", 0.32f, 0.68f, 0.13f))),
            "Transcribe exactamente el texto de la imagen.",
            Checkers.contains("mandarina", "4821"),
        ),
        VisionTask(
            "ocr-small",
            Scene(listOf(SceneItem.Label("Pedido ref. ZK-7394", 0.08f, 0.5f, 0.045f))),
            "¿Cuál es el código de referencia que aparece en la imagen? Responde solo con el código.",
            Checkers.contains("zk-7394"),
        ),
        VisionTask(
            "sum",
            Scene(listOf(SceneItem.Label("17 + 25 = ?", 0.04f, 0.55f, 0.14f))),
            "Resuelve la operación escrita en la imagen. Responde solo con el número.",
            Checkers.number(42.0),
        ),
        VisionTask(
            "chart",
            chart(),
            "En este gráfico de barras, ¿qué letra corresponde a la barra más alta? Responde solo con la letra.",
            Checkers.word("C"),
        ),
        VisionTask(
            "receipt",
            Scene(
                listOf(
                    SceneItem.Label("TICKET", 0.35f, 0.16f, 0.09f),
                    SceneItem.Label("Pan          1,20", 0.12f, 0.36f, 0.06f),
                    SceneItem.Label("Leche        0,95", 0.12f, 0.49f, 0.06f),
                    SceneItem.Label("Queso        4,35", 0.12f, 0.62f, 0.06f),
                    SceneItem.Label("TOTAL        6,50", 0.12f, 0.82f, 0.07f),
                ),
            ),
            "¿Cuál es el total del ticket de la imagen? Responde solo con el número.",
            Checkers.number(6.5),
        ),
    )
}

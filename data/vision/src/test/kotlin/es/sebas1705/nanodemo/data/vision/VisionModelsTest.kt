package es.sebas1705.nanodemo.data.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionModelsTest {

    @Test
    fun `iou of identical boxes is one and of disjoint boxes is zero`() {
        val a = NormBox(0.1f, 0.1f, 0.5f, 0.5f)
        assertEquals(1f, a.iou(a), 1e-6f)
        assertEquals(0f, a.iou(NormBox(0.6f, 0.6f, 0.9f, 0.9f)), 0f)
    }

    @Test
    fun `iou of half overlapping boxes`() {
        val a = NormBox(0f, 0f, 0.5f, 0.5f)
        val b = NormBox(0.25f, 0f, 0.75f, 0.5f)
        // intersection 0.25*0.5 = 0.125, union 0.25 + 0.25 - 0.125 = 0.375
        assertEquals(1f / 3f, a.iou(b), 1e-5f)
    }

    @Test
    fun `expand grows on every side and stays inside the image`() {
        val grown = NormBox(0.4f, 0.4f, 0.6f, 0.6f).expand(0.5f)
        assertEquals(0.3f, grown.left, 1e-6f)
        assertEquals(0.7f, grown.right, 1e-6f)
        val nearEdge = NormBox(0f, 0f, 0.2f, 0.2f).expand(1f)
        assertEquals(0f, nearEdge.left, 0f)
        assertEquals(0.4f, nearEdge.right, 1e-6f)
    }

    @Test
    fun `toPixels never returns an empty or out of range rectangle`() {
        val tiny = NormBox(0.999f, 0.999f, 1f, 1f).toPixels(100, 50)
        assertTrue(tiny.width >= 1 && tiny.height >= 1)
        assertTrue(tiny.right <= 100 && tiny.bottom <= 50)
        val whole = NormBox(-1f, -1f, 2f, 2f).toPixels(100, 50)
        assertEquals(PixelRect(0, 0, 100, 50), whole)
    }

    @Test
    fun `fromPixels normalizes and clamps what the detector reports`() {
        val box = NormBox.fromPixels(-10f, 20f, 50f, 130f, 100, 100)
        assertEquals(NormBox(0f, 0.2f, 0.5f, 1f), box)
    }

    @Test
    fun `non max suppression keeps the best box per overlapping group and per label`() {
        val strong = VisionDetection("cat", 0.9f, NormBox(0.1f, 0.1f, 0.5f, 0.5f))
        val duplicate = VisionDetection("cat", 0.6f, NormBox(0.12f, 0.1f, 0.5f, 0.52f))
        val otherLabel = VisionDetection("dog", 0.7f, NormBox(0.1f, 0.1f, 0.5f, 0.5f))
        val far = VisionDetection("cat", 0.5f, NormBox(0.7f, 0.7f, 0.9f, 0.9f))
        val kept = listOf(duplicate, strong, otherLabel, far).nonMaxSuppression()
        assertEquals(listOf(strong, otherLabel, far), kept)
    }

    @Test
    fun `cosine of parallel orthogonal and zero vectors`() {
        assertEquals(1.0, cosine(floatArrayOf(1f, 2f), floatArrayOf(2f, 4f)), 1e-9)
        assertEquals(0.0, cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-9)
        assertEquals(0.0, cosine(floatArrayOf(0f, 0f), floatArrayOf(1f, 1f)), 0.0)
    }

    @Test
    fun `model files have distinct names`() {
        assertEquals(VisionModel.entries.size, VisionModel.entries.map { it.fileName }.toSet().size)
    }
}

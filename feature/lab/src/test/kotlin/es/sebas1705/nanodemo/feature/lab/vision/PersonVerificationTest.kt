package es.sebas1705.nanodemo.feature.lab.vision

import es.sebas1705.nanodemo.data.vision.NormBox
import es.sebas1705.nanodemo.data.vision.Timed
import es.sebas1705.nanodemo.data.vision.VisionDetection
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.feature.lab.trace.PipelineRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonVerificationTest {
    @Test
    fun `a covered silhouette is ignored but a partially visible person blocks both uploads`() = runBlocking {
        val original = FakeFrame("full", 1_000)
        val covered = VisionDetection("person", 0.9f, NormBox(0.1f, 0.1f, 0.3f, 0.7f))
        val partial = covered.copy(box = NormBox(0.2f, 0.1f, 0.65f, 0.7f))
        val detections = List(12) { covered }
        val port = object : VisionPort by FakePort() {
            override suspend fun detectPeople(frame: VisionFrame) =
                Timed(if (frame === original) detections else listOf(covered, partial), 1L)
        }
        val executor = RecordingExecutor()
        val report = PrivacyRunner(PipelineRunner(executor), port)
            .run(original, InferenceTier.CLOUD_GEMINI, HideMode.FACES_AND_PEOPLE, compareWithOriginal = true)

        assertEquals(12, report.peopleFound)
        assertEquals(0, report.facesRemaining)
        assertEquals(1, report.peopleRemaining)
        assertTrue(report.blocked)
        assertEquals(0, executor.calls)
    }

    @Test
    fun `coverage combines separate regions and counts shared area once`() {
        val person = NormBox(0f, 0f, 1f, 1f)
        val left = NormBox(0f, 0f, 0.5f, 1f)
        assertTrue(person.isMostlyHidden(listOf(left, NormBox(0.5f, 0f, 0.9f, 1f))))
        assertFalse(person.isMostlyHidden(listOf(left, left)))
    }
}

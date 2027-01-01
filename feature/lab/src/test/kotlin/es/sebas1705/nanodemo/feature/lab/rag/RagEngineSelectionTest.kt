package es.sebas1705.nanodemo.feature.lab.rag

import es.sebas1705.nanodemo.domain.models.InferenceTier.CLOUD_GEMINI
import es.sebas1705.nanodemo.domain.models.InferenceTier.FIREBASE_AI
import es.sebas1705.nanodemo.domain.models.InferenceTier.LITERT_LM_LOCAL
import es.sebas1705.nanodemo.domain.models.InferenceTier.ML_KIT_NANO
import org.junit.Assert.assertEquals
import org.junit.Test

class RagEngineSelectionTest {
    @Test
    fun `a usable local engine wins over clouds earlier in the list`() {
        assertEquals(LITERT_LM_LOCAL, selectRagEngine(ML_KIT_NANO, listOf(CLOUD_GEMINI, LITERT_LM_LOCAL)))
    }

    @Test
    fun `an unavailable local choice is kept if only cloud engines are available`() {
        assertEquals(ML_KIT_NANO, selectRagEngine(ML_KIT_NANO, listOf(CLOUD_GEMINI, FIREBASE_AI)))
    }

    @Test
    fun `automatic selection preserves usable and explicit cloud choices`() {
        val usable = listOf(ML_KIT_NANO, LITERT_LM_LOCAL)
        assertEquals(LITERT_LM_LOCAL, selectRagEngine(LITERT_LM_LOCAL, usable))
        assertEquals(CLOUD_GEMINI, selectRagEngine(CLOUD_GEMINI, usable))
    }
}

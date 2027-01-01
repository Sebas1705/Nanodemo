package es.sebas1705.nanodemo.feature.lab.router

import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.StepKind
import es.sebas1705.nanodemo.domain.models.StepResult
import es.sebas1705.nanodemo.domain.models.StepStatus
import es.sebas1705.nanodemo.feature.lab.trace.PipelineRunner
import es.sebas1705.nanodemo.feature.lab.trace.StepExecutor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveJudgeTest {
    @Test
    fun `LLM sensitivity prevents selecting an explicitly requested cloud judge`() = runBlocking {
        val cloud = InferenceTier.CLOUD_GEMINI
        val nano = InferenceTier.ML_KIT_NANO
        val calls = mutableListOf<InferenceTier>()
        val runner = PipelineRunner(StepExecutor { tier, messages, _, _ ->
            calls += tier
            val prompt = messages.single().text
            val response = when {
                prompt.startsWith("Classify the user prompt") -> """{"complexity":"trivial","sensitive":true,"fresh":false}"""
                prompt.contains("strict grader") -> "90"
                else -> "Paris is the capital of France and sits on the banks of the Seine."
            }
            StepResult(response, null)
        })
        val result = RouterPipeline(runner, testTexts).run(
            RouterRequest(
                prompt = "What is the capital of France?",
                policy = RoutingPolicy.PRIVACY_FIRST,
                usable = listOf(nano, InferenceTier.LITERT_LM_LOCAL, cloud),
                confidenceMode = ConfidenceMode.JUDGE,
                judgeTier = cloud,
                classifierTier = nano,
            ),
        )

        assertTrue(result.classification!!.sensitive)
        assertTrue(runner.recorder.trace.value.steps.any { it.kind == StepKind.JUDGE && it.status != StepStatus.SKIPPED })
        assertFalse(cloud in calls)
    }
}

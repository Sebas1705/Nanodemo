package es.sebas1705.nanodemo.feature.lab.vision

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import es.sebas1705.nanodemo.core.designsystem.AppCard
import es.sebas1705.nanodemo.core.designsystem.ErrorCard
import es.sebas1705.nanodemo.core.designsystem.MarkdownText
import es.sebas1705.nanodemo.core.designsystem.SectionLabel
import es.sebas1705.nanodemo.core.ui.DemoColors
import es.sebas1705.nanodemo.core.ui.readoutStyle
import es.sebas1705.nanodemo.feature.lab.Experiment
import es.sebas1705.nanodemo.feature.lab.ExperimentCategory
import es.sebas1705.nanodemo.feature.lab.R
import es.sebas1705.nanodemo.feature.lab.common.LabTierSelector
import es.sebas1705.nanodemo.feature.lab.common.SmallNote
import es.sebas1705.nanodemo.feature.lab.trace.PipelineTraceView
import es.sebas1705.nanodemo.feature.lab.trace.formatDuration

val hybridExperiment = Experiment(
    id = "hybrid",
    category = ExperimentCategory.ARCHITECTURE,
    title = R.string.lab_hybrid_title,
    subtitle = R.string.lab_hybrid_subtitle,
    icon = Icons.Filled.Crop,
    content = { HybridScreen() },
)

@Composable
fun HybridScreen(viewModel: HybridViewModel = hiltViewModel()) {
    val models by viewModel.models.collectAsState()
    val frame by viewModel.frame.collectAsState()
    val loading by viewModel.loading.collectAsState()
    val imageFailed by viewModel.imageFailed.collectAsState()
    val availability by viewModel.availability.collectAsState()
    val tier by viewModel.tier.collectAsState()
    val results by viewModel.results.collectAsState()
    val running by viewModel.running.collectAsState()
    val failure by viewModel.failure.collectAsState()
    val trace by viewModel.trace.collectAsState()

    LaunchedEffect(availability) { viewModel.applyDefaultIfNeeded(availability) }

    var question by rememberSaveable { mutableStateOf("") }
    val defaultQuestion = stringResource(R.string.hybrid_default_question)

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SmallNote(stringResource(R.string.hybrid_intro))
        PhotoPicker(frame, loading, imageFailed, viewModel::pick)
        FrameImage(frame)
        ModelsCard(HYBRID_MODELS, models, viewModel::download, viewModel::downloadMissing)

        SectionLabel(stringResource(R.string.hybrid_engine))
        LabTierSelector(tier, availability, viewModel::selectTier)
        if (!viewModel.supportsImages(tier)) {
            Text(stringResource(R.string.vision_llm_no_images), style = MaterialTheme.typography.bodySmall, color = DemoColors.Danger)
        }

        OutlinedTextField(
            value = question,
            onValueChange = { question = it },
            label = { Text(stringResource(R.string.hybrid_question)) },
            placeholder = { Text(defaultQuestion) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { viewModel.run(question.ifBlank { defaultQuestion }) },
                enabled = frame != null && !running && viewModel.supportsImages(tier),
            ) { Text(stringResource(if (running) R.string.vision_running else R.string.hybrid_run)) }
            if (running) OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.vision_cancel)) }
        }

        val baseline = results.firstOrNull { it.strategy == HybridStrategy.FULL_IMAGE }
        results.forEach { HybridResultCard(it, baseline) }

        failure?.let { ErrorCard(it) }
        PipelineTraceView(trace)
    }
}

@Composable
private fun HybridResultCard(result: HybridResult, baseline: HybridResult?) {
    AppCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(result.strategy.label), style = MaterialTheme.typography.titleSmall, color = DemoColors.Ink, modifier = Modifier.weight(1f))
            Text(formatDuration(result.totalMs), style = readoutStyle, color = DemoColors.TierC)
        }
        Text(stringResource(result.strategy.description), style = MaterialTheme.typography.bodySmall, color = DemoColors.Muted)
        result.error?.let { ErrorCard(it) }
        if (result.strategy != HybridStrategy.FULL_IMAGE) FrameImage(result.sentFrame)
        if (result.error == null) MarkdownText(result.answer)
        val facts = buildList {
            add(stringResource(R.string.hybrid_uploaded, formatBytes(result.uploadedBytes)))
            if (baseline != null && result.strategy != HybridStrategy.FULL_IMAGE && baseline.ok) {
                add(stringResource(R.string.hybrid_savings, "%.0f".format(result.savingsVs(baseline) * 100)))
            }
            if (result.localMs > 0) add(stringResource(R.string.hybrid_local_time, formatDuration(result.localMs)))
            add(stringResource(R.string.hybrid_model_time, formatDuration(result.modelMs)))
            result.tokens?.let { add("~$it tok") }
            result.region?.let { add(stringResource(R.string.hybrid_region, it)) }
            if (result.fellBack) add(stringResource(R.string.hybrid_fell_back))
        }
        Text(facts.joinToString(" · "), style = readoutStyle, color = DemoColors.Muted)
    }
}

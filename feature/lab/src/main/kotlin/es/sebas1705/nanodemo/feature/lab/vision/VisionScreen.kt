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
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import es.sebas1705.nanodemo.data.vision.VisionModel
import es.sebas1705.nanodemo.feature.lab.Experiment
import es.sebas1705.nanodemo.feature.lab.ExperimentCategory
import es.sebas1705.nanodemo.feature.lab.R
import es.sebas1705.nanodemo.feature.lab.common.LabTierSelector
import es.sebas1705.nanodemo.feature.lab.common.SmallNote
import es.sebas1705.nanodemo.feature.lab.common.thermalStatusLabelRes
import es.sebas1705.nanodemo.feature.lab.trace.PipelineTraceView
import es.sebas1705.nanodemo.feature.lab.trace.formatDuration

val visionExperiment = Experiment(
    id = "vision",
    category = ExperimentCategory.MEASUREMENT,
    title = R.string.lab_vision_title,
    subtitle = R.string.lab_vision_subtitle,
    icon = Icons.Filled.CenterFocusStrong,
    content = { VisionScreen() },
)

@Composable
fun VisionScreen(viewModel: VisionViewModel = hiltViewModel()) {
    val models by viewModel.models.collectAsState()
    val frame by viewModel.frame.collectAsState()
    val loading by viewModel.loading.collectAsState()
    val imageFailed by viewModel.imageFailed.collectAsState()
    val repeats by viewModel.repeats.collectAsState()
    val runs by viewModel.runs.collectAsState()
    val running by viewModel.running.collectAsState()
    val error by viewModel.error.collectAsState()
    val trace by viewModel.trace.collectAsState()
    val availability by viewModel.availability.collectAsState()
    val tier by viewModel.tier.collectAsState()
    val llm by viewModel.llm.collectAsState()
    val askingLlm by viewModel.askingLlm.collectAsState()

    LaunchedEffect(availability) { viewModel.applyDefaultIfNeeded(availability) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SmallNote(stringResource(R.string.vision_intro))
        PhotoPicker(frame, loading, imageFailed, viewModel::pick)
        ModelsCard(VisionModel.entries, models, viewModel::download, viewModel::downloadMissing)

        frame?.let { photo ->
            val boxes = runs.flatMap { run ->
                val color = if (run.model == VisionModel.FACE_DETECTOR) DemoColors.TierE else DemoColors.TierA
                run.detections.map { OverlayBox(it, color) }
            }
            DetectionImage(photo, boxes)
        }

        SectionLabel(stringResource(R.string.vision_repeats))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VISION_REPEAT_CHOICES.forEach { n ->
                FilterChip(selected = n == repeats, onClick = { viewModel.selectRepeats(n) }, label = { Text("$n×") })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = viewModel::run, enabled = frame != null && !running && !askingLlm && models.values.any { it == ModelState.Ready }) {
                Text(stringResource(if (running) R.string.vision_running else R.string.vision_run))
            }
            if (running) OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.vision_cancel)) }
        }
        error?.let { ErrorCard(it) }

        runs.forEach { ModelRunCard(it) }

        if (frame != null) {
            AppCard(Modifier.fillMaxWidth()) {
                SectionLabel(stringResource(R.string.vision_llm_title))
                Text(stringResource(R.string.vision_llm_hint), style = MaterialTheme.typography.bodySmall, color = DemoColors.Muted)
                LabTierSelector(tier, availability, viewModel::selectTier)
                if (!viewModel.supportsImages(tier)) {
                    Text(stringResource(R.string.vision_llm_no_images), style = MaterialTheme.typography.bodySmall, color = DemoColors.Danger)
                }
                Button(onClick = viewModel::askLlm, enabled = !askingLlm && !running && viewModel.supportsImages(tier)) {
                    Text(stringResource(if (askingLlm) R.string.vision_llm_asking else R.string.vision_llm_ask))
                }
                llm?.let { result ->
                    result.error?.let { ErrorCard(it) }
                    if (result.error == null) {
                        MarkdownText(result.answer)
                        val detector = runs.firstOrNull { it.model == VisionModel.OBJECT_DETECTOR }
                        val factor = detector?.let { slowdown(result.totalMs, it.warm?.medianMs?.toLong() ?: it.firstMs) }
                        Text(
                            buildList {
                                add(formatDuration(result.totalMs))
                                result.tokens?.let { add("~$it tok") }
                                add(stringResource(R.string.vision_llm_uploaded, formatBytes(result.uploadedBytes)))
                                factor?.let { add(stringResource(R.string.vision_llm_slower, "%.0f".format(it))) }
                            }.joinToString(" · "),
                            style = readoutStyle,
                            color = DemoColors.Muted,
                        )
                    }
                }
            }
        }

        PipelineTraceView(trace)
    }
}

@Composable
private fun ModelRunCard(run: ModelRun) {
    AppCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(run.model.labelRes()), style = MaterialTheme.typography.titleSmall, color = DemoColors.Ink, modifier = Modifier.weight(1f))
            Text(formatDuration(run.firstMs), style = readoutStyle, color = DemoColors.TierA)
        }
        if (run.summary.isNotBlank()) Text(run.summary, style = MaterialTheme.typography.bodyMedium, color = DemoColors.Ink)
        val stats = buildList {
            run.warm?.let { add(stringResource(R.string.vision_stats_warm, it.count, "%.0f".format(it.meanMs), it.minMs, it.maxMs)) }
            run.loadMs?.let { add(stringResource(R.string.vision_stats_load, formatDuration(it))) }
            run.pssDeltaKb?.let { add(stringResource(R.string.vision_stats_ram, "%+.1f".format(it / 1024.0))) }
            run.thermalStatus?.let { add(stringResource(thermalStatusLabelRes(it))) }
        }
        if (stats.isNotEmpty()) Text(stats.joinToString(" · "), style = readoutStyle, color = DemoColors.Muted)
    }
}

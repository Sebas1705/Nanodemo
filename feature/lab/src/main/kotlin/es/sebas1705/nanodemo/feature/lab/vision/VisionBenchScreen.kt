package es.sebas1705.nanodemo.feature.lab.vision

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import es.sebas1705.nanodemo.core.designsystem.AppCard
import es.sebas1705.nanodemo.core.designsystem.ErrorCard
import es.sebas1705.nanodemo.core.designsystem.SectionLabel
import es.sebas1705.nanodemo.core.designsystem.TierChip
import es.sebas1705.nanodemo.core.designsystem.channelLetter
import es.sebas1705.nanodemo.core.ui.DemoColors
import es.sebas1705.nanodemo.core.ui.readoutStyle
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.readableError
import es.sebas1705.nanodemo.feature.lab.Experiment
import es.sebas1705.nanodemo.feature.lab.ExperimentCategory
import es.sebas1705.nanodemo.feature.lab.R
import es.sebas1705.nanodemo.feature.lab.common.SmallNote
import es.sebas1705.nanodemo.feature.lab.common.isUsable
import es.sebas1705.nanodemo.feature.lab.trace.formatDuration

val visionBenchExperiment = Experiment(
    id = "visionbench",
    category = ExperimentCategory.MEASUREMENT,
    title = R.string.lab_visionbench_title,
    subtitle = R.string.lab_visionbench_subtitle,
    icon = Icons.Filled.ImageSearch,
    content = { VisionBenchScreen() },
)

@androidx.annotation.StringRes
private fun taskTitle(id: String): Int = when (id) {
    "count-red" -> R.string.visionbench_task_count
    "color" -> R.string.visionbench_task_color
    "spatial" -> R.string.visionbench_task_spatial
    "ocr-word" -> R.string.visionbench_task_ocr
    "ocr-small" -> R.string.visionbench_task_small_text
    "sum" -> R.string.visionbench_task_sum
    "chart" -> R.string.visionbench_task_chart
    else -> R.string.visionbench_task_receipt
}

@Composable
fun VisionBenchScreen(viewModel: VisionBenchViewModel = hiltViewModel()) {
    val availability by viewModel.availability.collectAsState()
    val setup by viewModel.setup.collectAsState()
    val samples by viewModel.samples.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val running by viewModel.running.collectAsState()
    val failure by viewModel.failure.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(availability) { viewModel.applyDefaultIfNeeded(availability) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SmallNote(stringResource(R.string.visionbench_intro))

        SectionLabel(stringResource(R.string.visionbench_engines))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(InferenceTier.entries) { tier ->
                val usable = availability.isUsable(tier) && viewModel.supportsImages(tier)
                TierChip(
                    tier = tier,
                    selected = tier in setup.tiers,
                    onClick = { if (usable) viewModel.toggleTier(tier) },
                    modifier = Modifier.alpha(if (usable) 1f else 0.4f),
                )
            }
        }

        SectionLabel(stringResource(R.string.visionbench_sizes))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (side in BENCH_SIDES) {
                FilterChip(
                    selected = side in setup.sides,
                    onClick = { viewModel.toggleSide(side) },
                    label = { Text(stringResource(R.string.visionbench_size, side)) },
                )
            }
        }

        val requests = viewModel.requestCount(setup)
        SmallNote(stringResource(R.string.visionbench_requests, requests))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = viewModel::start, enabled = !running && requests > 0) {
                Text(stringResource(if (running) R.string.vision_running else R.string.visionbench_run))
            }
            if (running) OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.vision_cancel)) }
        }
        failure?.let { ErrorCard(it) }

        progress?.let { p ->
            LinearProgressIndicator(progress = { if (p.total == 0) 0f else p.done.toFloat() / p.total }, modifier = Modifier.fillMaxWidth())
            val task = p.taskId?.let { stringResource(taskTitle(it)) }.orEmpty()
            Text(stringResource(R.string.visionbench_progress, p.done, p.total, task), style = readoutStyle, color = DemoColors.Muted)
        }

        if (samples.isNotEmpty()) {
            SectionLabel(stringResource(R.string.visionbench_summary))
            summarize(samples).forEach { SummaryCard(it) }
            OutlinedButton(onClick = { copy(context, toCsv(samples)) }) { Text(stringResource(R.string.visionbench_copy_csv)) }
        }

        SectionLabel(stringResource(R.string.visionbench_tasks))
        VisionTasks.all.forEach { task -> TaskCard(task, samples.filter { it.taskId == task.id }) }
    }
}

private fun copy(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("vision-benchmark", text))
}

@Composable
private fun SummaryCard(row: VisionBenchRow) {
    AppCard(Modifier.fillMaxWidth()) {
        Row {
            Text(
                stringResource(R.string.visionbench_row_title, row.tier.channelLetter().toString(), row.side),
                style = MaterialTheme.typography.titleSmall,
                color = DemoColors.Ink,
                modifier = Modifier.weight(1f),
            )
            Text(stringResource(R.string.visionbench_row_passed, row.passed, row.total), style = readoutStyle, color = DemoColors.TierC)
        }
        val facts = buildList {
            add(stringResource(R.string.visionbench_row_score, (row.meanScore * 100).toInt()))
            add(stringResource(R.string.visionbench_row_latency, formatDuration(row.meanLatencyMs)))
            add(stringResource(R.string.visionbench_row_upload, formatBytes(row.meanUploadBytes)))
            if (row.errors > 0) add(stringResource(R.string.visionbench_row_errors, row.errors))
        }
        Text(facts.joinToString(" · "), style = readoutStyle, color = DemoColors.Muted)
    }
}

@Composable
private fun TaskCard(task: VisionTask, samples: List<VisionBenchSample>) {
    val preview = remember(task.id) { drawScene(task.scene, 256).asImageBitmap() }
    AppCard(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(bitmap = preview, contentDescription = null, modifier = Modifier.size(96.dp).border(1.dp, DemoColors.Muted.copy(alpha = 0.4f)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(taskTitle(task.id)), style = MaterialTheme.typography.titleSmall, color = DemoColors.Ink)
                Text(task.prompt, style = MaterialTheme.typography.bodySmall, color = DemoColors.Muted)
            }
        }
        for (s in samples) {
            val mark = when {
                s.error != null -> "!"
                s.passed -> "✓"
                else -> "✗"
            }
            Text(
                "$mark ${s.tier.channelLetter()} · ${s.side} px · ${formatDuration(s.latencyMs)} · ${formatBytes(s.uploadBytes)}",
                style = readoutStyle,
                color = if (s.passed) DemoColors.TierC else DemoColors.Danger,
            )
            Text(s.error?.let(::readableError) ?: s.answer, style = MaterialTheme.typography.bodySmall, color = DemoColors.Ink, maxLines = 3)
        }
    }
}

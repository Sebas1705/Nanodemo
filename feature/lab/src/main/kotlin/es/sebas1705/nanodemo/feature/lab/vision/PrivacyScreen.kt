package es.sebas1705.nanodemo.feature.lab.vision

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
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
import es.sebas1705.nanodemo.feature.lab.Experiment
import es.sebas1705.nanodemo.feature.lab.ExperimentCategory
import es.sebas1705.nanodemo.feature.lab.R
import es.sebas1705.nanodemo.feature.lab.common.LabTierSelector
import es.sebas1705.nanodemo.feature.lab.common.SmallNote
import es.sebas1705.nanodemo.feature.lab.trace.PipelineTraceView

val privacyExperiment = Experiment(
    id = "privacy",
    category = ExperimentCategory.ARCHITECTURE,
    title = R.string.lab_privacy_title,
    subtitle = R.string.lab_privacy_subtitle,
    icon = Icons.Filled.BlurOn,
    content = { PrivacyScreen() },
)

@Composable
fun PrivacyScreen(viewModel: PrivacyViewModel = hiltViewModel()) {
    val models by viewModel.models.collectAsState()
    val frame by viewModel.frame.collectAsState()
    val loading by viewModel.loading.collectAsState()
    val imageFailed by viewModel.imageFailed.collectAsState()
    val availability by viewModel.availability.collectAsState()
    val tier by viewModel.tier.collectAsState()
    val mode by viewModel.mode.collectAsState()
    val compare by viewModel.compare.collectAsState()
    val report by viewModel.report.collectAsState()
    val running by viewModel.running.collectAsState()
    val failure by viewModel.failure.collectAsState()
    val trace by viewModel.trace.collectAsState()

    LaunchedEffect(availability) { viewModel.applyDefaultIfNeeded(availability) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SmallNote(stringResource(R.string.privacy_intro))
        PhotoPicker(frame, loading, imageFailed, viewModel::pick)
        FrameImage(frame)
        ModelsCard(privacyModels(mode), models, viewModel::download, viewModel::downloadMissing)

        SectionLabel(stringResource(R.string.privacy_hide))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = mode == HideMode.FACES, onClick = { viewModel.selectMode(HideMode.FACES) }, label = { Text(stringResource(R.string.privacy_mode_faces)) })
            FilterChip(selected = mode == HideMode.FACES_AND_PEOPLE, onClick = { viewModel.selectMode(HideMode.FACES_AND_PEOPLE) }, label = { Text(stringResource(R.string.privacy_mode_people)) })
        }

        SectionLabel(stringResource(R.string.hybrid_engine))
        LabTierSelector(tier, availability, viewModel::selectTier)
        if (!viewModel.supportsImages(tier)) {
            Text(stringResource(R.string.vision_llm_no_images), style = MaterialTheme.typography.bodySmall, color = DemoColors.Danger)
        }
        Row(
            modifier = Modifier.fillMaxWidth().toggleable(value = compare, role = Role.Switch, onValueChange = viewModel::setCompare),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Switch(checked = compare, onCheckedChange = null)
            Text(stringResource(R.string.privacy_compare), style = MaterialTheme.typography.bodyMedium, color = DemoColors.Ink)
        }
        if (compare) SmallNote(stringResource(R.string.privacy_compare_warning))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = viewModel::run, enabled = frame != null && !running && viewModel.supportsImages(tier) && privacyModels(mode).all { models[it] == ModelState.Ready }) {
                Text(stringResource(if (running) R.string.vision_running else R.string.privacy_run))
            }
            if (running) OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.vision_cancel)) }
        }

        failure?.let { ErrorCard(it) }
        report?.let { ReportCards(it) }
        PipelineTraceView(trace)
    }
}

@Composable
private fun ReportCards(report: PrivacyReport) {
    if (report.modelMissing) {
        ErrorCard(report.redactedError ?: stringResource(R.string.privacy_no_models))
        return
    }
    AppCard(Modifier.fillMaxWidth(), accent = if (report.verified) DemoColors.TierA else DemoColors.Danger) {
        Text(
            stringResource(if (report.verified) R.string.privacy_verdict_ok else R.string.privacy_verdict_leak),
            style = MaterialTheme.typography.titleSmall,
            color = if (report.verified) DemoColors.TierA else DemoColors.Danger,
        )
        Text(
            stringResource(R.string.privacy_counts, report.facesFound, report.peopleFound, report.hiddenRegions, report.facesRemaining, report.peopleRemaining),
            style = readoutStyle,
            color = DemoColors.Muted,
        )
        Text(
            stringResource(R.string.privacy_bytes, formatBytes(report.originalBytes), formatBytes(report.redactedBytes)),
            style = readoutStyle,
            color = DemoColors.Muted,
        )
    }
    SectionLabel(stringResource(if (report.blocked) R.string.privacy_not_sent else R.string.privacy_sent))
    FrameImage(report.redacted)
    if (report.blocked) return
    AnswerCard(stringResource(R.string.privacy_answer_redacted), report.redactedAnswer, report.redactedError)
    if (report.originalAnswer != null || report.originalError != null) {
        AnswerCard(stringResource(R.string.privacy_answer_original), report.originalAnswer, report.originalError)
    }
}

@Composable
private fun AnswerCard(title: String, answer: String?, error: String?) {
    AppCard(Modifier.fillMaxWidth()) {
        SectionLabel(title)
        if (error != null) ErrorCard(error) else if (answer != null) MarkdownText(answer)
    }
}

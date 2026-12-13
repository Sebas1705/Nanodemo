package es.sebas1705.nanodemo.feature.lab.vision

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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

val photoRagExperiment = Experiment(
    id = "photorag",
    category = ExperimentCategory.ARCHITECTURE,
    title = R.string.lab_photorag_title,
    subtitle = R.string.lab_photorag_subtitle,
    icon = Icons.Filled.PhotoLibrary,
    content = { PhotoRagScreen() },
)

private val TOP_K = listOf(2, 3, 4)

@Composable
fun PhotoRagScreen(viewModel: PhotoRagViewModel = hiltViewModel()) {
    val models by viewModel.models.collectAsState()
    val textModel by viewModel.textModel.collectAsState()
    val photos by viewModel.photos.collectAsState()
    val indexing by viewModel.indexing.collectAsState()
    val unreadable by viewModel.unreadable.collectAsState()
    val availability by viewModel.availability.collectAsState()
    val tier by viewModel.tier.collectAsState()
    val report by viewModel.report.collectAsState()
    val similar by viewModel.similar.collectAsState()
    val running by viewModel.running.collectAsState()
    val failure by viewModel.failure.collectAsState()
    val trace by viewModel.trace.collectAsState()

    LaunchedEffect(availability) { viewModel.applyDefaultIfNeeded(availability) }

    var question by rememberSaveable { mutableStateOf("") }
    var k by rememberSaveable { mutableIntStateOf(3) }
    var rewrite by rememberSaveable { mutableStateOf(true) }
    var compare by rememberSaveable { mutableStateOf(false) }
    val defaultQuestion = stringResource(R.string.photos_default_question)

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PHOTOS)) { viewModel.index(it) }
    val ready = PHOTO_RAG_MODELS.all { models[it] == ModelState.Ready } && textModel == ModelState.Ready

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SmallNote(stringResource(R.string.photos_intro))
        ModelsCard(PHOTO_RAG_MODELS, models, viewModel::download, viewModel::downloadMissing)
        TextModelCard(textModel, viewModel::downloadTextModel)

        Button(
            onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            enabled = ready && !running,
        ) { Text(stringResource(R.string.photos_pick, MAX_PHOTOS)) }
        if (!ready) SmallNote(stringResource(R.string.photos_need_models))
        indexing?.let {
            LinearProgressIndicator(progress = { if (it.total == 0) 0f else it.done.toFloat() / it.total }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.photos_indexing, it.done, it.total), style = readoutStyle, color = DemoColors.Muted)
        }
        if (unreadable > 0) ErrorCard(pluralStringResource(R.plurals.photos_unreadable, unreadable, unreadable))
        if (running) OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.vision_cancel)) }

        if (photos.isNotEmpty()) {
            SectionLabel(pluralStringResource(R.plurals.photos_collection, photos.size, photos.size))
            SmallNote(stringResource(R.string.photos_tap_hint))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(photos, key = { it.number }) { photo ->
                    Thumbnail(photo, stringResource(R.string.photos_tag, photo.number, photo.description)) { viewModel.findSimilar(photo, k) }
                }
            }

            SectionLabel(stringResource(R.string.photos_engine))
            LabTierSelector(tier, availability, viewModel::selectTier)
            if (!viewModel.supportsImages(tier)) {
                Text(stringResource(R.string.vision_llm_no_images), style = MaterialTheme.typography.bodySmall, color = DemoColors.Danger)
            }
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                label = { Text(stringResource(R.string.photos_question)) },
                placeholder = { Text(defaultQuestion) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.photos_top_k), style = MaterialTheme.typography.bodyMedium, color = DemoColors.Ink)
                for (value in TOP_K) FilterChip(selected = k == value, onClick = { k = value }, label = { Text("$value") })
            }
            ToggleRow(stringResource(R.string.photos_rewrite), rewrite) { rewrite = it }
            ToggleRow(stringResource(R.string.photos_compare), compare) { compare = it }

            Button(
                onClick = { viewModel.ask(question.ifBlank { defaultQuestion }, k, rewrite, compare) },
                enabled = !running && viewModel.supportsImages(tier),
            ) { Text(stringResource(if (running) R.string.vision_running else R.string.photos_ask)) }
        }

        failure?.let { ErrorCard(it) }
        similar?.let { result ->
            SectionLabel(stringResource(R.string.photos_similar_to, result.example.number))
            if (result.hits.isEmpty()) SmallNote(stringResource(R.string.photos_nothing_found)) else Hits(result.hits)
        }

        report?.let { r ->
            SectionLabel(stringResource(R.string.photos_retrieved))
            SmallNote(stringResource(R.string.photos_searched_for, r.searchQuery))
            if (r.rewriteFailed) SmallNote(stringResource(R.string.photos_rewrite_failed))
            r.failure?.let { ErrorCard(it) }
            if (r.hits.isNotEmpty()) Hits(r.hits)
            r.retrieved?.let { AnswerCard(stringResource(R.string.photos_answer_retrieved), it) }
            r.everything?.let { AnswerCard(stringResource(R.string.photos_answer_all), it) }
        }

        PipelineTraceView(trace)
    }
}

@Composable
private fun TextModelCard(state: ModelState, onDownload: () -> Unit) {
    AppCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.photos_text_model), style = MaterialTheme.typography.bodyMedium, color = DemoColors.Ink, modifier = Modifier.weight(1f))
            when (state) {
                ModelState.Ready -> Text(stringResource(R.string.vision_model_ready), style = readoutStyle, color = DemoColors.Muted)
                is ModelState.Downloading -> Text("${state.percent}%", style = readoutStyle, color = DemoColors.Muted)
                else -> OutlinedButton(onClick = onDownload) { Text(stringResource(R.string.vision_model_download)) }
            }
        }
        if (state is ModelState.Downloading) LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
        if (state is ModelState.Failed) {
            Text(state.message ?: stringResource(R.string.vision_model_download_error), style = MaterialTheme.typography.bodySmall, color = DemoColors.Danger)
        }
    }
}

@Composable
private fun Thumbnail(photo: IndexedPhoto, caption: String, onClick: (() -> Unit)? = null) {
    val bitmap = (photo.frame as? BitmapFrame)?.bitmap ?: return
    Column(
        modifier = Modifier.width(116.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = caption,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)),
        )
        Text(caption, style = MaterialTheme.typography.bodySmall, color = DemoColors.Muted, maxLines = 4)
    }
}

@Composable
private fun Hits(hits: List<PhotoHit>) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(hits, key = { it.photo.number }) { hit ->
            Thumbnail(hit.photo, stringResource(R.string.photos_hit, hit.photo.number, (hit.score * 100).toInt()))
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = DemoColors.Ink, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun AnswerCard(title: String, answer: PhotoAnswer) {
    AppCard(Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = DemoColors.Ink)
        FrameImage(answer.sheet, Modifier.padding(vertical = 4.dp))
        if (answer.error != null) ErrorCard(answer.error) else MarkdownText(answer.answer)
        val facts = buildList {
            add(pluralStringResource(R.plurals.photos_sent, answer.sent.size, answer.sent.size))
            add(stringResource(R.string.hybrid_uploaded, formatBytes(answer.uploadedBytes)))
            add(stringResource(R.string.hybrid_model_time, formatDuration(answer.modelMs)))
            answer.tokens?.let { add("~$it tok") }
            if (answer.error == null) {
                add(stringResource(R.string.photos_cited, answer.cited.joinToString(" ") { "[$it]" }.ifEmpty { "-" }))
            }
        }
        Text(facts.joinToString(" · "), style = readoutStyle, color = DemoColors.Muted)
    }
}

package es.sebas1705.nanodemo.feature.lab.vision

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import es.sebas1705.nanodemo.core.designsystem.AppCard
import es.sebas1705.nanodemo.core.designsystem.ErrorCard
import es.sebas1705.nanodemo.core.designsystem.SectionLabel
import es.sebas1705.nanodemo.core.ui.DemoColors
import es.sebas1705.nanodemo.core.ui.readoutStyle
import es.sebas1705.nanodemo.data.vision.VisionDetection
import es.sebas1705.nanodemo.data.vision.VisionModel
import es.sebas1705.nanodemo.feature.lab.R

/** A box drawn over the photo: where it is, the colour of its outline and the short text on it. */
data class OverlayBox(val detection: VisionDetection, val color: Color)

/** The photo with detection boxes drawn on top, keeping the photo's own aspect ratio. */
@Composable
fun DetectionImage(frame: BitmapFrame, boxes: List<OverlayBox>, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(frame.width.toFloat() / frame.height.toFloat())
            .clip(RoundedCornerShape(12.dp)),
    ) {
        Image(
            bitmap = frame.bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.matchParentSize(),
        )
        Canvas(Modifier.matchParentSize()) {
            for (b in boxes) {
                val box = b.detection.box
                drawRect(
                    color = b.color,
                    topLeft = Offset(box.left * size.width, box.top * size.height),
                    size = Size(box.width * size.width, box.height * size.height),
                    style = Stroke(width = 3.dp.toPx()),
                )
            }
        }
    }
}

/** Plain photo, same sizing as [DetectionImage]. */
@Composable
fun FrameImage(frame: VisionFrame?, modifier: Modifier = Modifier) {
    val bitmap = (frame as? BitmapFrame)?.bitmap ?: return
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(bitmap.width.toFloat() / bitmap.height.toFloat())
            .clip(RoundedCornerShape(12.dp)),
    )
}

/** Button that opens the system photo picker (no storage permission needed) and reports the chosen image. */
@Composable
fun PhotoPicker(
    frame: BitmapFrame?,
    loading: Boolean,
    failed: Boolean,
    onPicked: (android.net.Uri) -> Unit,
    modifier: Modifier = Modifier,
) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) onPicked(uri) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                Text(stringResource(if (frame == null) R.string.vision_pick_photo else R.string.vision_change_photo))
            }
            if (loading) Text(stringResource(R.string.vision_loading_photo), style = readoutStyle, color = DemoColors.Muted)
            else if (frame != null) {
                Text(stringResource(R.string.vision_photo_info, frame.width, frame.height, formatBytes(frame.uploadBytes)), style = readoutStyle, color = DemoColors.Muted)
            }
        }
        if (failed) ErrorCard(stringResource(R.string.vision_photo_failed))
    }
}

/** Download status of the models an experiment needs, with a button for the missing ones. */
@Composable
fun ModelsCard(
    needed: List<VisionModel>,
    states: Map<VisionModel, ModelState>,
    onDownload: (VisionModel) -> Unit,
    onDownloadMissing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AppCard(modifier.fillMaxWidth()) {
        SectionLabel(stringResource(R.string.vision_models_title))
        for (model in needed) {
            val state = states[model] ?: ModelState.Missing
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(model.labelRes()), style = MaterialTheme.typography.bodyMedium, color = DemoColors.Ink, modifier = Modifier.weight(1f))
                    Text(
                        text = when (state) {
                            ModelState.Ready -> stringResource(R.string.vision_model_ready)
                            ModelState.Missing -> formatBytes(model.approxBytes)
                            is ModelState.Downloading -> "${state.percent}%"
                            is ModelState.Failed -> stringResource(R.string.vision_model_failed)
                        },
                        style = readoutStyle,
                        color = if (state is ModelState.Failed) DemoColors.Danger else DemoColors.Muted,
                    )
                    if (state is ModelState.Missing || state is ModelState.Failed) {
                        OutlinedButton(onClick = { onDownload(model) }) { Text(stringResource(R.string.vision_model_download)) }
                    }
                }
                if (state is ModelState.Downloading) {
                    LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
                }
                if (state is ModelState.Failed) {
                    Text(
                        state.httpStatus?.let { stringResource(R.string.vision_model_http_error, it) } ?: (state.message ?: stringResource(R.string.vision_model_download_error)),
                        style = MaterialTheme.typography.bodySmall,
                        color = DemoColors.Danger,
                    )
                }
            }
        }
        if (needed.any { states[it] != ModelState.Ready && states[it] !is ModelState.Downloading }) {
            Button(onClick = onDownloadMissing, modifier = Modifier.padding(top = 4.dp)) { Text(stringResource(R.string.vision_models_download_all)) }
        }
    }
}

@androidx.annotation.StringRes
fun VisionModel.labelRes(): Int = when (this) {
    VisionModel.OBJECT_DETECTOR -> R.string.vision_model_objects
    VisionModel.IMAGE_CLASSIFIER -> R.string.vision_model_classifier
    VisionModel.FACE_DETECTOR -> R.string.vision_model_faces
    VisionModel.IMAGE_EMBEDDER -> R.string.vision_model_embedder
}

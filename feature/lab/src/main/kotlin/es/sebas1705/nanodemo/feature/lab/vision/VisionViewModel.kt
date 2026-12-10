package es.sebas1705.nanodemo.feature.lab.vision

import kotlinx.coroutines.CancellationException
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import es.sebas1705.nanodemo.core.common.DeviceProbe
import es.sebas1705.nanodemo.core.common.deviceDelta
import es.sebas1705.nanodemo.data.vision.LocalVisionService
import es.sebas1705.nanodemo.data.vision.NormBox
import es.sebas1705.nanodemo.data.vision.Timed
import es.sebas1705.nanodemo.data.vision.VisionDetection
import es.sebas1705.nanodemo.data.vision.VisionModel
import es.sebas1705.nanodemo.data.vision.cosine
import es.sebas1705.nanodemo.domain.models.ChatMessage
import es.sebas1705.nanodemo.domain.models.GenerationConfig
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.PipelineTrace
import es.sebas1705.nanodemo.domain.models.Role
import es.sebas1705.nanodemo.domain.models.StepKind
import es.sebas1705.nanodemo.domain.models.TierAvailability
import es.sebas1705.nanodemo.domain.usescases.inference.CapabilitiesOfUseCase
import es.sebas1705.nanodemo.domain.usescases.inference.ObserveAvailabilityUseCase
import es.sebas1705.nanodemo.domain.usescases.inference.RunStepUseCase
import es.sebas1705.nanodemo.feature.lab.R
import es.sebas1705.nanodemo.feature.lab.common.LabTexts
import es.sebas1705.nanodemo.feature.lab.common.usableTiers
import es.sebas1705.nanodemo.feature.lab.trace.PipelineRunner
import es.sebas1705.nanodemo.feature.lab.trace.asExecutor
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Choices of how many times each model runs on the photo; the first run is reported apart (cold). */
val VISION_REPEAT_CHOICES = listOf(1, 5, 10)

/** What one on-device model did with the photo. */
data class ModelRun(
    val model: VisionModel,
    /** First inference of the run; cold when `loadMs` is set. */
    val firstMs: Long,
    /** The following runs, `null` when only one was asked for. */
    val warm: LatencyStats?,
    /** Time spent loading the model into memory for this run, `null` when it was already loaded. */
    val loadMs: Long?,
    val pssDeltaKb: Long?,
    val thermalStatus: Int?,
    val summary: String,
    val detections: List<VisionDetection>,
)

/** What a language model answered about the same photo, to compare with the specialised models. */
data class LlmRun(
    val tier: InferenceTier,
    val answer: String,
    val error: String?,
    val totalMs: Long,
    val tokens: Int?,
    val uploadedBytes: Long,
)

@HiltViewModel
class VisionViewModel @Inject constructor(
    service: LocalVisionService,
    private val runStep: RunStepUseCase,
    private val labTexts: LabTexts,
    observeAvailability: ObserveAvailabilityUseCase,
    private val capabilitiesOf: CapabilitiesOfUseCase,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val workspace = VisionWorkspace(service, context, viewModelScope)
    private val pipeline = PipelineRunner(runStep.asExecutor(labTexts))
    private val probe = DeviceProbe(context)

    val models = workspace.models
    val frame = workspace.frame
    val loading = workspace.loading
    val imageFailed = workspace.imageFailed
    val availability: StateFlow<Map<InferenceTier, TierAvailability>> = observeAvailability()
    val trace: StateFlow<PipelineTrace> = pipeline.recorder.trace

    private val _repeats = MutableStateFlow(VISION_REPEAT_CHOICES[1])
    val repeats: StateFlow<Int> = _repeats.asStateFlow()

    private val _runs = MutableStateFlow<List<ModelRun>>(emptyList())
    val runs: StateFlow<List<ModelRun>> = _runs.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _tier = MutableStateFlow(InferenceTier.CLOUD_GEMINI)
    val tier: StateFlow<InferenceTier> = _tier.asStateFlow()

    private val _llm = MutableStateFlow<LlmRun?>(null)
    val llm: StateFlow<LlmRun?> = _llm.asStateFlow()

    private val _askingLlm = MutableStateFlow(false)
    val askingLlm: StateFlow<Boolean> = _askingLlm.asStateFlow()

    private var job: Job? = null
    private var llmJob: Job? = null
    private var defaultApplied = false

    fun pick(uri: Uri) {
        job?.cancel()
        llmJob?.cancel()
        _runs.value = emptyList()
        _llm.value = null
        workspace.pick(uri)
    }

    fun download(model: VisionModel) = workspace.download(model)
    fun downloadMissing() = workspace.downloadMissing(VisionModel.entries)
    fun selectRepeats(n: Int) { if (!_running.value) _repeats.value = n }

    fun selectTier(tier: InferenceTier) { _tier.value = tier }

    fun supportsImages(tier: InferenceTier): Boolean = capabilitiesOf(tier).images

    fun applyDefaultIfNeeded(availability: Map<InferenceTier, TierAvailability>) {
        if (defaultApplied) return
        val usable = availability.usableTiers().firstOrNull { supportsImages(it) } ?: return
        defaultApplied = true
        _tier.value = usable
    }

    fun run() {
        val photo = workspace.frame.value ?: return
        if (_running.value || _askingLlm.value) return
        _running.value = true
        _error.value = null
        _runs.value = emptyList()
        pipeline.recorder.reset()
        job = viewModelScope.launch {
            try {
                val repeats = _repeats.value
                for (model in VisionModel.entries) {
                    if (!workspace.isReady(model)) continue
                    val run = runModel(model, photo, repeats) ?: continue
                    _runs.update { it + run }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = e.message ?: e.javaClass.simpleName
            } finally {
                _running.value = false
            }
        }
    }

    private suspend fun runModel(model: VisionModel, photo: BitmapFrame, repeats: Int): ModelRun? {
        val port = workspace.port
        val boxes = mutableListOf<VisionDetection>()
        var summary = ""

        // One inference of `model`; the last call's content is what the summary describes.
        suspend fun once(): Timed<*>? = when (model) {
            VisionModel.OBJECT_DETECTOR -> port.detectObjects(photo)?.also { boxes.clear(); boxes += it.value; summary = it.value.describe() }
            VisionModel.IMAGE_CLASSIFIER -> port.classify(photo)?.also { summary = it.value.describeLabels() }
            VisionModel.FACE_DETECTOR -> port.detectFaces(photo)?.also {
                boxes.clear(); boxes += it.value
                summary = context.resources.getQuantityString(R.plurals.vision_faces_found, it.value.size, it.value.size)
            }
            VisionModel.IMAGE_EMBEDDER -> port.embed(photo)?.also { summary = context.getString(R.string.vision_embedding_dims, it.value.size) }
        }

        val id = pipeline.recorder.begin(StepKind.VISION, context.getString(model.labelRes()), input = "${photo.width}x${photo.height}")
        val before = probe.read()
        try {
            val first = once()
            if (first == null) {
                pipeline.recorder.fail(id, context.getString(R.string.vision_model_missing))
                return null
            }
            val warmSamples = (1 until repeats).mapNotNull { once()?.inferenceMs }
            val delta = deviceDelta(before, probe.read())

            // The embedder's summary gets a tiny semantic check: the photo against its own central crop.
            if (model == VisionModel.IMAGE_EMBEDDER) {
                val whole = port.embed(photo)?.value
                val centre = port.embed(port.crop(photo, NormBox(0.2f, 0.2f, 0.8f, 0.8f), 0f))?.value
                if (whole != null && centre != null) {
                    summary += " · " + context.getString(R.string.vision_embedding_similarity, "%.2f".format(cosine(whole, centre)))
                }
            }
            pipeline.recorder.finish(id, output = summary, detail = "${first.inferenceMs} ms")
            return ModelRun(
                model = model,
                firstMs = first.inferenceMs,
                warm = latencyStats(warmSamples),
                loadMs = first.loadMs,
                pssDeltaKb = delta.pssDeltaKb,
                thermalStatus = delta.thermalStatus,
                summary = summary,
                detections = boxes.toList(),
            )
        } catch (e: CancellationException) {
            pipeline.recorder.cancel(id)
            throw e
        } catch (e: Exception) {
            pipeline.recorder.fail(id, e.message ?: e.javaClass.simpleName)
            throw e
        }
    }

    /** Asks the selected language model what is in the same photo, to set against the specialised models. */
    fun askLlm() {
        val photo = workspace.frame.value ?: return
        if (_askingLlm.value || _running.value || !supportsImages(_tier.value)) return
        _askingLlm.value = true
        _llm.value = null
        val tier = _tier.value
        llmJob = viewModelScope.launch {
            try {
                val runner = PipelineRunner(runStep.asExecutor(labTexts), pipeline.recorder)
                val prompt = context.getString(R.string.vision_llm_prompt)
                val result = runner.generate(
                    kind = StepKind.GENERATE,
                    title = context.getString(R.string.vision_llm_step),
                    tier = tier,
                    messages = listOf(ChatMessage(Role.USER, prompt, photo.uri)),
                    config = GenerationConfig(maxOutputTokens = 200),
                )
                _llm.value = LlmRun(
                    tier = tier,
                    answer = result.text,
                    error = result.error,
                    totalMs = result.metric?.totalDurationMs ?: 0L,
                    tokens = result.metric?.responseTokens,
                    uploadedBytes = photo.uploadBytes + prompt.toByteArray().size,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = e.message ?: e.javaClass.simpleName
            } finally {
                _askingLlm.value = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }
}

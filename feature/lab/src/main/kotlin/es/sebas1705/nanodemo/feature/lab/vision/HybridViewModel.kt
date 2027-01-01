package es.sebas1705.nanodemo.feature.lab.vision

import kotlinx.coroutines.CancellationException
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import es.sebas1705.nanodemo.data.vision.LocalVisionService
import es.sebas1705.nanodemo.data.vision.VisionModel
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.PipelineTrace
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

/** Models the hybrid experiment uses: the detector to find and crop, the classifier to describe the scene. */
val HYBRID_MODELS = listOf(VisionModel.OBJECT_DETECTOR, VisionModel.IMAGE_CLASSIFIER)

@HiltViewModel
class HybridViewModel @Inject constructor(
    service: LocalVisionService,
    runStep: RunStepUseCase,
    labTexts: LabTexts,
    observeAvailability: ObserveAvailabilityUseCase,
    private val capabilitiesOf: CapabilitiesOfUseCase,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val workspace = VisionWorkspace(service, context, viewModelScope)
    private val pipeline = PipelineRunner(runStep.asExecutor(labTexts))
    private val runner = HybridRunner(pipeline, workspace.port, AndroidHybridTexts(context.resources))

    val models = workspace.models
    val frame = workspace.frame
    val loading = workspace.loading
    val imageFailed = workspace.imageFailed
    val availability: StateFlow<Map<InferenceTier, TierAvailability>> = observeAvailability()
    val trace: StateFlow<PipelineTrace> = pipeline.recorder.trace

    private val _tier = MutableStateFlow(InferenceTier.CLOUD_GEMINI)
    val tier: StateFlow<InferenceTier> = _tier.asStateFlow()

    private val _results = MutableStateFlow<List<HybridResult>>(emptyList())
    val results: StateFlow<List<HybridResult>> = _results.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _failure = MutableStateFlow<String?>(null)
    val failure: StateFlow<String?> = _failure.asStateFlow()

    private var job: Job? = null
    private var defaultApplied = false

    fun pick(uri: Uri) {
        job?.cancel()
        _failure.value = null
        _results.value = emptyList()
        workspace.pick(uri)
    }

    fun download(model: VisionModel) = workspace.download(model)
    fun downloadMissing() = workspace.downloadMissing(HYBRID_MODELS)
    fun selectTier(tier: InferenceTier) { if (!_running.value) _tier.value = tier }
    fun supportsImages(tier: InferenceTier): Boolean = capabilitiesOf(tier).images

    fun applyDefaultIfNeeded(availability: Map<InferenceTier, TierAvailability>) {
        if (defaultApplied) return
        val usable = availability.usableTiers().firstOrNull { supportsImages(it) } ?: return
        defaultApplied = true
        _tier.value = usable
    }

    fun run(question: String) {
        val photo = workspace.frame.value ?: return
        if (_running.value || question.isBlank() || !supportsImages(_tier.value)) return
        val tier = _tier.value
        _running.value = true
        _results.value = emptyList()
        _failure.value = null
        pipeline.recorder.reset()
        job = viewModelScope.launch {
            try {
                val analysis = runner.analyse(photo)
                for (strategy in HybridStrategy.entries) {
                    val result = runner.run(strategy, photo, question, tier, analysis)
                    _results.update { it + result }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _failure.value = e.message ?: e.javaClass.simpleName
            } finally {
                _running.value = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }
}

class AndroidHybridTexts(private val resources: android.content.res.Resources) : HybridTexts {
    override fun stepObjects() = resources.getString(R.string.hybrid_step_objects)
    override fun stepScene() = resources.getString(R.string.hybrid_step_scene)
    override fun stepCrop() = resources.getString(R.string.hybrid_step_crop)
    override fun stepAnswer(strategy: HybridStrategy) = resources.getString(R.string.hybrid_step_answer, resources.getString(strategy.label))
    override fun objectsDetail(count: Int, ms: Long) = resources.getQuantityString(R.plurals.hybrid_objects_detail, count, count, ms)
    override fun cropDetail(label: String, widthPx: Int, heightPx: Int, bytes: String) = resources.getString(R.string.hybrid_crop_detail, label, widthPx, heightPx, bytes)
    override fun cropFallback() = resources.getString(R.string.hybrid_crop_fallback)
    override fun noModels() = resources.getString(R.string.hybrid_no_models)
    override fun fullPrompt(question: String) = question
    override fun cropPrompt(question: String, region: String, objects: String) = resources.getString(R.string.hybrid_prompt_crop, region, objects, question)
    override fun textPrompt(question: String, objects: String, scene: String) = resources.getString(R.string.hybrid_prompt_text, objects, scene, question)
}

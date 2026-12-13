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
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Models the privacy filter needs: faces always, the object detector when whole people are hidden too. */
fun privacyModels(mode: HideMode): List<VisionModel> =
    if (mode == HideMode.FACES_AND_PEOPLE) listOf(VisionModel.FACE_DETECTOR, VisionModel.OBJECT_DETECTOR) else listOf(VisionModel.FACE_DETECTOR)

@HiltViewModel
class PrivacyViewModel @Inject constructor(
    service: LocalVisionService,
    runStep: RunStepUseCase,
    labTexts: LabTexts,
    observeAvailability: ObserveAvailabilityUseCase,
    private val capabilitiesOf: CapabilitiesOfUseCase,
    @ApplicationContext context: Context,
) : ViewModel() {

    private val workspace = VisionWorkspace(service, context, viewModelScope)
    private val pipeline = PipelineRunner(runStep.asExecutor(labTexts))
    private val runner = PrivacyRunner(pipeline, workspace.port, AndroidPrivacyTexts(context.resources))

    val models = workspace.models
    val frame = workspace.frame
    val loading = workspace.loading
    val imageFailed = workspace.imageFailed
    val availability: StateFlow<Map<InferenceTier, TierAvailability>> = observeAvailability()
    val trace: StateFlow<PipelineTrace> = pipeline.recorder.trace

    private val _tier = MutableStateFlow(InferenceTier.CLOUD_GEMINI)
    val tier: StateFlow<InferenceTier> = _tier.asStateFlow()

    private val _mode = MutableStateFlow(HideMode.FACES)
    val mode: StateFlow<HideMode> = _mode.asStateFlow()

    private val _compare = MutableStateFlow(false)
    val compare: StateFlow<Boolean> = _compare.asStateFlow()

    private val _report = MutableStateFlow<PrivacyReport?>(null)
    val report: StateFlow<PrivacyReport?> = _report.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _failure = MutableStateFlow<String?>(null)
    val failure: StateFlow<String?> = _failure.asStateFlow()

    private var job: Job? = null
    private var defaultApplied = false

    fun pick(uri: Uri) {
        job?.cancel()
        _failure.value = null
        _report.value = null
        workspace.pick(uri)
    }

    fun download(model: VisionModel) = workspace.download(model)
    fun downloadMissing() = workspace.downloadMissing(privacyModels(_mode.value))
    fun selectTier(tier: InferenceTier) { if (!_running.value) _tier.value = tier }
    fun selectMode(mode: HideMode) { if (!_running.value) _mode.value = mode }
    fun setCompare(value: Boolean) { if (!_running.value) _compare.value = value }
    fun supportsImages(tier: InferenceTier): Boolean = capabilitiesOf(tier).images

    fun applyDefaultIfNeeded(availability: Map<InferenceTier, TierAvailability>) {
        if (defaultApplied) return
        val usable = availability.usableTiers().firstOrNull { supportsImages(it) } ?: return
        defaultApplied = true
        _tier.value = usable
    }

    fun run() {
        val photo = workspace.frame.value ?: return
        if (_running.value || !supportsImages(_tier.value)) return
        _running.value = true
        _report.value = null
        _failure.value = null
        pipeline.recorder.reset()
        job = viewModelScope.launch {
            try {
                _report.value = runner.run(photo, _tier.value, _mode.value, _compare.value)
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

class AndroidPrivacyTexts(private val resources: android.content.res.Resources) : PrivacyTexts {
    override fun stepFaces() = resources.getString(R.string.privacy_step_faces)
    override fun stepPeople() = resources.getString(R.string.privacy_step_people)
    override fun stepMosaic() = resources.getString(R.string.privacy_step_mosaic)
    override fun stepVerify() = resources.getString(R.string.privacy_step_verify)
    override fun stepAnswerRedacted() = resources.getString(R.string.privacy_step_answer_redacted)
    override fun stepAnswerOriginal() = resources.getString(R.string.privacy_step_answer_original)
    override fun facesDetail(count: Int, ms: Long) = resources.getQuantityString(R.plurals.privacy_faces_detail, count, count, ms)
    override fun mosaicDetail(regions: Int, before: String, after: String) = resources.getQuantityString(R.plurals.privacy_mosaic_detail, regions, regions, before, after)
    override fun verifyDetail(facesRemaining: Int, peopleRemaining: Int) =
        resources.getString(R.string.privacy_verify_detail, facesRemaining, peopleRemaining)
    override fun noModels() = resources.getString(R.string.privacy_no_models)
    override fun notSent() = resources.getString(R.string.privacy_not_sent)
    override fun prompt() = resources.getString(R.string.privacy_prompt)
}

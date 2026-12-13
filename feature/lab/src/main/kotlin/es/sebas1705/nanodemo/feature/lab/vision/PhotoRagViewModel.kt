package es.sebas1705.nanodemo.feature.lab.vision

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import es.sebas1705.nanodemo.data.embeddings.LocalEmbeddingService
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Image models visual RAG indexes with; the text embedder is downloaded separately. */
val PHOTO_RAG_MODELS = listOf(VisionModel.OBJECT_DETECTOR, VisionModel.IMAGE_CLASSIFIER, VisionModel.IMAGE_EMBEDDER)

const val MAX_PHOTOS = 16

/** Photos are only needed small: the local models look at a few hundred pixels and each sheet cell is 384. */
private const val INDEX_SIDE = 640

data class IndexingState(val done: Int, val total: Int)

data class SimilarResult(val example: IndexedPhoto, val hits: List<PhotoHit>)

@HiltViewModel
class PhotoRagViewModel @Inject constructor(
    service: LocalVisionService,
    private val embeddings: LocalEmbeddingService,
    runStep: RunStepUseCase,
    labTexts: LabTexts,
    observeAvailability: ObserveAvailabilityUseCase,
    private val capabilitiesOf: CapabilitiesOfUseCase,
    @ApplicationContext context: Context,
) : ViewModel() {

    private val workspace = VisionWorkspace(service, context, viewModelScope)
    private val pipeline = PipelineRunner(runStep.asExecutor(labTexts))
    private val runner = PhotoRagRunner(pipeline, workspace.port, { embeddings.embed(it) }, AndroidPhotoRagTexts(context.resources))

    val models = workspace.models
    val availability: StateFlow<Map<InferenceTier, TierAvailability>> = observeAvailability()
    val trace: StateFlow<PipelineTrace> = pipeline.recorder.trace

    private val _textModel = MutableStateFlow<ModelState>(if (embeddings.isAvailable()) ModelState.Ready else ModelState.Missing)
    val textModel: StateFlow<ModelState> = _textModel.asStateFlow()

    private val _photos = MutableStateFlow<List<IndexedPhoto>>(emptyList())
    val photos: StateFlow<List<IndexedPhoto>> = _photos.asStateFlow()

    private val _indexing = MutableStateFlow<IndexingState?>(null)
    val indexing: StateFlow<IndexingState?> = _indexing.asStateFlow()

    /** Photos of the last selection that could not be read or indexed. */
    private val _unreadable = MutableStateFlow(0)
    val unreadable: StateFlow<Int> = _unreadable.asStateFlow()

    private val _tier = MutableStateFlow(InferenceTier.CLOUD_GEMINI)
    val tier: StateFlow<InferenceTier> = _tier.asStateFlow()

    private val _report = MutableStateFlow<PhotoRagReport?>(null)
    val report: StateFlow<PhotoRagReport?> = _report.asStateFlow()

    private val _similar = MutableStateFlow<SimilarResult?>(null)
    val similar: StateFlow<SimilarResult?> = _similar.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _failure = MutableStateFlow<String?>(null)
    val failure: StateFlow<String?> = _failure.asStateFlow()

    private var job: Job? = null
    private var textDownload: Job? = null
    private var defaultApplied = false

    fun download(model: VisionModel) = workspace.download(model)
    fun downloadMissing() = workspace.downloadMissing(PHOTO_RAG_MODELS)

    fun downloadTextModel() {
        if (textDownload?.isActive == true || _textModel.value == ModelState.Ready) return
        _textModel.value = ModelState.Downloading(0)
        textDownload = viewModelScope.launch {
            embeddings.download()
                .catch { e -> _textModel.value = ModelState.Failed(null, e.message) }
                .collect { _textModel.value = ModelState.Downloading(it.coerceAtMost(99)) }
            if (embeddings.isAvailable()) _textModel.value = ModelState.Ready
        }
    }

    fun selectTier(tier: InferenceTier) { if (!_running.value) _tier.value = tier }
    fun supportsImages(tier: InferenceTier): Boolean = capabilitiesOf(tier).images

    fun applyDefaultIfNeeded(availability: Map<InferenceTier, TierAvailability>) {
        if (defaultApplied) return
        val usable = availability.usableTiers().firstOrNull { supportsImages(it) } ?: return
        defaultApplied = true
        _tier.value = usable
    }

    /** Replaces the collection with the picked photos and indexes them one by one. */
    fun index(uris: List<Uri>) {
        if (uris.isEmpty() || _running.value) return
        val chosen = uris.take(MAX_PHOTOS)
        _photos.value = emptyList()
        _report.value = null
        _similar.value = null
        _unreadable.value = 0
        workspace.port.clear()
        pipeline.recorder.reset()
        launchRun {
            _indexing.value = IndexingState(0, chosen.size)
            chosen.forEachIndexed { i, uri ->
                try {
                    val frame = workspace.port.load(uri, INDEX_SIDE)
                    // Numbers stay consecutive when a photo is skipped.
                    val photo = runner.index(_photos.value.size + 1, frame)
                    _photos.update { it + photo }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _unreadable.update { it + 1 }
                }
                _indexing.value = IndexingState(i + 1, chosen.size)
            }
        }
    }

    fun ask(question: String, k: Int, rewrite: Boolean, compareWithAll: Boolean) {
        if (_running.value || question.isBlank() || _photos.value.isEmpty() || !supportsImages(_tier.value)) return
        _report.value = null
        _similar.value = null
        pipeline.recorder.reset()
        launchRun { _report.value = runner.ask(_photos.value, question, _tier.value, k, rewrite, compareWithAll) }
    }

    fun findSimilar(example: IndexedPhoto, k: Int) {
        if (_running.value) return
        _report.value = null
        pipeline.recorder.reset()
        launchRun { _similar.value = SimilarResult(example, runner.similar(_photos.value, example, k)) }
    }

    fun cancel() {
        job?.cancel()
    }

    private fun launchRun(block: suspend () -> Unit) {
        _running.value = true
        _failure.value = null
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _failure.value = e.message ?: e.javaClass.simpleName
            } finally {
                _running.value = false
                _indexing.value = null
            }
        }
    }
}

class AndroidPhotoRagTexts(private val resources: Resources) : PhotoRagTexts {
    override fun stepIndex(number: Int) = resources.getString(R.string.photos_step_index, number)
    override fun stepRewrite() = resources.getString(R.string.photos_step_rewrite)
    override fun stepRetrieve() = resources.getString(R.string.photos_step_retrieve)
    override fun stepSheet() = resources.getString(R.string.photos_step_sheet)
    override fun stepAnswerRetrieved() = resources.getString(R.string.photos_step_answer_retrieved)
    override fun stepAnswerAll() = resources.getString(R.string.photos_step_answer_all)
    override fun retrieveDetail(hits: String) = resources.getString(R.string.photos_retrieve_detail, hits)
    override fun sheetDetail(count: Int, bytes: String) = resources.getQuantityString(R.plurals.photos_sheet_detail, count, count, bytes)
    override fun noTextModel() = resources.getString(R.string.photos_no_text_model)
    override fun nothingFound() = resources.getString(R.string.photos_nothing_found)
    override fun nothingSeen() = resources.getString(R.string.photos_nothing_seen)
    override fun rewritePrompt(question: String) = resources.getString(R.string.photos_prompt_rewrite, question)
    override fun answerPrompt(question: String, catalogue: String) = resources.getString(R.string.photos_prompt_answer, catalogue, question)
}

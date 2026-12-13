package es.sebas1705.nanodemo.feature.lab.vision

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import es.sebas1705.nanodemo.data.vision.LocalVisionService
import es.sebas1705.nanodemo.domain.models.InferenceTier
import es.sebas1705.nanodemo.domain.models.TierAvailability
import es.sebas1705.nanodemo.domain.usescases.inference.CapabilitiesOfUseCase
import es.sebas1705.nanodemo.domain.usescases.inference.ObserveAvailabilityUseCase
import es.sebas1705.nanodemo.domain.usescases.inference.RunStepUseCase
import es.sebas1705.nanodemo.feature.lab.common.LabTexts
import es.sebas1705.nanodemo.feature.lab.common.usableTiers
import es.sebas1705.nanodemo.feature.lab.trace.asExecutor
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

data class VisionBenchSetup(val tiers: Set<InferenceTier> = emptySet(), val sides: Set<Int> = setOf(512))

data class VisionBenchProgress(val done: Int, val total: Int, val taskId: String?)

@HiltViewModel
class VisionBenchViewModel @Inject constructor(
    service: LocalVisionService,
    runStep: RunStepUseCase,
    labTexts: LabTexts,
    observeAvailability: ObserveAvailabilityUseCase,
    private val capabilitiesOf: CapabilitiesOfUseCase,
    @ApplicationContext context: Context,
) : ViewModel() {

    private val port = AndroidVisionPort(service, context)
    private val runner = VisionBenchRunner(runStep.asExecutor(labTexts), AndroidSceneRenderer(port))

    val availability: StateFlow<Map<InferenceTier, TierAvailability>> = observeAvailability()

    private val _setup = MutableStateFlow(VisionBenchSetup())
    val setup: StateFlow<VisionBenchSetup> = _setup.asStateFlow()

    private val _samples = MutableStateFlow<List<VisionBenchSample>>(emptyList())
    val samples: StateFlow<List<VisionBenchSample>> = _samples.asStateFlow()

    private val _progress = MutableStateFlow<VisionBenchProgress?>(null)
    val progress: StateFlow<VisionBenchProgress?> = _progress.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _failure = MutableStateFlow<String?>(null)
    val failure: StateFlow<String?> = _failure.asStateFlow()

    private var job: Job? = null
    private var defaultApplied = false

    fun supportsImages(tier: InferenceTier): Boolean = capabilitiesOf(tier).images

    /** Only one engine is pre-selected: every extra one multiplies the requests against rate-limited APIs. */
    fun applyDefaultIfNeeded(availability: Map<InferenceTier, TierAvailability>) {
        if (defaultApplied) return
        val usable = availability.usableTiers().firstOrNull { supportsImages(it) } ?: return
        defaultApplied = true
        _setup.update { it.copy(tiers = setOf(usable)) }
    }

    fun toggleTier(tier: InferenceTier) {
        if (_running.value || !supportsImages(tier)) return
        _setup.update { it.copy(tiers = if (tier in it.tiers) it.tiers - tier else it.tiers + tier) }
    }

    fun toggleSide(side: Int) {
        if (_running.value) return
        _setup.update { it.copy(sides = if (side in it.sides) it.sides - side else it.sides + side) }
    }

    fun requestCount(setup: VisionBenchSetup): Int = runner.requestCount(setup.tiers.size, setup.sides.size)

    fun start() {
        val setup = _setup.value
        if (_running.value || requestCount(setup) == 0) return
        port.clear()
        _samples.value = emptyList()
        _failure.value = null
        _running.value = true
        job = viewModelScope.launch {
            try {
                runner.run(
                    tiers = InferenceTier.entries.filter { it in setup.tiers },
                    sides = setup.sides.sorted(),
                    onProgress = { done, total, _, task -> _progress.value = VisionBenchProgress(done, total, task) },
                    onSample = { sample -> _samples.update { it + sample } },
                )
            } catch (e: IOException) {
                // Rendering writes a JPEG; a full disk must not crash the screen.
                _failure.value = e.message ?: e.javaClass.simpleName
            } finally {
                _running.value = false
                _progress.value = null
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    override fun onCleared() = port.clear()
}

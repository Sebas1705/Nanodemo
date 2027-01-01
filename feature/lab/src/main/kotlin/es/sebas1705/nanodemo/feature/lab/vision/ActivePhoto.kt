package es.sebas1705.nanodemo.feature.lab.vision

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The one photo the experiments work on. Picking another drops the current one at once, so nothing can run on the old
 * photo while the new one loads or after it fails, and only the latest pick can become active.
 */
class ActivePhoto<S, T : Any>(
    private val scope: CoroutineScope,
    private val load: suspend (S) -> T,
    /** Releases every loaded photo except the argument. */
    private val release: (keep: T?) -> Unit,
) {
    private val _frame = MutableStateFlow<T?>(null)
    val frame: StateFlow<T?> = _frame.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    /** Set when the picked file could not be decoded as an image. */
    private val _failed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    private var job: Job? = null

    fun pick(source: S) {
        job?.cancel()
        _frame.value = null
        _failed.value = false
        _loading.value = true
        release(null)
        job = scope.launch {
            try {
                val loaded = load(source)
                ensureActive()
                _frame.value = loaded
                release(loaded)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                _failed.value = true
            } finally {
                // A replaced load must not end the spinner of the one that replaced it.
                if (isActive) _loading.value = false
            }
        }
    }
}

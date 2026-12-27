package com.whisperlm.app.ml.models

import android.net.Uri
import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.core.di.AppScope
import com.whisperlm.app.core.inWords
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A model on its way into the app, or what became of it. */
data class ModelImport(val fraction: Float, val error: String? = null, val arrived: Boolean = false) {
    val copying: Boolean get() = error == null && !arrived
}

/** Copies chosen model files, one after the other. Gigabytes take a while, so leaving the screen does not end it. */
@Singleton
class ModelImporter @Inject constructor(
    private val store: ModelStore,
    private val wakefulness: Wakefulness,
    @AppScope private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<ModelImport?>(null)
    val state: StateFlow<ModelImport?> = _state

    /** Models that have just arrived. */
    private val _arrived = MutableSharedFlow<ModelFile>(extraBufferCapacity = 4)
    val arrived: SharedFlow<ModelFile> = _arrived

    private val queue = Mutex()
    private var job: Job? = null

    fun add(uris: List<Uri>) {
        job = scope.launch {
            queue.withLock { wakefulness.hold("models").use { bring(uris) } }
        }
    }

    private suspend fun bring(uris: List<Uri>) {
        var failure: String? = null
        for ((i, uri) in uris.withIndex()) {
            _state.value = ModelImport(i / uris.size.toFloat())
            try {
                _arrived.emit(store.add(uri, null) { _state.value = ModelImport((i + it) / uris.size) })
            } catch (e: CancellationException) {
                _state.value = null
                throw e
            } catch (e: Exception) {
                // The other files may still be good.
                failure = e.inWords("Το αρχείο δεν διαβάζεται.")
            }
        }
        _state.value = ModelImport(1f, failure, arrived = failure == null)
    }

    fun cancel() {
        job?.cancel()
    }

    /** The person has read how it ended. */
    fun dismiss() = _state.update { if (it?.copying == false) null else it }
}

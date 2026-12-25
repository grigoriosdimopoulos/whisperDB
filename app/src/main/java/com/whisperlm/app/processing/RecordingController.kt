package com.whisperlm.app.processing

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.whisperlm.app.core.Notifications
import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.core.audio.AudioImporter
import com.whisperlm.app.core.audio.Recorder
import com.whisperlm.app.core.di.AppScope
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.inWords
import com.whisperlm.app.data.DialogueRepository
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.Closeable
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface RecordingState {
    data object Idle : RecordingState

    /** @param cutOff nothing can be heard at the moment, see [Recorder.cutOff] */
    data class Active(val elapsedMs: Long, val level: Float, val paused: Boolean, val cutOff: Boolean = false) : RecordingState
    data object Saving : RecordingState
    data class Failed(val reason: String) : RecordingState
}

/** Sound files on their way into the memory. */
data class ImportState(val fraction: Float, val error: String? = null)

/** Starts and stops recordings. Lives outside the screens, so leaving one does not end a recording. */
@Singleton
class RecordingController @Inject constructor(
    @ApplicationContext private val context: Context,
    @AppScope private val scope: CoroutineScope,
    private val files: AppFiles,
    private val dialogues: DialogueRepository,
    private val processor: Processor,
    private val importer: AudioImporter,
    private val wakefulness: Wakefulness,
) {
    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    val state: StateFlow<RecordingState> = _state

    /** Ids of new conversations, as soon as their sound is safely stored. */
    private val _saved = MutableSharedFlow<Long>(extraBufferCapacity = 4)
    val saved: SharedFlow<Long> = _saved

    private val _importing = MutableStateFlow<ImportState?>(null)
    val importing: StateFlow<ImportState?> = _importing
    private val importQueue = Mutex()

    private var recorder: Recorder? = null
    private var awake: Closeable? = null
    private var startedAt = 0L
    private var watcher: Job? = null
    private var file: File? = null

    /** The permission for the microphone must have been given. */
    @Synchronized
    fun start() {
        if (recorder != null || _state.value is RecordingState.Saving) return
        val target = files.newRecording()
        val fresh = Recorder(target)
        _state.value = RecordingState.Active(0, 0f, false)
        try {
            // First the service: Android 14 only allows the microphone in the background to a service that is already running.
            ContextCompat.startForegroundService(context, Intent(context, RecordingService::class.java))
            fresh.start()
        } catch (e: Exception) {
            target.delete()
            _state.value = RecordingState.Failed("Το μικρόφωνο δεν είναι διαθέσιμο. Μήπως το χρησιμοποιεί άλλη εφαρμογή;")
            return
        }
        recorder = fresh
        file = target
        awake = wakefulness.hold("recording")
        startedAt = System.currentTimeMillis()
        watcher = scope.launch {
            launch { fresh.level.collect { level -> update { it.copy(level = level) } } }
            launch { fresh.elapsedMs.collect { ms -> update { it.copy(elapsedMs = ms) } } }
            launch { fresh.cutOff.collect { cutOff -> update { it.copy(cutOff = cutOff) } } }
            // The microphone can be taken away from us, for example by a phone call.
            while (fresh.isRunning) delay(300)
            if (recorder === fresh) stop()
        }
    }

    fun togglePause() {
        val active = recorder ?: return
        active.paused = !active.paused
        update { it.copy(paused = active.paused, cutOff = false) }
    }

    /** Ends the recording and keeps it. */
    @Synchronized
    fun stop() {
        val active = recorder ?: return
        val target = file!!
        val held = awake
        recorder = null
        file = null
        _state.value = RecordingState.Saving
        scope.launch(Dispatchers.IO) {
            watcher?.cancel()
            val waveform = active.stop()
            val durationMs = active.elapsedMs.value
            if (durationMs < MIN_LENGTH_MS) {
                target.delete()
                _state.value = RecordingState.Failed(
                    if (active.failure != null) "Το μικρόφωνο σταμάτησε να απαντά." else "Η ηχογράφηση ήταν πολύ σύντομη και δεν κρατήθηκε.",
                )
                return@launch
            }
            val id = dialogues.create(target, titleFor(startedAt), startedAt, durationMs, waveform)
            _saved.emit(id)
            _state.value = RecordingState.Idle
            processor.wake()
        }.invokeOnCompletion { held?.close() }
    }

    /** Ends the recording and throws it away. */
    @Synchronized
    fun discard() {
        val active = recorder ?: return
        val target = file!!
        val held = awake
        recorder = null
        file = null
        _state.value = RecordingState.Idle
        scope.launch(Dispatchers.IO) {
            watcher?.cancel()
            active.stop()
            target.delete()
        }.invokeOnCompletion { held?.close() }
    }

    fun dismissError() = _state.update { if (it is RecordingState.Failed) RecordingState.Idle else it }

    /** Brings sound files into the memory, one after the other. */
    fun import(uris: List<Uri>) {
        scope.launch(Dispatchers.IO) {
            importQueue.withLock { wakefulness.hold("import").use { bring(uris) } }
        }
    }

    private suspend fun bring(uris: List<Uri>) {
        var failure: String? = null
        for ((i, uri) in uris.withIndex()) {
            val target = files.newRecording()
            try {
                _importing.value = ImportState(i / uris.size.toFloat())
                val sound = importer.importFrom(uri, target) { _importing.value = ImportState((i + it) / uris.size) }
                val date = sound.recordedAt ?: System.currentTimeMillis()
                val id = dialogues.create(target, sound.name.ifBlank { titleFor(date) }, date, sound.durationMs, sound.waveform)
                _saved.emit(id)
                processor.wake()
            } catch (e: CancellationException) {
                target.delete()
                throw e
            } catch (e: Exception) {
                // The other files may still be good.
                target.delete()
                failure = e.inWords("Το αρχείο δεν διαβάζεται.")
            }
        }
        _importing.value = failure?.let { ImportState(0f, it) }
    }

    fun dismissImportError() = _importing.update { if (it?.error != null) null else it }

    private inline fun update(change: (RecordingState.Active) -> RecordingState.Active) =
        _state.update { if (it is RecordingState.Active) change(it) else it }

    companion object {
        private const val MIN_LENGTH_MS = 1_500L
        private val TITLE = DateTimeFormatter.ofPattern("EEEE, HH:mm", Locale.forLanguageTag("el"))

        /** «Συνομιλία, Παρασκευή, 18:30» until somebody finds a better name. */
        fun titleFor(epochMs: Long): String {
            val time = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
            val part = when (time.hour) {
                in 5..11 -> "Πρωινή συνομιλία"
                in 12..16 -> "Μεσημεριανή συνομιλία"
                in 17..20 -> "Απογευματινή συνομιλία"
                else -> "Βραδινή συνομιλία"
            }
            return "$part, ${TITLE.format(time).replaceFirstChar { it.titlecase() }}"
        }
    }
}

/** Keeps the microphone open while the screen is off, with a notification that says so. */
@AndroidEntryPoint
class RecordingService : Service() {
    @Inject lateinit var controller: RecordingController
    @Inject lateinit var notifications: Notifications
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        when (intent?.action) {
            ACTION_PAUSE -> controller.togglePause()
            ACTION_STOP -> controller.stop()
        }
        var told = controller.state.value as? RecordingState.Active ?: RecordingState.Active(0, 0f, false)
        val shown = runCatching { goToForeground(Notifications.RECORDING, notifications.recording(told), type) }.isSuccess
        if (!shown) {
            stopSelf()
            return START_NOT_STICKY
        }
        scope.coroutineContext.cancelChildren()
        scope.launch {
            controller.state.collect { state ->
                when (state) {
                    // Only when it is news: the same notification twice in a row can make Android miss the second.
                    is RecordingState.Active -> if (state.paused != told.paused || state.cutOff != told.cutOff) {
                        told = state
                        notifications.update(Notifications.RECORDING, notifications.recording(state))
                    }
                    // Only the service itself knows when it is safe to stop it.
                    is RecordingState.Idle, is RecordingState.Failed -> stopSelf(startId)
                    is RecordingState.Saving -> Unit
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "stop"
        const val ACTION_PAUSE = "pause"
    }
}

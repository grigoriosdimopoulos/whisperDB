package com.whisperlm.app.ml.speaker

import android.content.Context
import com.whisperlm.app.core.audio.WavFile
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.hasRoomFor
import com.whisperlm.app.ml.NativeRuntime
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Runs [Diarizer] and [TrackMaker] with the models that ship inside the app. They are loaded only while needed. */
@Singleton
class SpeakerEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val files: AppFiles,
    private val runtime: NativeRuntime,
) {
    private val mutex = Mutex()
    private val threads get() = runtime.cores.second.coerceIn(2, 4)

    suspend fun diarize(audio: File, onProgress: (Float) -> Unit): Diarization = use { models ->
        WavFile(audio).use { Diarizer(models).diarize(it, onProgress) }
    }

    /** Null when there is too little speech to learn from. */
    suspend fun voicePrint(audio: File): VoicePrint? = use { models -> WavFile(audio).use { Diarizer(models).voicePrint(it) } }

    /**
     * Writes what each of the voices says to [target], one after the other.
     *
     * @param split whether voices that speak at the same time are pulled apart. That needs [Separator.MEMORY] for a while,
     *   and is left out as well where the phone does not have it
     */
    suspend fun takeApart(audio: File, who: Diarization, target: File, split: Boolean, onProgress: (Float) -> Unit): Tracks = use { models ->
        Separator(lazy { files.bundled("voices", "voice-separation.onnx") }, threads).use { separator ->
            val splitter = separator.takeIf { split && context.hasRoomFor(Separator.MEMORY) }
            WavFile(audio).use { TrackMaker(splitter, models).make(it, who, target, onProgress) }
        }
    }

    private suspend fun <T> use(block: suspend (SpeakerModels) -> T): T = mutex.withLock {
        withContext(Dispatchers.Default) {
            // The weights of the first one are in a file of their own, which it looks for next to itself.
            files.bundled("models", "model_q4.onnx_data")
            SpeakerModels(files.bundled("models", "speaker-diarization.onnx"), files.bundled("models", "speaker-embedding.onnx"), threads).use { block(it) }
        }
    }
}

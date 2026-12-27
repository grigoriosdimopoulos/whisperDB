package com.whisperlm.app.ml.speaker

import com.whisperlm.app.core.audio.WavFile
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.ml.NativeRuntime
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Runs [Diarizer] with the models that ship inside the app. They are loaded only while needed. */
@Singleton
class SpeakerEngine @Inject constructor(private val files: AppFiles, private val runtime: NativeRuntime) {
    private val mutex = Mutex()

    suspend fun diarize(audio: File, onProgress: (Float) -> Unit): Diarization = use { diarizer ->
        WavFile(audio).use { diarizer.diarize(it, onProgress) }
    }

    /** Null when there is too little speech to learn from. */
    suspend fun voicePrint(audio: File): VoicePrint? = use { diarizer -> WavFile(audio).use(diarizer::voicePrint) }

    private suspend fun <T> use(block: suspend (Diarizer) -> T): T = mutex.withLock {
        withContext(Dispatchers.Default) {
            SpeakerModels(
                files.bundled("models", "speaker-segmentation.onnx"),
                files.bundled("models", "speaker-embedding.onnx"),
                threads = runtime.cores.second.coerceIn(2, 4),
            ).use { block(Diarizer(it)) }
        }
    }
}

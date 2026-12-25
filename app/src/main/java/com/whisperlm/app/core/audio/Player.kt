package com.whisperlm.app.core.audio

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player as Media3Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlaybackState(
    val file: File? = null,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val failed: Boolean = false,
)

/** Plays one recording. Must be used from the main thread and released with its screen. */
class Player(context: Context, scope: CoroutineScope) {
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state

    /** When set, playback pauses there: used to play a single sentence. */
    private var stopAtMs: Long? = null

    private val exo = ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        // Listening goes on when the screen goes off.
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()

    init {
        exo.addListener(object : Media3Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = publish()

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Media3Player.STATE_ENDED) {
                    exo.pause()
                    exo.seekTo(0)
                }
                publish()
            }

            override fun onPlayerError(error: PlaybackException) = _state.update { it.copy(playing = false, failed = true) }
        })
        scope.launch {
            while (isActive) {
                if (exo.isPlaying) {
                    publish()
                    if (stopAtMs?.let { exo.currentPosition >= it } == true) {
                        stopAtMs = null
                        exo.pause()
                    }
                }
                delay(40)
            }
        }
    }

    fun load(file: File) {
        if (_state.value.file == file && !_state.value.failed) return
        stopAtMs = null
        _state.value = PlaybackState(file = file, speed = _state.value.speed)
        exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        exo.prepare()
    }

    fun toggle() {
        stopAtMs = null
        if (exo.isPlaying) exo.pause() else exo.play()
    }

    fun pause() = exo.pause()

    fun seekTo(ms: Long) {
        stopAtMs = null
        exo.seekTo(ms.coerceAtLeast(0))
        publish()
    }

    fun play(file: File, fromMs: Long, untilMs: Long? = null) {
        load(file)
        exo.seekTo(fromMs.coerceAtLeast(0))
        stopAtMs = untilMs
        exo.play()
        publish()
    }

    fun setSpeed(speed: Float) {
        exo.playbackParameters = PlaybackParameters(speed)
        _state.update { it.copy(speed = speed) }
    }

    fun release() = exo.release()

    private fun publish() = _state.update {
        it.copy(
            playing = exo.isPlaying,
            positionMs = exo.currentPosition,
            durationMs = exo.duration.takeIf { d -> d != C.TIME_UNSET } ?: it.durationMs,
        )
    }
}

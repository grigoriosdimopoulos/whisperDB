package com.whisperlm.app.ui.brain

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.GLSurfaceView
import android.view.Choreographer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.whisperlm.app.core.settings.BrainQuality
import kotlin.math.max

/** The brain behind all screens. */
@Composable
fun BrainBackground(brain: Brain, quality: BrainQuality, modifier: Modifier = Modifier) {
    if (quality == BrainQuality.Off || brain.unavailable) {
        Box(modifier.fillMaxSize().background(STILL))
        return
    }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    key(quality) {
        val surface = remember { BrainSurface(context, brain, calm = quality == BrainQuality.Calm) }
        AndroidView({ surface }, modifier.fillMaxSize())
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> surface.start()
                    Lifecycle.Event.ON_PAUSE -> surface.stop()
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                surface.stop()
            }
        }
    }
    if (quality == BrainQuality.Full) TiltEffect(brain)
}

private class BrainSurface(context: Context, brain: Brain, private val calm: Boolean) : GLSurfaceView(context), Choreographer.FrameCallback {
    private val renderer = BrainRenderer(context.assets, brain, calm)
    private val brain = brain
    private var running = false
    private var lastFrame = 0L

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun start() {
        if (running) return
        running = true
        onResume()
        lastFrame = 0
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun stop() {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        onPause()
    }

    /** Draws at 60 or 30 frames per second, also on a 120 Hz screen: nobody sees more in slow light, but the battery does. */
    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        Choreographer.getInstance().postFrameCallback(this)
        val interval = 1f / if (brain.sharing) 20 else if (calm) 30 else 60
        renderer.interval = interval
        if (brain.unavailable || frameTimeNanos - lastFrame < (max(interval, renderer.pause) * 1e9f).toLong() - 2_000_000) return
        lastFrame = frameTimeNanos
        requestRender()
    }
}

/** Holding the phone at a different angle shows the brain from a slightly different side. */
@Composable
private fun TiltEffect(brain: Brain) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val manager = context.getSystemService(SensorManager::class.java)
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        val listener = object : SensorEventListener {
            private var usualX = Float.NaN
            private var usualY = 0f

            override fun onSensorChanged(event: SensorEvent) {
                val x = event.values[1]
                val y = event.values[0]
                if (usualX.isNaN()) {
                    usualX = x
                    usualY = y
                }
                // Whatever angle the phone is held at for a while becomes the new middle.
                usualX += (x - usualX) * 0.01f
                usualY += (y - usualY) * 0.01f
                brain.tiltX = ((x - usualX) * 5f).coerceIn(-1f, 1f)
                brain.tiltY = ((usualY - y) * 5f).coerceIn(-1f, 1f)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (sensor != null) manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
                Lifecycle.Event.ON_PAUSE -> manager?.unregisterListener(listener)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            manager?.unregisterListener(listener)
        }
    }
}

/** What a screen wants from the brain while it is open. */
@Composable
fun BrainMood(region: Region, dim: Float, activity: Float = 0f) {
    val brain = LocalBrain.current
    LaunchedEffect(region) { brain.region = region }
    LaunchedEffect(dim) { brain.dim = dim }
    LaunchedEffect(activity) { brain.activity = activity }
}

private val STILL = Brush.verticalGradient(listOf(Color(0xFF05060F), Color(0xFF10103A), Color(0xFF0B0A1F)))

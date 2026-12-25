package com.whisperlm.app.ui.brain

import android.content.res.AssetManager
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Draws the brain: tissue, then all fibres and cells as light that adds up, then a
 * glow around everything bright, then the development into colours of the screen.
 */
internal class BrainRenderer(private val assets: AssetManager, private val brain: Brain, private val calm: Boolean) : GLSurfaceView.Renderer {
    private class Program(val id: Int) {
        private val locations = HashMap<String, Int>()
        operator fun get(name: String): Int = locations.getOrPut(name) { glGetUniformLocation(id, name) }
    }

    private class Target(val texture: Int, val buffer: Int, val width: Int, val height: Int)

    // Growing takes a moment and nobody waits for it: until then it is night.
    @Volatile private var grown: BrainNetwork? = null
    private lateinit var network: BrainNetwork
    private lateinit var activity: BrainActivity

    /** What is made with the next frame. One thing at a time, because the app waits for this thread now and then. */
    private var step = 0

    /** From 0, dark, to 1: the first light comes slowly. */
    private var dawn = 0f

    init {
        thread(name = "brain-growth") { grown = BrainNetwork(seed = 7, count = if (calm) 110 else 150) }
    }

    private lateinit var fiber: Program
    private lateinit var cell: Program
    private lateinit var tissue: Program
    private lateinit var down: Program
    private lateinit var up: Program
    private lateinit var develop: Program
    private var fiberArray = 0
    private var cellArray = 0
    private var emptyArray = 0
    private var spikeTexture = 0
    private var neuronTexture = 0
    private lateinit var spikeBuffer: FloatBuffer
    private lateinit var neuronBuffer: FloatBuffer

    private var width = 1
    private var height = 1
    private var main: Target? = null
    private val chain = ArrayList<Target>()

    private val pacer = Pacer(calm)

    /** Time between frames that is aimed for, in seconds. */
    @Volatile var interval = 1 / 60f

    /** Seconds this phone needs between two pictures to have time for other things. */
    @Volatile var pause = 0f
        private set

    private var lastNanos = 0L
    private var time = 0f
    private var level = 0f
    private var voice = 0f
    private var dim = 0f
    private var tiltX = 0f
    private var tiltY = 0f

    private var from = brain.region
    private var to = brain.region
    private var flight = 1f
    private var flightTime = FLIGHT_SECONDS
    private var approach = 0f
    private var touchX = 0.5f
    private var touchY = 0.5f
    private var touchAge = 100f

    private val view = FloatArray(16)
    private val projection = FloatArray(16)
    private var broken = false

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = guarded {
        // After a while in the background everything may be gone; then this is called again.
        main = null
        chain.clear()
        step = 0
    }

    /** Makes the next piece of what is needed to draw. True when everything is there. */
    private fun ready(): Boolean {
        val own = grown ?: return false
        when (step) {
            0 -> fiber = program("fiber.vert", "fiber.frag")
            1 -> cell = program("cell.vert", "cell.frag")
            2 -> tissue = program("screen.vert", "tissue.frag")
            3 -> down = program("screen.vert", "down.frag")
            4 -> up = program("screen.vert", "up.frag")
            5 -> develop = program("screen.vert", "develop.frag")
            6 -> {
                if (!::network.isInitialized) {
                    network = own
                    activity = BrainActivity(own.neurons)
                }
                createScene()
                lastNanos = 0
            }
            else -> return true
        }
        step++
        return false
    }

    private fun createScene() {
        val arrays = IntArray(3)
        glGenVertexArrays(3, arrays, 0)
        fiberArray = arrays[0]
        cellArray = arrays[1]
        emptyArray = arrays[2]

        glBindVertexArray(fiberArray)
        upload(GL_ARRAY_BUFFER, network.vertices)
        for (i in 0..2) attribute(i, 4, 48, i * 16)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffer())
        val indices = ByteBuffer.allocateDirect(network.indices.size * 4).order(ByteOrder.nativeOrder())
        indices.asIntBuffer().put(network.indices)
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, network.indices.size * 4, indices, GL_STATIC_DRAW)

        glBindVertexArray(cellArray)
        upload(GL_ARRAY_BUFFER, floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        attribute(0, 2, 0, 0)
        upload(GL_ARRAY_BUFFER, network.sprites)
        for (i in 1..2) {
            attribute(i, 4, 32, (i - 1) * 16)
            glVertexAttribDivisor(i, 1)
        }
        glBindVertexArray(0)

        val n = network.neurons.size
        spikeTexture = texture(n, 1, GL_RGBA32F, GL_RGBA, GL_FLOAT, GL_NEAREST)
        neuronTexture = texture(n, 1, GL_RGBA32F, GL_RGBA, GL_FLOAT, GL_NEAREST)
        spikeBuffer = floats(n * 4)
        neuronBuffer = floats(n * 4)
        check("creating the scene")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) = guarded {
        this.width = max(1, width)
        this.height = max(1, height)
        createTargets()
    }

    override fun onDrawFrame(gl: GL10?) = guarded {
        if (!ready()) {
            glBindFramebuffer(GL_FRAMEBUFFER, 0)
            glClearColor(5 / 255f, 6 / 255f, 15 / 255f, 1f)
            glClear(GL_COLOR_BUFFER_BIT)
            return@guarded
        }
        val now = System.nanoTime()
        val real = if (lastNanos == 0L) interval else (now - lastNanos) / 1e9f
        lastNanos = now
        // While the graphics processor also thinks, slow pictures say nothing about it.
        if (brain.sharing) pacer.forget() else if (pacer.measure(real, interval)) {
            pause = pacer.effort.pause
            createTargets()
        }
        val dt = min(real, 0.25f)
        time += dt
        dawn = min(1f, dawn + dt / DAWN_SECONDS)
        live(dt)
        moveCamera(dt)

        val target = main ?: return@guarded
        glDisable(GL_DEPTH_TEST)
        glDisable(GL_CULL_FACE)
        glDisable(GL_SCISSOR_TEST)
        sendNeurons()

        glBindFramebuffer(GL_FRAMEBUFFER, target.buffer)
        glViewport(0, 0, target.width, target.height)
        drawTissue()
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        drawNetwork()
        glDisable(GL_BLEND)
        glBindVertexArray(emptyArray)
        drawGlow(target)
        drawResult(target)
    }

    private fun live(dt: Float) {
        val follow = { current: Float, goal: Float, speed: Float -> current + (goal - current) * (1 - exp(-dt * speed)) }
        level = follow(level, brain.activity, 2.5f)
        voice = follow(voice, brain.voice, 14f)
        dim = follow(dim, brain.dim, 3f)
        tiltX = follow(tiltX, brain.tiltX, 5f)
        tiltY = follow(tiltY, brain.tiltY, 5f)
        touchAge += dt

        while (true) {
            when (val event = brain.events.poll() ?: break) {
                is Brain.Event.Touch -> {
                    touchX = event.x
                    touchY = 1 - event.y
                    touchAge = 0f
                    nearest(event.x * 2 - 1, 1 - event.y * 2, 0.55f)?.let { activity.fire(it, time) }
                }
                is Brain.Event.Spark -> repeat(event.count) {
                    val x = (Math.random() * 1.6 - 0.8).toFloat()
                    val y = (Math.random() * 1.6 - 0.8).toFloat()
                    nearest(x, y, 2f)?.let { activity.fire(it, time) }
                }
                Brain.Event.Arrive -> approach = 1f
            }
        }
        activity.step(time, dt, rate = 0.07f + level * 0.55f + voice * 1.1f)
    }

    private fun moveCamera(dt: Float) {
        val wanted = brain.region
        if (wanted != to) {
            // A new wish in the middle of a flight starts from the nearer end.
            from = if (flight < 0.5f) from else to
            to = wanted
            flight = 0f
            flightTime = FLIGHT_SECONDS
        }
        flight = min(1f, flight + dt / flightTime)
        approach = max(0f, approach - dt / APPROACH_SECONDS)

        val t = flight
        val ease = if (t < 0.5f) 4 * t * t * t else 1 - (-2 * t + 2).let { it * it * it } / 2
        val middle = sin(PI.toFloat() * t)
        val s = time * 0.06f
        val drift = Vec3(sin(s) * 0.55f, sin(s * 0.8f + 1.57f) * 0.45f, sin(s * 0.6f) * 0.5f)
        val way = to.at - from.at
        val direction = (
            Vec3.mix(from.look, to.look, ease) + Vec3(sin(s * 0.7f) * 0.10f + tiltX * 0.16f, sin(s * 0.9f) * 0.08f + tiltY * 0.16f, 0f) +
                // While flying, look a little to where we are going.
                (if (flight < 1f) way.unit() * (0.55f * middle) else Vec3(0f, 0f, 0f))
            ).unit()
        // Coming in from far away, fast first and then slower and slower.
        val back = approach * approach * approach * 11f
        val eye = Vec3.mix(from.at, to.at, ease) + drift + Vec3(0f, middle * way.length * 0.10f, 0f) - direction * back
        lookAt(eye, direction)

        val portrait = width < height
        val degrees = 62f * (if (portrait) 1f else 0.8f) + 15f * middle * (if (flight < 1f) 1f else 0f) + voice * 3f
        perspective(degrees * PI.toFloat() / 180f, width / height.toFloat())
    }

    /** The cell closest to a point on the screen, both in units of -1 to 1. */
    private fun nearest(x: Float, y: Float, within: Float): Int? {
        var best = -1
        var bestDistance = within
        for ((i, neuron) in network.neurons.withIndex()) {
            val p = neuron.at
            val vx = view[0] * p.x + view[4] * p.y + view[8] * p.z + view[12]
            val vy = view[1] * p.x + view[5] * p.y + view[9] * p.z + view[13]
            val vz = view[2] * p.x + view[6] * p.y + view[10] * p.z + view[14]
            if (vz > -1.5f || vz < -16f) continue
            val sx = projection[0] * vx / -vz - x
            val sy = projection[5] * vy / -vz - y
            // Of two cells behind the finger the nearer one feels it.
            val distance = sqrt(sx * sx + sy * sy) - vz * 0.018f
            if (distance < bestDistance) {
                bestDistance = distance
                best = i
            }
        }
        return best.takeIf { it >= 0 }
    }

    private fun sendNeurons() {
        spikeBuffer.position(0)
        spikeBuffer.put(activity.spikes).position(0)
        neuronBuffer.position(0)
        for ((i, neuron) in network.neurons.withIndex()) {
            neuronBuffer.put(neuron.color.x).put(neuron.color.y).put(neuron.color.z).put(activity.excitement[i])
        }
        neuronBuffer.position(0)
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D, neuronTexture)
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, network.neurons.size, 1, GL_RGBA, GL_FLOAT, neuronBuffer)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, spikeTexture)
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, network.neurons.size, 1, GL_RGBA, GL_FLOAT, spikeBuffer)
    }

    private fun drawTissue() {
        val p = tissue
        glUseProgram(p.id)
        glBindVertexArray(emptyArray)
        aspect(p["uAspect"])
        val t = flight
        glUniform1f(p["uTime"], time)
        glUniform3f(p["uDeep"], 0.0022f, 0.0026f, 0.0085f)
        color(p["uTint"], Vec3.mix(from.tint, to.tint, t))
        color(p["uTint2"], Vec3.mix(from.tint2, to.tint2, t))
        glUniform4f(p["uDrift"], -view[2], -view[6], 0f, level)
        glUniform4f(p["uTouch"], touchX, touchY, touchAge, if (touchAge < 3f) 1f else 0f)
        glUniform1f(p["uVoice"], voice)
        glDrawArrays(GL_TRIANGLES, 0, 3)
    }

    private fun drawNetwork() {
        for (p in arrayOf(fiber, cell)) {
            glUseProgram(p.id)
            glUniformMatrix4fv(p["uView"], 1, false, view, 0)
            glUniformMatrix4fv(p["uProjection"], 1, false, projection, 0)
            glUniform3f(p["uFocus"], 5.2f + 0.7f * sin(time * 0.17f), 0.018f, 0.0011f * if (width < height) 1f else 0.8f)
            glUniform3f(p["uFog"], 3.5f, 0.16f, 0f)
            glUniform1f(p["uTime"], time)
            glUniform1i(p["uSpikes"], 0)
            glUniform1i(p["uNeurons"], 1)
            color(p["uSignal"], Vec3.mix(from.signal, to.signal, flight))
            glUniform2f(p["uLevel"], 0.52f + 0.10f * level + 0.15f * voice, 0.95f + 0.35f * voice)
            if (p === fiber) {
                glBindVertexArray(fiberArray)
                glDrawElements(GL_TRIANGLES, if (pacer.effort.fine) network.indices.size else network.coarseIndices, GL_UNSIGNED_INT, 0)
            } else {
                glBindVertexArray(cellArray)
                glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, network.spriteCount)
            }
        }
    }

    private fun drawGlow(target: Target) {
        glUseProgram(down.id)
        glUniform1i(down["uImage"], 0)
        var source = target
        for ((i, step) in chain.withIndex()) {
            glBindFramebuffer(GL_FRAMEBUFFER, step.buffer)
            glViewport(0, 0, step.width, step.height)
            glBindTexture(GL_TEXTURE_2D, source.texture)
            glUniform2f(down["uTexel"], 0.5f / step.width, 0.5f / step.height)
            glUniform1f(down["uThreshold"], if (i == 0) 0.08f else 0f)
            glDrawArrays(GL_TRIANGLES, 0, 3)
            source = step
        }
        glUseProgram(up.id)
        glUniform1i(up["uImage"], 0)
        glUniform1f(up["uGain"], 0.85f)
        glEnable(GL_BLEND)
        for (i in chain.lastIndex downTo 1) {
            val small = chain[i]
            val large = chain[i - 1]
            glBindFramebuffer(GL_FRAMEBUFFER, large.buffer)
            glViewport(0, 0, large.width, large.height)
            glBindTexture(GL_TEXTURE_2D, small.texture)
            glUniform2f(up["uTexel"], 0.5f / small.width, 0.5f / small.height)
            glDrawArrays(GL_TRIANGLES, 0, 3)
        }
        glDisable(GL_BLEND)
    }

    private fun drawResult(target: Target) {
        val p = develop
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, width, height)
        glUseProgram(p.id)
        glUniform1i(p["uImage"], 0)
        glUniform1i(p["uGlow"], 1)
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_2D, chain.first().texture)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, target.texture)
        aspect(p["uAspect"])
        glUniform1f(p["uTime"], time)
        glUniform4f(p["uLook"], 0.55f + 0.15f * voice, 1.5f * dawn * dawn, 0.62f, dim)
        glUniform1f(p["uFringe"], 0.006f)
        glDrawArrays(GL_TRIANGLES, 0, 3)
    }

    private fun createTargets() {
        (chain + listOfNotNull(main)).forEach {
            glDeleteFramebuffers(1, intArrayOf(it.buffer), 0)
            glDeleteTextures(1, intArrayOf(it.texture), 0)
        }
        chain.clear()
        val scale = min(1f, sqrt(pacer.effort.pixels / (width.toFloat() * height)))
        val w = max(8, (width * scale).roundToInt())
        val h = max(8, (height * scale).roundToInt())
        main = target(w, h)
        for (i in 1..5) chain += target(max(2, w shr i), max(2, h shr i))
    }

    /** Uses the leanest format with room for strong light that this phone can draw into. */
    private fun target(w: Int, h: Int): Target {
        val formats = arrayOf(
            intArrayOf(GL_R11F_G11F_B10F, GL_RGB, GL_HALF_FLOAT), intArrayOf(GL_RGBA16F, GL_RGBA, GL_HALF_FLOAT), intArrayOf(GL_RGBA8, GL_RGBA, GL_UNSIGNED_BYTE),
        )
        for ((internal, format, type) in formats) {
            val texture = texture(w, h, internal, format, type, GL_LINEAR)
            val buffer = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
            glBindFramebuffer(GL_FRAMEBUFFER, buffer)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0)
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) return Target(texture, buffer, w, h)
            glDeleteFramebuffers(1, intArrayOf(buffer), 0)
            glDeleteTextures(1, intArrayOf(texture), 0)
            while (glGetError() != GL_NO_ERROR) Unit
        }
        error("no usable framebuffer format")
    }

    private fun texture(w: Int, h: Int, internal: Int, format: Int, type: Int, filter: Int): Int {
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, id)
        glTexImage2D(GL_TEXTURE_2D, 0, internal, w, h, 0, format, type, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        return id
    }

    private fun buffer(): Int = IntArray(1).also { glGenBuffers(1, it, 0) }[0]

    private fun upload(target: Int, data: FloatArray) {
        glBindBuffer(target, buffer())
        glBufferData(target, data.size * 4, floats(data.size).put(data).position(0), GL_STATIC_DRAW)
    }

    private fun attribute(index: Int, size: Int, stride: Int, offset: Int) {
        glEnableVertexAttribArray(index)
        glVertexAttribPointer(index, size, GL_FLOAT, false, stride, offset)
    }

    private fun floats(count: Int): FloatBuffer = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun source(name: String): String = assets.open("brain/$name").bufferedReader().use { it.readText() }

    private fun program(vertex: String, fragment: String): Program {
        val id = glCreateProgram()
        for ((type, name) in listOf(GL_VERTEX_SHADER to vertex, GL_FRAGMENT_SHADER to fragment)) {
            val shader = glCreateShader(type)
            glShaderSource(shader, source(name))
            glCompileShader(shader)
            val ok = IntArray(1).also { glGetShaderiv(shader, GL_COMPILE_STATUS, it, 0) }[0]
            check(ok != 0) { "shader: " + glGetShaderInfoLog(shader) }
            glAttachShader(id, shader)
            glDeleteShader(shader)
        }
        glLinkProgram(id)
        val ok = IntArray(1).also { glGetProgramiv(id, GL_LINK_STATUS, it, 0) }[0]
        check(ok != 0) { "program: " + glGetProgramInfoLog(id) }
        return Program(id)
    }

    private fun color(location: Int, c: Vec3) = glUniform3f(location, c.x, c.y, c.z)

    private fun aspect(location: Int) =
        if (width < height) glUniform2f(location, 1f, height / width.toFloat()) else glUniform2f(location, width / height.toFloat(), 1f)

    private fun lookAt(eye: Vec3, direction: Vec3) {
        val z = direction * -1f
        val x = Vec3(0f, 1f, 0f).cross(z).unit()
        val y = z.cross(x)
        val rows = arrayOf(x, y, z)
        for (i in 0..2) {
            view[i] = rows[i].x
            view[4 + i] = rows[i].y
            view[8 + i] = rows[i].z
            view[12 + i] = -rows[i].dot(eye)
            view[4 * i + 3] = 0f
        }
        view[15] = 1f
    }

    private fun perspective(fovY: Float, aspect: Float) {
        val f = 1 / tan(fovY / 2)
        projection.fill(0f)
        projection[0] = f / aspect
        projection[5] = f
        projection[10] = (FAR + NEAR) / (NEAR - FAR)
        projection[11] = -1f
        projection[14] = 2 * FAR * NEAR / (NEAR - FAR)
    }

    private fun check(step: String) {
        val error = glGetError()
        check(error == GL_NO_ERROR) { "OpenGL error $error after $step" }
    }

    /** A beautiful background must never be the reason for a crash. */
    private inline fun guarded(block: () -> Unit) {
        if (broken) return
        try {
            block()
        } catch (e: Exception) {
            Log.e("Brain", "cannot draw", e)
            broken = true
            brain.unavailable = true
        }
    }

    private companion object {
        const val FLIGHT_SECONDS = 1.5f
        const val APPROACH_SECONDS = 3.2f
        const val DAWN_SECONDS = 1.3f
        const val NEAR = 0.1f
        const val FAR = 60f
    }
}

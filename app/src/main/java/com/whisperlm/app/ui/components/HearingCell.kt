package com.whisperlm.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.theme.Ink
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.isActive

/** What the cell is doing; it changes its colours and its pulse. */
enum class CellMood(internal val core: Color, internal val branch: Color, internal val signal: Color, internal val calling: Float) {
    /** Waits to be touched. */
    Rest(Ink.Teal, Color(0xFF4E63E6), Color(0xFFA9FFF6), 0.9f),
    Hearing(Ink.Coral, Color(0xFFC05AA0), Color(0xFFFFE3A8), 3f),
    Paused(Color(0xFF8A86C8), Color(0xFF4A4C8A), Color(0xFFC9C6F5), 0.25f),
}

private const val TAU = 2 * PI.toFloat()
private const val DENDRITES = 9
private const val STEPS = 14
private const val FORK_STEPS = 7
private val LAYER_WIDTH = floatArrayOf(1.25f, 0.70f, 0.26f)
private val LAYER_ALPHA = floatArrayOf(0.20f, 0.34f, 0.62f)

/**
 * A nerve cell that hears. Sound comes in at the tips of its branches, runs to the
 * middle as signals and makes the whole cell swell.
 */
private class CellBody {
    private val random = Random(5)

    private class Branch(val angle: Float, val length: Float, val bend: Float, val phase: Float, val forks: List<Fork>)
    private class Fork(val at: Float, val turn: Float, val length: Float)

    private val branches = List(DENDRITES) { i ->
        Branch(
            angle = (i + (random.nextFloat() - 0.5f) * 0.55f) * TAU / DENDRITES, length = 0.255f + random.nextFloat() * 0.075f,
            bend = (random.nextFloat() - 0.5f) * 1.5f, phase = random.nextFloat() * TAU,
            forks = List(2) { k ->
                Fork(0.38f + 0.27f * k + random.nextFloat() * 0.1f, (if (k % 2 == i % 2) 1 else -1) * (0.55f + random.nextFloat() * 0.45f), 0.45f + random.nextFloat() * 0.25f)
            },
        )
    }

    // Signals on their way in: which branch, how far from the middle.
    private val on = IntArray(40) { -1 }
    private val way = FloatArray(40)
    private var due = 0f

    var time = 0f
        private set
    private var loud = 0f
    private var flash = 0f
    private var core = CellMood.Rest.core
    private var skin = CellMood.Rest.branch
    private var signal = CellMood.Rest.signal

    fun step(dt: Float, level: Float, mood: CellMood) {
        time += dt
        loud += (level - loud) * (1 - exp(-dt * 16))
        flash *= exp(-dt * 5)
        val blend = 1 - exp(-dt * 5)
        core = lerpColor(core, mood.core, blend)
        skin = lerpColor(skin, mood.branch, blend)
        signal = lerpColor(signal, mood.signal, blend)

        due += dt * (mood.calling + if (mood == CellMood.Hearing) 26 * loud else 0f)
        while (due > 1) {
            due -= 1
            val free = on.indexOf(-1)
            if (free < 0) break
            on[free] = random.nextInt(DENDRITES)
            way[free] = 1f
        }
        for (i in on.indices) {
            if (on[i] < 0) continue
            way[i] -= dt * (1.15f + loud)
            if (way[i] <= 0f) {
                on[i] = -1
                flash = min(1f, flash + 0.30f)
            }
        }
    }

    private val outline = Path()
    private val xs = FloatArray(STEPS + 1)
    private val ys = FloatArray(STEPS + 1)

    fun draw(scope: DrawScope) = with(scope) {
        val s = size.minDimension
        val r = s * (0.158f + 0.030f * loud + 0.008f * sin(time * 1.6f) + 0.010f * flash)
        halo(center, r * (2.6f + 1.3f * loud), core.copy(alpha = 0.24f + 0.26f * loud + 0.10f * flash))

        for (b in branches) {
            for (fork in b.forks) {
                trunk(b, r, s)
                val from = (fork.at * STEPS).toInt()
                val dx = xs[from + 1] - xs[from]
                val dy = ys[from + 1] - ys[from]
                val l = max(1e-3f, hypot(dx, dy))
                val c = cos(fork.turn)
                val q = sin(fork.turn)
                val ux = (dx * c - dy * q) / l
                val uy = (dx * q + dy * c) / l
                val length = b.length * fork.length * s
                val x0 = xs[from]
                val y0 = ys[from]
                for (k in 0..FORK_STEPS) {
                    val t = k / FORK_STEPS.toFloat()
                    val sway = 0.10f * length * sin(time * 0.9f + b.phase + fork.at * 9 + t * 2) * t
                    xs[k] = x0 + ux * length * t - uy * (sway + fork.turn * 0.16f * length * t * t)
                    ys[k] = y0 + uy * length * t + ux * (sway + fork.turn * 0.16f * length * t * t)
                }
                limb(FORK_STEPS, r * 0.20f * (1 - fork.at * 0.75f), r * 0.02f, near = 0.5f - fork.at * 0.5f)
                bouton(xs[FORK_STEPS], ys[FORK_STEPS], r * 0.055f)
            }
            trunk(b, r, s)
            limb(STEPS, r * 0.30f, r * 0.025f, near = 1f)
            bouton(xs[STEPS], ys[STEPS], r * 0.06f)
        }

        // The signals.
        for (k in on.indices) {
            if (on[k] < 0) continue
            trunk(branches[on[k]], r, s)
            val p = (way[k] * STEPS).coerceIn(0f, STEPS - 0.001f)
            val a = p.toInt()
            val f = p - a
            val at = Offset(xs[a] + (xs[a + 1] - xs[a]) * f, ys[a] + (ys[a + 1] - ys[a]) * f)
            val tail = min(STEPS, a + 3)
            for (q in a until tail) {
                drawLine(signal.copy(alpha = 0.75f * (1 - (q - a) / 3f)), Offset(xs[q], ys[q]), Offset(xs[q + 1], ys[q + 1]), r * 0.09f, StrokeCap.Round, blendMode = BlendMode.Plus)
            }
            halo(at, r * 0.50f, signal.copy(alpha = 0.9f))
            drawCircle(Color.White, r * 0.065f, at)
        }

        // The body: clear at the rim like every cell under the microscope, with its nucleus in the middle.
        val turn = (time / 7f) % 1f
        outline.membrane(center, r * 1.15f, 0.045f + 0.13f * loud, 1 - turn, 2.2f)
        drawPath(outline, lerpColor(core, skin, 0.4f).copy(alpha = 0.16f), blendMode = BlendMode.Plus)
        outline.membrane(center, r, 0.038f + 0.10f * loud, turn, 0.4f)
        drawPath(outline, lerpColor(core, Ink.Void, 0.80f))
        val pale = lerpColor(core, Color.White, 0.45f)
        // Two layers of three colours. For more than three Android draws with a shader that brings some software renderers down.
        val inside = lerpColor(core, Color.White, 0.25f + 0.5f * flash)
        drawPath(
            outline,
            Brush.radialGradient(0f to inside.copy(alpha = 0.85f), 0.51f to core.copy(alpha = 0.55f), 1f to core.copy(alpha = 0.26f), center = center, radius = r * 0.78f),
        )
        drawPath(
            outline,
            Brush.radialGradient(0f to core.copy(alpha = 0f), 0.74f to core.copy(alpha = 0f), 1f to lerpColor(core, Color.White, 0.15f).copy(alpha = 0.85f), center = center, radius = r * 1.06f),
        )
        drawPath(outline, pale, style = Stroke(1.4.dp.toPx()))
    }

    private fun DrawScope.bouton(x: Float, y: Float, radius: Float) {
        halo(Offset(x, y), radius * 3.4f, core.copy(alpha = 0.35f))
        drawCircle(lerpColor(skin, Color.White, 0.45f), radius, Offset(x, y))
    }

    /** Computes the middle line of a branch into [xs] and [ys]. */
    private fun DrawScope.trunk(b: Branch, r: Float, s: Float) {
        val length = b.length * s * (1 + 0.05f * sin(time * 0.8f + b.phase) + 0.10f * loud)
        for (k in 0..STEPS) {
            val t = k / STEPS.toFloat()
            val angle = b.angle + b.bend * t * 0.55f + 0.10f * sin(time * 0.7f + b.phase + t * 2.6f) * t + 0.10f * loud * sin(time * 9 + b.phase - t * 5) * t
            val d = r * 0.82f + length * t
            xs[k] = center.x + cos(angle) * d
            ys[k] = center.y + sin(angle) * d
        }
    }

    /**
     * A branch made of light: three veils on top of each other, so that it is bright
     * along its middle and clear at its edges.
     *
     * @param near how much of the colour of the body its root has
     */
    private fun DrawScope.limb(n: Int, from: Float, to: Float, near: Float) {
        val start = Offset(xs[0], ys[0])
        val end = Offset(xs[n], ys[n])
        val root = lerpColor(skin, core, near)
        for (layer in 0..2) {
            ribbon(n, from * LAYER_WIDTH[layer], to * LAYER_WIDTH[layer])
            val white = if (layer == 2) 0.42f else 0f
            drawPath(
                outline,
                Brush.linearGradient(
                    listOf(lerpColor(root, Color.White, white).copy(alpha = LAYER_ALPHA[layer]), lerpColor(skin, Color.White, white).copy(alpha = LAYER_ALPHA[layer] * 0.8f)), start, end,
                ),
                blendMode = BlendMode.Plus,
            )
        }
    }

    /** The outline of a branch that gets thinner towards its tip, into [outline]. */
    private fun ribbon(n: Int, from: Float, to: Float) {
        outline.rewind()
        for (side in 0..1) {
            for (j in 0..n) {
                val k = if (side == 0) j else n - j
                val a = max(0, k - 1)
                val b = min(n, k + 1)
                val dx = xs[b] - xs[a]
                val dy = ys[b] - ys[a]
                val l = max(1e-3f, hypot(dx, dy))
                val t = k / n.toFloat()
                val w = (to + (from - to) * (1 - t) * (1 - t)) * (if (side == 0) 1 else -1)
                val x = xs[k] - dy / l * w
                val y = ys[k] + dx / l * w
                if (side == 0 && j == 0) outline.moveTo(x, y) else outline.lineTo(x, y)
            }
        }
        outline.close()
    }
}

@Composable
fun HearingCell(level: () -> Float, mood: CellMood, modifier: Modifier = Modifier) {
    val body = remember { CellBody() }
    val currentMood by rememberUpdatedState(mood)
    val currentLevel by rememberUpdatedState(level)
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        var last = 0L
        while (isActive) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else ((now - last) / 1e9f).coerceAtMost(0.05f)
                last = now
                body.step(dt, currentLevel(), currentMood)
                frame = now
            }
        }
    }
    Canvas(modifier) {
        frame // a new picture for every step
        body.draw(this)
    }
}

/** The last seconds of what was heard, flowing away from the cell like the paper of an EEG. */
@Composable
fun VoiceTrace(level: () -> Float, running: Boolean, modifier: Modifier = Modifier, color: Color = Ink.PaleGold) {
    val history = remember { FloatArray(240) }
    val state = remember { object { var next = 0; var carry = 0f; var top = 0f; var shift = 0f } }
    val isRunning by rememberUpdatedState(running)
    val currentLevel by rememberUpdatedState(level)
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        var last = 0L
        while (isActive) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.1f)
                last = now
                if (isRunning) {
                    state.top = max(state.top, currentLevel())
                    state.carry += dt / SLICE
                    while (state.carry >= 1) {
                        state.carry -= 1
                        history[state.next % history.size] = state.top
                        state.next++
                        state.top = currentLevel()
                    }
                    state.shift = state.carry
                    frame = now
                }
            }
        }
    }
    Canvas(modifier) {
        frame
        val gap = 5.4.dp.toPx()
        val count = min(history.size - 1, (size.width / gap).toInt() + 2)
        for (i in 0 until count) {
            val at = state.next - 1 - i
            if (at < 0) break
            val x = size.width - (i + state.shift) * gap
            val h = size.height * (0.03f + 0.94f * history[at % history.size])
            val fade = min(1f, (x / (size.width * 0.45f)).coerceAtLeast(0f))
            val newest = exp(-i * 0.10f)
            drawLine(lerpColor(color, Ink.Coral, newest * 0.8f).copy(alpha = fade * 0.9f), Offset(x, center.y - h / 2), Offset(x, center.y + h / 2), gap * 0.5f, StrokeCap.Round)
        }
        drawLine(
            Brush.horizontalGradient(listOf(Color.Transparent, color.copy(alpha = 0.35f))), Offset(0f, center.y), Offset(size.width, center.y), 1.dp.toPx(),
        )
    }
}

private const val SLICE = 0.055f

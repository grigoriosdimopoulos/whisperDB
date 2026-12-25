package com.whisperlm.app.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure

/**
 * Greek capitals as a stonecutter of the fourth century BC would draw them, one
 * stroke after the other. Where strokes begin, meet or end there is a ring, as in
 * the ring letters of the magical papyri, and as at the end of a nerve.
 *
 * Coordinates: height 1 from the top (0) down to the line (1).
 */
internal class Letter(val width: Float, val strokes: List<Path>, val rings: List<Offset>)

internal object Letters {
    fun of(c: Char): Letter? = letters[c]

    private fun line(vararg xy: Float) = Path().apply {
        moveTo(xy[0], xy[1])
        for (i in 2 until xy.size step 2) lineTo(xy[i], xy[i + 1])
    }

    private fun circle(x: Float, y: Float, r: Float) = Path().apply { addArc(Rect(Offset(x, y), r), -90f, 359.9f) }

    private fun letter(width: Float, vararg strokes: Path, rings: List<Offset>) = Letter(width, strokes.toList(), rings)

    private fun at(vararg xy: Float): List<Offset> = xy.toList().chunked(2) { Offset(it[0], it[1]) }

    private val letters: Map<Char, Letter> = mapOf(
        // The broken crossbar is how Hellenistic masons cut it.
        'Α' to letter(0.88f, line(0f, 1f, 0.44f, 0f, 0.88f, 1f), line(0.16f, 0.60f, 0.44f, 0.80f, 0.72f, 0.60f), rings = at(0f, 1f, 0.44f, 0f, 0.88f, 1f)),
        'Β' to letter(
            0.62f, line(0.04f, 1f, 0.04f, 0f),
            Path().apply {
                moveTo(0.04f, 0f)
                cubicTo(0.66f, -0.02f, 0.66f, 0.48f, 0.04f, 0.47f)
                cubicTo(0.80f, 0.45f, 0.80f, 1.02f, 0.04f, 1f)
            },
            rings = at(0.04f, 0f, 0.04f, 0.47f, 0.04f, 1f),
        ),
        'Γ' to letter(0.62f, line(0.04f, 1f, 0.04f, 0f, 0.62f, 0f), rings = at(0.04f, 1f, 0.04f, 0f, 0.62f, 0f)),
        'Δ' to letter(0.92f, line(0f, 1f, 0.46f, 0f, 0.92f, 1f, 0f, 1f), rings = at(0f, 1f, 0.46f, 0f, 0.92f, 1f)),
        'Ε' to letter(0.62f, line(0.62f, 0f, 0.04f, 0f, 0.04f, 1f, 0.62f, 1f), line(0.04f, 0.5f, 0.50f, 0.5f), rings = at(0.62f, 0f, 0.04f, 0f, 0.04f, 1f, 0.62f, 1f, 0.50f, 0.5f)),
        'Ζ' to letter(0.70f, line(0.02f, 0f, 0.70f, 0f, 0f, 1f, 0.70f, 1f), rings = at(0.02f, 0f, 0.70f, 0f, 0f, 1f, 0.70f, 1f)),
        'Η' to letter(0.76f, line(0.04f, 0f, 0.04f, 1f), line(0.04f, 0.5f, 0.72f, 0.5f), line(0.72f, 0f, 0.72f, 1f), rings = at(0.04f, 0f, 0.04f, 1f, 0.72f, 0f, 0.72f, 1f, 0.04f, 0.5f, 0.72f, 0.5f)),
        // A circle with a dot in the middle: the old theta, and a cell with its nucleus.
        'Θ' to letter(0.92f, circle(0.46f, 0.5f, 0.46f), rings = at(0.46f, 0.5f)),
        'Ι' to letter(0.08f, line(0.04f, 0f, 0.04f, 1f), rings = at(0.04f, 0f, 0.04f, 1f)),
        'Κ' to letter(0.68f, line(0.04f, 0f, 0.04f, 1f), line(0.64f, 0f, 0.04f, 0.54f), line(0.22f, 0.38f, 0.68f, 1f), rings = at(0.04f, 0f, 0.04f, 1f, 0.64f, 0f, 0.68f, 1f)),
        'Λ' to letter(0.88f, line(0f, 1f, 0.44f, 0f, 0.88f, 1f), rings = at(0f, 1f, 0.44f, 0f, 0.88f, 1f)),
        'Μ' to letter(1.06f, line(0f, 1f, 0.13f, 0f, 0.53f, 0.74f, 0.93f, 0f, 1.06f, 1f), rings = at(0f, 1f, 0.13f, 0f, 0.53f, 0.74f, 0.93f, 0f, 1.06f, 1f)),
        // The right side does not reach the line, as in the decrees of Athens.
        'Ν' to letter(0.80f, line(0.03f, 1f, 0.03f, 0f, 0.77f, 0.92f, 0.77f, 0f), rings = at(0.03f, 1f, 0.03f, 0f, 0.77f, 0.92f, 0.77f, 0f)),
        'Ξ' to letter(0.70f, line(0.02f, 0f, 0.68f, 0f), line(0.12f, 0.5f, 0.58f, 0.5f), line(0.02f, 1f, 0.68f, 1f), rings = at(0.02f, 0f, 0.68f, 0f, 0.12f, 0.5f, 0.58f, 0.5f, 0.02f, 1f, 0.68f, 1f)),
        'Ο' to letter(0.86f, circle(0.43f, 0.5f, 0.43f), rings = at(0.43f, 0.07f)),
        'Π' to letter(0.78f, line(0.04f, 1f, 0.04f, 0f, 0.74f, 0f, 0.74f, 1f), rings = at(0.04f, 1f, 0.04f, 0f, 0.74f, 0f, 0.74f, 1f)),
        'Ρ' to letter(
            0.60f, line(0.04f, 1f, 0.04f, 0f),
            Path().apply {
                moveTo(0.04f, 0f)
                cubicTo(0.78f, -0.03f, 0.78f, 0.58f, 0.04f, 0.55f)
            },
            rings = at(0.04f, 1f, 0.04f, 0f, 0.04f, 0.55f),
        ),
        'Σ' to letter(0.70f, line(0.68f, 0.06f, 0.04f, 0f, 0.46f, 0.5f, 0.04f, 1f, 0.68f, 0.94f), rings = at(0.68f, 0.06f, 0.04f, 0f, 0.46f, 0.5f, 0.04f, 1f, 0.68f, 0.94f)),
        'Τ' to letter(0.80f, line(0f, 0f, 0.80f, 0f), line(0.40f, 0f, 0.40f, 1f), rings = at(0f, 0f, 0.40f, 0f, 0.80f, 0f, 0.40f, 1f)),
        'Υ' to letter(0.84f, line(0f, 0f, 0.42f, 0.50f, 0.84f, 0f), line(0.42f, 0.50f, 0.42f, 1f), rings = at(0f, 0f, 0.84f, 0f, 0.42f, 0.50f, 0.42f, 1f)),
        'Φ' to letter(0.92f, circle(0.46f, 0.48f, 0.34f), line(0.46f, -0.04f, 0.46f, 1.04f), rings = at(0.46f, -0.04f, 0.46f, 1.04f)),
        'Χ' to letter(0.80f, line(0f, 0f, 0.80f, 1f), line(0.80f, 0f, 0f, 1f), rings = at(0f, 0f, 0.80f, 1f, 0.80f, 0f, 0f, 1f)),
        'Ψ' to letter(
            0.88f,
            Path().apply {
                moveTo(0f, 0f)
                cubicTo(0.02f, 0.72f, 0.86f, 0.72f, 0.88f, 0f)
            },
            line(0.44f, 0f, 0.44f, 1f), rings = at(0f, 0f, 0.88f, 0f, 0.44f, 0f, 0.44f, 1f),
        ),
        'Ω' to letter(
            0.96f,
            Path().apply {
                moveTo(0f, 1f)
                lineTo(0.30f, 1f)
                cubicTo(-0.22f, 0.62f, 0.02f, 0.0f, 0.48f, 0.0f)
                cubicTo(0.94f, 0.0f, 1.18f, 0.62f, 0.66f, 1f)
                lineTo(0.96f, 1f)
            },
            rings = at(0f, 1f, 0.30f, 1f, 0.66f, 1f, 0.96f, 1f),
        ),
    )
}

/** A word laid out as strokes, in units of its own height. */
internal class StrokeWord(text: String, spacing: Float) {
    class Stroke(val measure: PathMeasure, val length: Float, /** Where on the way through the whole word it is drawn, 0 to 1. */ val from: Float, val to: Float)
    class Ring(val at: Offset, val appears: Float)

    val strokes: List<Stroke>
    val rings: List<Ring>
    val width: Float

    init {
        val placed = ArrayList<Pair<PathMeasure, Int>>()
        val rings = ArrayList<Pair<Offset, Int>>()
        var x = 0f
        val visible = text.filter { it == ' ' || Letters.of(it) != null }
        visible.forEachIndexed { index, c ->
            val letter = Letters.of(c)
            if (letter == null) {
                x += 0.45f
                return@forEachIndexed
            }
            for (stroke in letter.strokes) {
                val moved = Path().apply { addPath(stroke, Offset(x, 0f)) }
                placed += PathMeasure().apply { setPath(moved, false) } to index
            }
            rings += letter.rings.map { it + Offset(x, 0f) to index }
            x += letter.width + spacing
        }
        width = maxOf(0f, x - spacing)

        // Letters are written one after the other, but the next one begins before the last is finished.
        val count = visible.length.coerceAtLeast(1)
        val each = 1f / (1 + (count - 1) * 0.55f)
        val start = { index: Int -> index * 0.55f * each }
        val totals = placed.groupBy { it.second }.mapValues { (_, list) -> list.sumOf { it.first.length.toDouble() }.toFloat() }
        val done = HashMap<Int, Float>()
        strokes = placed.map { (measure, index) ->
            val before = done.getOrDefault(index, 0f)
            val total = totals.getValue(index)
            done[index] = before + measure.length
            Stroke(measure, measure.length, start(index) + each * before / total, start(index) + each * (before + measure.length) / total)
        }
        this.rings = rings.map { (at, index) -> Ring(at, start(index) + each * 0.55f) }
    }
}

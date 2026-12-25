package com.whisperlm.app.ui.brain

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

internal class Synapse(val target: Int, /** Seconds an action potential needs to get there. */ val delay: Float)

internal class Neuron(val at: Vec3, val radius: Float, val color: Vec3, val seed: Float) {
    val synapses = ArrayList<Synapse>()
}

/**
 * Grows a piece of brain: cells with branching dendrites, and axons that really
 * lead from one cell to the next, so that activity can travel through all of it.
 */
internal class BrainNetwork(seed: Int, count: Int) {
    private class Point(val at: Vec3, val radius: Float, val distance: Float, val opacity: Float)
    private class Fiber(val neuron: Int, val axon: Boolean, val level: Int, val points: List<Point>)

    private val random = Random(seed)
    private val fibers = ArrayList<Fiber>()
    private val spriteData = FloatBuilder(12_000)

    val neurons: List<Neuron>

    /** Twelve floats per vertex, see fiber.vert. */
    val vertices: FloatArray
    val indices: IntArray

    /** How many of the [indices] draw the network without its finest branches. */
    val coarseIndices: Int

    /** Eight floats per disc, see cell.vert. */
    val sprites: FloatArray
    val spriteCount: Int

    init {
        neurons = placeCells(count)
        neurons.forEachIndexed(::growDendrites)
        neurons.forEachIndexed(::growAxons)
        repeat(PARTICLES) { i ->
            val region = Region.entries[i % Region.entries.size]
            val at = region.at + region.look * (1 + random.nextFloat() * 13) + scatter(7f, 7f, 4f)
            sprite(at, 0.012f + random.nextFloat() * 0.022f, random.nextInt(neurons.size), PARTICLE, 0f, random.nextFloat())
        }

        // The finest branches come last, so that a slow phone can leave them out.
        fibers.sortBy { it.level }
        val points = fibers.sumOf { it.points.size }
        val vertexData = FloatBuilder(points * 24)
        val indexData = IntArray(fibers.sumOf { (it.points.size - 1) * 6 })
        coarseIndices = fibers.filter { it.level == 0 }.sumOf { (it.points.size - 1) * 6 }
        var base = 0
        var i = 0
        for (fiber in fibers) {
            val list = fiber.points
            for ((k, p) in list.withIndex()) {
                val tangent = (list[min(list.lastIndex, k + 1)].at - list[max(0, k - 1)].at).unit()
                for (side in SIDES) {
                    vertexData.add(p.at.x, p.at.y, p.at.z, p.radius)
                    vertexData.add(tangent.x, tangent.y, tangent.z, side)
                    vertexData.add(p.distance, fiber.neuron.toFloat(), if (fiber.axon) 1f else 0f, p.opacity)
                }
            }
            for (k in 0 until list.lastIndex) {
                val a = base + 2 * k
                indexData[i++] = a
                indexData[i++] = a + 1
                indexData[i++] = a + 2
                indexData[i++] = a + 1
                indexData[i++] = a + 3
                indexData[i++] = a + 2
            }
            base += 2 * list.size
        }
        vertices = vertexData.toArray()
        indices = indexData
        sprites = spriteData.toArray()
        spriteCount = sprites.size / 8
        fibers.clear()
    }

    private fun placeCells(count: Int): List<Neuron> {
        val out = ArrayList<Neuron>()
        var attempts = 0
        while (out.size < count && attempts++ < count * 60) {
            val region = Region.entries[random.nextInt(Region.entries.size)]
            val at = region.at + region.look * (2 + random.nextFloat() * 13) + scatter(6.5f, 6.5f, 4f)
            if (out.any { (it.at - at).length < 2f }) continue
            // Keep the places clear where the camera floats.
            if (Region.entries.any { (it.at - at).length < 1.7f }) continue
            out += Neuron(at, 0.17f + random.nextFloat() * 0.15f, COLORS[random.nextInt(COLORS.size)], random.nextFloat())
        }
        return out
    }

    private fun growDendrites(id: Int, cell: Neuron) {
        val count = 5 + random.nextInt(4)
        val turn = gauss() * 3
        for (i in 0 until count) {
            // Evenly around the cell, then a little disorder.
            val phi = acos(1 - 2 * (i + 0.5f) / count)
            val theta = PI.toFloat() * (1 + sqrt(5f)) * i + turn
            val direction = (Vec3(sin(phi) * cos(theta), sin(phi) * sin(theta), cos(phi)) + scatter(0.4f, 0.4f, 0.4f)).unit()
            val length = 1.9f + random.nextFloat() * 2.8f
            branch(
                id, cell.at + direction * (cell.radius * ROOT), direction, length,
                cell.radius * (0.26f + random.nextFloat() * 0.16f), cell.radius * ROOT, 0, fadeIn = cell.radius * (1 - ROOT) / length,
            )
        }
        sprite(cell.at, cell.radius, id, BODY, 0f, cell.seed)
    }

    private fun branch(
        id: Int, from: Vec3, direction: Vec3, length: Float, radius: Float, distance: Float, level: Int, fadeIn: Float = 0.1f,
    ) {
        val steps = intArrayOf(20, 14, 9)[level]
        val points = curve(
            from, direction, length, radius, radius * 0.1f, steps, if (level == 0) 0.2f else 0.26f, distance, fadeIn, fadeOut = 0.4f,
        )
        fibers += Fiber(id, false, level, points)
        if (level >= 2) return
        val children = if (level == 0) 2 + random.nextInt(3) else if (random.nextFloat() < 0.8f) 1 + random.nextInt(2) else 0
        repeat(children) {
            val k = floor(steps * (0.18f + random.nextFloat() * 0.6f)).toInt()
            val p = points[k]
            val along = (points[k + 1].at - p.at).unit()
            val side = along.cross(scatter(1f, 1f, 1f)).unit()
            branch(
                id, p.at, (along + side * (0.55f + random.nextFloat() * 0.75f)).unit(), length * (0.32f + random.nextFloat() * 0.4f),
                p.radius * 0.78f, p.distance, level + 1,
            )
        }
    }

    private fun growAxons(id: Int, cell: Neuron) {
        val near = neurons.indices.filter { it != id }.sortedBy { (neurons[it].at - cell.at).length }.take(7).toMutableList()
        repeat(if (random.nextFloat() < 0.45f) 2 else 1) {
            if (near.isEmpty()) return
            val target = near.removeAt(random.nextInt(near.size))
            val other = neurons[target]
            val distance = (other.at - cell.at).length
            val direction = (other.at - cell.at + scatter(1f, 1f, 1f) * (distance * 0.35f)).unit()
            val goal = other.at + scatter(1f, 1f, 1f).unit() * (other.radius * 1.25f)
            val length = distance * 1.08f
            val points = curve(
                cell.at + direction * (cell.radius * ROOT), direction, length, cell.radius * 0.19f, cell.radius * 0.10f, 40, 0.13f,
                cell.radius * ROOT, fadeIn = cell.radius * (1 - ROOT) / length, fadeOut = 0.05f, goal = goal,
            )
            fibers += Fiber(id, true, 0, points)
            val end = points.last()
            sprite(end.at, 0.055f + random.nextFloat() * 0.03f, id, SYNAPSE, end.distance, random.nextFloat())
            cell.synapses += Synapse(target, end.distance / AXON_SPEED)

            // The axon ends in several small arms, each with a bouton of its own.
            repeat(2) {
                val from = points[points.size - 6]
                val arm = curve(
                    from.at, ((end.at - from.at) + scatter(0.6f, 0.6f, 0.6f)).unit(), 0.55f + random.nextFloat() * 0.4f,
                    from.radius * 0.8f, from.radius * 0.5f, 6, 0.2f, from.distance, fadeIn = 0.2f, fadeOut = 0.25f,
                )
                fibers += Fiber(id, true, 1, arm)
                sprite(arm.last().at, 0.045f, id, SYNAPSE, arm.last().distance, random.nextFloat())
            }
        }
    }

    /** A path that wanders like something alive, and finds its way to [goal] if there is one. */
    private fun curve(
        from: Vec3, direction: Vec3, length: Float, startRadius: Float, endRadius: Float, steps: Int, wildness: Float, startDistance: Float,
        fadeIn: Float, fadeOut: Float, goal: Vec3? = null,
    ): List<Point> {
        val out = ArrayList<Point>(steps + 1)
        var at = from
        var heading = direction.unit()
        var distance = startDistance
        var step = length / steps
        var bend = scatter(1f, 1f, 1f)
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val opacity = (if (fadeIn > 0) min(1f, t / fadeIn) else 1f) * (if (fadeOut > 0) min(1f, (1 - t) / fadeOut) else 1f)
            out += Point(at, startRadius + (endRadius - startRadius) * t.pow(0.62f), distance, opacity)
            bend = bend * 0.72f + scatter(0.5f, 0.5f, 0.5f)
            heading = (heading + bend * wildness).unit()
            if (goal != null) {
                val rest = goal - at
                val l = max(rest.length, 1e-3f)
                heading = (heading * (1 - 0.55f * t) + rest * ((0.25f + 0.75f * t) / l)).unit()
                step = max(step * 0.2f, min(l / (steps - i + 0.001f), step * 1.6f))
            }
            at += heading * step
            distance += step
        }
        return out
    }

    private fun sprite(at: Vec3, radius: Float, neuron: Int, kind: Float, distance: Float, seed: Float) {
        spriteData.add(at.x, at.y, at.z, radius)
        spriteData.add(neuron.toFloat(), kind, distance, seed)
    }

    private fun scatter(x: Float, y: Float, z: Float) = Vec3(gauss() * x, gauss() * y, gauss() * z)

    /** Roughly bell-shaped around zero. */
    private fun gauss(): Float {
        var sum = 0f
        repeat(4) { sum += random.nextFloat() }
        return (sum - 2) * 0.862f
    }

    private class FloatBuilder(capacity: Int) {
        private var data = FloatArray(capacity)
        private var size = 0

        fun add(a: Float, b: Float, c: Float, d: Float) {
            if (size + 4 > data.size) data = data.copyOf(data.size * 2)
            data[size++] = a
            data[size++] = b
            data[size++] = c
            data[size++] = d
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }

    companion object {
        /** Units per second; the same number is in fiber.vert and cell.vert. */
        const val AXON_SPEED = 9f
        const val BODY = 0f
        const val SYNAPSE = 1f
        const val PARTICLE = 2f
        private const val PARTICLES = 360

        /** Branches begin deep inside the cell and fade in up to its surface, so nobody sees where they are cut off. */
        private const val ROOT = 0.12f
        private val SIDES = floatArrayOf(-1f, 1f)

        /** Mostly cool tissue with a few warm cells in it: colour to share in percent. */
        private val COLORS: List<Vec3> = listOf(
            0x4C7DFF to 24, 0x35B9D6 to 20, 0x7A5CFF to 20, 0x3ED6C4 to 12, 0xA06BF0 to 10, 0xF0B860 to 8, 0xE58AA8 to 6,
        ).flatMap { (color, share) -> List(share) { light(color) } }
    }
}

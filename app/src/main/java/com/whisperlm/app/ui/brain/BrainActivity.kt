package com.whisperlm.app.ui.brain

import kotlin.math.exp
import kotlin.random.Random

/**
 * The life in the network. Every cell adds up what it receives and slowly forgets
 * it; when it is enough, it fires, and its signal reaches the next cells after the
 * time it needs to travel there.
 */
internal class BrainActivity(private val neurons: List<Neuron>) {
    private val random = Random(99)
    private val charge = FloatArray(neurons.size)
    private val lastFired = FloatArray(neurons.size) { -1000f }
    private val slot = IntArray(neurons.size)

    /** Four most recent moments of firing per cell, as the shaders read them. */
    val spikes = FloatArray(neurons.size * 4) { -1000f }

    /** How excited each cell still is, 0 to 1. */
    val excitement = FloatArray(neurons.size)

    // Signals on their way: a ring buffer of arrival time and target.
    private val arrival = FloatArray(QUEUE)
    private val target = IntArray(QUEUE) { -1 }
    private var next = 0

    fun fire(cell: Int, time: Float) {
        if (time - lastFired[cell] < REST) return
        lastFired[cell] = time
        spikes[cell * 4 + slot[cell]] = time
        slot[cell] = (slot[cell] + 1) and 3
        excitement[cell] = 1f
        charge[cell] = 0f
        for (synapse in neurons[cell].synapses) {
            arrival[next] = time + synapse.delay + 0.05f
            target[next] = synapse.target
            next = (next + 1) % QUEUE
        }
    }

    /** @param rate how often a cell is stirred by itself, per second */
    fun step(time: Float, dt: Float, rate: Float) {
        val leak = exp(-dt * 0.5f)
        val calm = exp(-dt * 1.2f)
        for (i in neurons.indices) {
            charge[i] *= leak
            excitement[i] *= calm
            if (random.nextFloat() < dt * rate) charge[i] += 0.55f + 0.6f * random.nextFloat()
            if (charge[i] > 1) fire(i, time)
        }
        for (k in 0 until QUEUE) {
            val cell = target[k]
            if (cell < 0 || arrival[k] > time) continue
            target[k] = -1
            charge[cell] += 0.62f
            if (charge[cell] > 1) fire(cell, time)
        }
    }

    fun random(): Int = random.nextInt(neurons.size)

    private companion object {
        const val REST = 0.75f
        const val QUEUE = 512
    }
}

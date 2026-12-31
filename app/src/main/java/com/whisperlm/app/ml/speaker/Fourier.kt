package com.whisperlm.app.ml.speaker

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Fourier transform of [size] complex values. Quick when [size] is a power of two or a small multiple of one. */
internal class Fourier(private val size: Int) {
    private val cosTable = FloatArray(size) { cos(2 * PI * it / size).toFloat() }
    private val sinTable = FloatArray(size) { sin(2 * PI * it / size).toFloat() }

    /** The values are dealt out to so many hands, each a power of two that is transformed by itself. */
    private val hands = size / Integer.lowestOneBit(size)
    private val each = size / hands
    private val place = IntArray(size) { i -> i % hands * each + if (each == 1) 0 else Integer.reverse(i / hands) ushr (32 - Integer.numberOfTrailingZeros(each)) }
    private val partRe = FloatArray(size)
    private val partIm = FloatArray(size)

    fun transform(re: FloatArray, im: FloatArray) {
        for (i in 0 until size) {
            partRe[place[i]] = re[i]
            partIm[place[i]] = im[i]
        }
        for (hand in 0 until hands) butterflies(hand * each)
        if (hands == 1) {
            partRe.copyInto(re)
            partIm.copyInto(im)
            return
        }
        for (k in 0 until size) {
            var sumRe = 0f
            var sumIm = 0f
            for (hand in 0 until hands) {
                val from = hand * each + k % each
                val turn = hand * k % size
                val wr = cosTable[turn]
                val wi = -sinTable[turn]
                sumRe += partRe[from] * wr - partIm[from] * wi
                sumIm += partRe[from] * wi + partIm[from] * wr
            }
            re[k] = sumRe
            im[k] = sumIm
        }
    }

    private fun butterflies(first: Int) {
        var length = 2
        while (length <= each) {
            val half = length / 2
            val stride = size / length
            var start = first
            while (start < first + each) {
                var turn = 0
                for (i in start until start + half) {
                    val j = i + half
                    val wr = cosTable[turn]
                    val wi = -sinTable[turn]
                    val tr = partRe[j] * wr - partIm[j] * wi
                    val ti = partRe[j] * wi + partIm[j] * wr
                    partRe[j] = partRe[i] - tr
                    partIm[j] = partIm[i] - ti
                    partRe[i] += tr
                    partIm[i] += ti
                    turn += stride
                }
                start += length
            }
            length *= 2
        }
    }
}

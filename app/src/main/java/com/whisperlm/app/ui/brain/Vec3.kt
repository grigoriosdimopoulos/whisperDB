package com.whisperlm.app.ui.brain

import kotlin.math.sqrt

internal class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    val length: Float get() = sqrt(x * x + y * y + z * z)

    fun unit(): Vec3 {
        val l = length
        return if (l > 1e-6f) Vec3(x / l, y / l, z / l) else Vec3(0f, 0f, 1f)
    }

    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z

    companion object {
        fun mix(a: Vec3, b: Vec3, t: Float) = Vec3(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t)
    }
}

/** A screen colour as light: shaders add light, and light adds up linearly. */
internal fun light(rgb: Int): Vec3 {
    fun channel(shift: Int) = Math.pow((rgb shr shift and 0xFF) / 255.0, 2.2).toFloat()
    return Vec3(channel(16), channel(8), channel(0))
}

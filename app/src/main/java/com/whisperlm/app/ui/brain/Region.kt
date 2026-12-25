package com.whisperlm.app.ui.brain

/** Every part of the app lives in the part of the brain that does the same work. */
enum class Region(
    internal val at: Vec3,
    look: Vec3,
    internal val tint: Vec3,
    internal val tint2: Vec3,
    internal val signal: Vec3,
) {
    /** Thinking and answering. */
    Prefrontal(Vec3(0f, 0f, 0f), Vec3(0f, 0f, -1f), light(0x2A3BA8), light(0x0E7C86), light(0xFFC04D)),

    /** Where conversations become memories. */
    Hippocampus(Vec3(14f, -3f, -6f), Vec3(-0.5f, 0.2f, -1f), light(0x5B2AA0), light(0xA0522A), light(0xFFB347)),

    /** Hearing. */
    Auditory(Vec3(-14f, 2f, -5f), Vec3(0.6f, -0.1f, -1f), light(0x0F6E78), light(0x2A3BA8), light(0x8FF7EC)),

    /** Recognising faces. */
    Fusiform(Vec3(5f, 8f, -16f), Vec3(-0.2f, -0.5f, -1f), light(0x8A2A6B), light(0x3B2AA0), light(0xFFAE6B)),

    /** The sense of oneself. */
    Self(Vec3(-6f, -8f, -15f), Vec3(0.3f, 0.5f, -1f), light(0x1D4FA8), light(0x6B2AA0), light(0xC9B8FF)),
    ;

    internal val look: Vec3 = look.unit()
}

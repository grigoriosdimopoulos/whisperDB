package com.whisperlm.app.ml.speaker

/** Recognises people we have heard before. */
object VoiceMatcher {
    class Match(val personId: Long, val similarity: Float, /** Sure enough to give the name without asking. */ val certain: Boolean)

    /** The best match for each voice, or null. The thresholds come from measuring people across different meetings. */
    fun match(voices: List<FloatArray>, known: Map<Long, List<FloatArray>>): List<Match?> = voices.map { voice ->
        val ranked = known.mapNotNull { (person, samples) ->
            val usable = samples.filter { it.size == voice.size }
            if (usable.isEmpty()) return@mapNotNull null
            val best = usable.maxOf { dot(it, voice) }
            val mean = FloatArray(voice.size)
            for (sample in usable) for (i in mean.indices) mean[i] += sample[i]
            person to maxOf(best, dot(mean.normalized(), voice))
        }.sortedByDescending { it.second }
        val (person, similarity) = ranked.firstOrNull() ?: return@map null
        if (similarity < POSSIBLE) return@map null
        val rival = ranked.getOrNull(1)?.second ?: 0f
        Match(person, similarity, certain = similarity >= CERTAIN && similarity - rival >= MARGIN)
    }

    private const val POSSIBLE = 0.45f
    private const val CERTAIN = 0.6f
    private const val MARGIN = 0.08f
}

package com.whisperlm.app.ml.llm

/** What a phone measured about one model file. */
data class Tuning(
    val fileSize: Long,
    val threads: Int,
    val threadsBatch: Int,
    val promptSpeed: Float,
    val outputSpeed: Float,
    val gpu: GpuResult = GpuResult.Untested,
    val gpuName: String = "",
    val gpuPromptSpeed: Float = 0f,
    val gpuOutputSpeed: Float = 0f,
) {
    enum class GpuResult { Untested, Unavailable, Crashed, Wrong, Works }

    /** Time for a typical answer: read 700 tokens, write 90. */
    private fun seconds(prompt: Float, output: Float) = 700 / prompt.coerceAtLeast(0.1f) + 90 / output.coerceAtLeast(0.1f)

    val measured: Boolean get() = threads > 0 && promptSpeed > 0 && outputSpeed > 0

    val gpuWins: Boolean
        get() = gpu == GpuResult.Works && seconds(gpuPromptSpeed, gpuOutputSpeed) < seconds(promptSpeed, outputSpeed) * 0.9f

    fun serialize(): String = listOf(
        fileSize, threads, threadsBatch, promptSpeed, outputSpeed, gpu.name, gpuPromptSpeed, gpuOutputSpeed, gpuName.replace('|', ' '),
    ).joinToString("|")

    companion object {
        fun parse(text: String): Tuning? = runCatching {
            val p = text.split('|', limit = 9)
            Tuning(
                p[0].toLong(), p[1].toInt(), p[2].toInt(), p[3].toFloat(), p[4].toFloat(), GpuResult.valueOf(p[5]), p[8],
                p[6].toFloat(), p[7].toFloat(),
            )
        }.getOrNull()
    }
}

package com.whisperlm.app.ml.whisper

import com.whisperlm.app.domain.Heard

/** @param confidence how sure the ear was of its least certain part, 0 to 1 */
data class Word(val startMs: Long, val endMs: Long, val text: String, val confidence: Float = 1f)

data class TranscriptSegment(
    val startMs: Long,
    val endMs: Long,
    val words: List<Word>,
    val noSpeech: Float = 0f,
    val confidence: Float = 1f,
) {
    val text: String get() = words.joinToString("") { it.text }.trim()
}

/**
 * @param ear the file name of the model that listened
 * @param heard what became of the sound, or null when the engine did not say
 */
data class Transcript(
    val language: String, val segments: List<TranscriptSegment>, val speech: List<LongRange>, val ear: String, val heard: Heard? = null,
)

/**
 * Whisper learned from subtitles, and when it hears nothing it sometimes writes the
 * credits it saw there most often. Such lines are recognised and dropped.
 */
object Hallucinations {
    private val phrases = listOf(
        "υποτιτλοι authorwave", "υποτιτλισμοσ authorwave", "authorwave", "υποτιτλοι αλκησ", "υποτιτλοι",
        "ευχαριστω που παρακολουθησατε", "ευχαριστουμε που παρακολουθησατε", "ευχαριστω που παρακολουθησεσ το βιντεο",
        "ευχαριστω για την παρακολουθηση", "σασ ευχαριστω που παρακολουθησατε το βιντεο", "μη ξεχασετε να κανετε subscribe",
        "thanks for watching", "thank you for watching", "subtitles by the amara org community", "subtitles by the amaraorg community",
        "please subscribe", "like and subscribe", "subscribe to my channel", "transcription by castingwords",
    )

    fun isLikely(segment: TranscriptSegment): Boolean {
        val plain = com.whisperlm.app.core.text.Phonetics.plain(segment.text).replace(Regex("[^\\p{L}\\p{N} ]"), "").trim()
        if (plain.isEmpty()) return true
        if (plain in phrases || "authorwave" in plain || "amara org" in plain) return true
        if (segment.noSpeech > 0.85f && segment.confidence < 0.4f) return true
        return isLoop(plain)
    }

    /** "ναι ναι ναι ναι ναι ναι ναι ναι": the decoder is stuck. */
    private fun isLoop(plain: String): Boolean {
        val words = plain.split(' ').filter { it.isNotEmpty() }
        if (words.size < 12) return false
        for (length in 1..4) {
            val unit = words.take(length)
            var repeats = 0
            while ((repeats + 1) * length <= words.size && words.subList(repeats * length, (repeats + 1) * length) == unit) repeats++
            if (repeats * length >= words.size * 0.8) return true
        }
        return false
    }
}

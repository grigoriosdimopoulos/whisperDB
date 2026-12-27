package com.whisperlm.app.domain

data class Person(
    val id: Long,
    val name: String,
    val relation: String = "",
    val age: Int? = null,
    val notes: String = "",
    val photoPath: String? = null,
    val isSelf: Boolean = false,
    val dialogueCount: Int = 0,
    val sampleCount: Int = 0,
    val lastSeen: Long? = null,
    val speechMs: Long = 0,
)

/** A voice in a recording, with or without a name. */
data class Speaker(
    val index: Int,
    val personId: Long? = null,
    val name: String? = null,
    val photoPath: String? = null,
    val isSelf: Boolean = false,
    val speechMs: Long = 0,
) {
    /** The name, or "Φωνή Α", "Φωνή Β" ... until somebody gives it one. */
    val label: String get() = name ?: anonymousLabel(index)

    companion object {
        private const val LETTERS = "ΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡΣΤΥΦΧΨΩ"

        fun anonymousLabel(index: Int): String =
            "Φωνή " + if (index in LETTERS.indices) LETTERS[index].toString() else (index + 1).toString()
    }
}

enum class DialogueState {
    Waiting, Ready, Failed,

    /** It has a text, and is waiting for a better one. */
    Again;

    val hasText: Boolean get() = this == Ready || this == Again
}

data class Dialogue(
    val id: Long,
    val title: String,
    val audioFile: String?,
    val recordedAt: Long,
    val durationMs: Long,
    val language: String,
    val state: DialogueState,
    val waveform: List<Float>,
    val speakers: List<Speaker>,
    /** The file name of the hearing model that wrote it down; empty when nobody knows. */
    val ear: String = "",
)

/**
 * About one word of a line: when it was said, counted from the start of the line, and
 * how sure the ear was of it, from 0 to 1.
 */
data class WordMark(val offsetMs: Int, val confidence: Float)

data class Line(
    val id: Long,
    val speaker: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    /** One for each word of the text, or empty: a line that somebody has corrected has none. */
    val words: List<WordMark> = emptyList(),
) {
    private val places: List<IntRange> by lazy { places(text) }

    /** Where the words that were not heard clearly stand in the text. */
    val doubtful: List<IntRange> by lazy {
        if (places.size != words.size) emptyList() else places.filterIndexed { i, _ -> words[i].confidence < DOUBT }
    }

    /** How many letters of the text have been said at a moment of the recording. */
    fun saidUntil(ms: Long): Int {
        if (places.size != words.size || places.isEmpty()) {
            return ((ms - startMs) / (endMs - startMs).coerceAtLeast(1).toFloat() * text.length).toInt().coerceIn(0, text.length)
        }
        val at = ms - startMs
        val current = words.indexOfLast { it.offsetMs <= at }
        if (current < 0) return 0
        val until = words.getOrNull(current + 1)?.offsetMs?.toLong() ?: (endMs - startMs)
        // A pause behind a word does not make the word longer.
        val length = (until - words[current].offsetMs).coerceIn(1, 90L * places[current].count().coerceAtLeast(3))
        val part = ((at - words[current].offsetMs) / length.toFloat()).coerceIn(0f, 1f)
        return places[current].first + (part * places[current].count()).toInt()
    }

    companion object {
        /** Below this a word is more often wrong than right. */
        const val DOUBT = 0.5f

        private fun places(text: String): List<IntRange> {
            val out = ArrayList<IntRange>()
            var from = -1
            for (i in 0..text.length) {
                val inside = i < text.length && !text[i].isWhitespace()
                if (inside && from < 0) from = i
                if (!inside && from >= 0) {
                    out += from until i
                    from = -1
                }
            }
            return out
        }
    }
}

/** Where in the recordings an answer came from. */
data class Source(
    val dialogueId: Long,
    val startMs: Long,
    val title: String,
    val recordedAt: Long,
)

enum class ChatRole { User, Assistant }

data class ChatMessage(
    val id: Long,
    val role: ChatRole,
    val text: String,
    val sources: List<Source> = emptyList(),
    val createdAt: Long = 0,
)

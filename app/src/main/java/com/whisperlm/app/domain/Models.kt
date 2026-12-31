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

        /** What the label of everybody without a name begins with. */
        const val ANONYMOUS = "Φωνή "

        fun anonymousLabel(index: Int): String =
            ANONYMOUS + if (index in LETTERS.indices) LETTERS[index].toString() else (index + 1).toString()
    }
}

enum class DialogueState {
    Waiting, Ready, Failed,

    /** It was listened to, and waits for its turn once more. The text it has, if any, counts until then. */
    Again;

    val hasText: Boolean get() = this == Ready || this == Again
}

/**
 * What became of the sound of a recording the last time it was listened to. It is what
 * there is to say when no words came out of it.
 *
 * @param listenedMs how much of it the hearing model was given
 * @param voiceMs where the voice detector heard somebody
 * @param silentMs without any sound at all
 * @param pieces how many pieces the model was given, and for how many of them it wrote nothing: [wordless]
 * @param words how many words were kept
 * @param quietDb how loud the quiet moments are, in dB below full scale
 * @param voiceDb the same for the voices the detector was sure of; 0 when it was sure of none
 * @param clear quiet between the words, so the detector was believed where it heard nobody
 * @param twice nothing was understood at first, so every second with a sound in it was listened to
 * @param noisy in most of it the noise is about as loud as the voices: there a model gets every third
 *   word wrong or worse, and Whisper is given only what the voice detector hears without help
 * @param voicesMs how long this phone took to tell the voices apart, and [wordsMs] how long the hearing
 *   model took to write the words down, without the time it took to read the model; 0 when nobody measured
 * @param inVain another hearing model listened to it as well and gave nothing: how well that one hears,
 *   as a rank of Recommended; 0 when there was none
 * @param along how many other hearing models listened along, to settle what the one that wrote was not sure of
 * @param judged the brain had a say in that
 * @param settled how many places of the text are different because of them
 */
data class Heard(
    val totalMs: Long,
    val listenedMs: Long,
    val voiceMs: Long,
    val silentMs: Long,
    val pieces: Int,
    val wordless: Int,
    val words: Int,
    val quietDb: Int,
    val voiceDb: Int,
    val clear: Boolean,
    val twice: Boolean,
    val noisy: Boolean = false,
    val voicesMs: Long = 0,
    val wordsMs: Long = 0,
    val inVain: Int = 0,
    val along: Int = 0,
    val judged: Boolean = false,
    val settled: Int = 0,
) {
    /** A file of zeros, a microphone that was shut off. */
    val mute: Boolean get() = totalMs > 0 && silentMs * 50 >= totalMs * 49

    /** All of it that has a sound was given to the model. */
    val whole: Boolean get() = listenedMs + silentMs + 3_000 >= totalMs

    /** The detector heard somebody, if only with help. */
    val voiced: Boolean get() = voiceMs >= 3_000

    /**
     * The detector is sure of voices in a good part of it, well above the noise, and the
     * model was given them. A model that writes nothing then has a problem of its own:
     * the recording is not to blame.
     */
    val spoken: Boolean get() = clear && voiceMs >= minOf(30_000, maxOf(3_000, totalMs / 5)) && listenedMs * 2 >= voiceMs

    fun encoded(): String = listOf(
        VERSION, totalMs, listenedMs, voiceMs, silentMs, pieces, wordless, words, quietDb, voiceDb, if (clear) 1 else 0, if (twice) 1 else 0, if (noisy) 1 else 0,
        voicesMs, wordsMs, inVain, along, if (judged) 1 else 0, settled,
    ).joinToString(" ")

    companion object {
        private const val VERSION = 1L
        private const val NUMBERS = 12

        /** From the engine, in the order of stt_jni.cpp. */
        fun of(numbers: LongArray): Heard? = if (numbers.size < NUMBERS) null else Heard(
            numbers[0], numbers[1], numbers[2], numbers[3], numbers[4].toInt(), numbers[5].toInt(), numbers[6].toInt(),
            numbers[7].toInt(), numbers[8].toInt(), numbers[9] != 0L, numbers[10] != 0L, numbers[11] != 0L,
        )

        /**
         * From the database; null for what an older version of the app wrote, or a newer one.
         * What the app itself has to add stands behind the numbers of the engine, and is missing in older ones.
         */
        fun decode(text: String): Heard? {
            val numbers = text.split(' ').map { it.toLongOrNull() ?: return null }
            if (numbers.firstOrNull() != VERSION) return null
            return of(numbers.drop(1).toLongArray())?.copy(
                voicesMs = numbers.getOrElse(NUMBERS + 1) { 0 }.coerceAtLeast(0), wordsMs = numbers.getOrElse(NUMBERS + 2) { 0 }.coerceAtLeast(0),
                inVain = numbers.getOrElse(NUMBERS + 3) { 0 }.toInt().coerceAtLeast(0), along = numbers.getOrElse(NUMBERS + 4) { 0 }.toInt().coerceAtLeast(0),
                judged = numbers.getOrElse(NUMBERS + 5) { 0 } == 1L, settled = numbers.getOrElse(NUMBERS + 6) { 0 }.toInt().coerceAtLeast(0),
            )
        }

        /**
         * Whether the hearing model whose name stands next to these numbers wrote the text itself, as far as anybody
         * can tell. A better one that listened later and found nothing leaves its name there as well, but no time of
         * work. What an older version of the app wrote says nothing about that time, and is believed.
         */
        fun wroteIt(text: String): Boolean = text.count { it == ' ' } < NUMBERS + 2 || (decode(text)?.wordsMs ?: 0) > 0
    }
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
    /** The file name of the hearing model that wrote it down, or of a sharper one that listened later and found nothing to write; empty when nobody knows. */
    val ear: String = "",
    /** Null until a version of the app that tells has listened to it. */
    val heard: Heard? = null,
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

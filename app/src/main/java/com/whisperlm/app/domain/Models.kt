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

enum class DialogueState { Waiting, Ready, Failed }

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
)

data class Line(
    val id: Long,
    val speaker: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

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

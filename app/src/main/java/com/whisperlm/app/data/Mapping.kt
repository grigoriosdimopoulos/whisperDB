package com.whisperlm.app.data

import com.whisperlm.app.core.database.DialogueEntity
import com.whisperlm.app.core.database.PersonEntity
import com.whisperlm.app.core.database.PersonWithCounts
import com.whisperlm.app.core.database.SegmentEntity
import com.whisperlm.app.core.database.SpeakerRow
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Heard
import com.whisperlm.app.domain.Line
import com.whisperlm.app.domain.Person
import com.whisperlm.app.domain.Speaker
import com.whisperlm.app.domain.WordMark
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun PersonEntity.toDomain() = Person(id, name, relation, age, notes, photoPath, isSelf)

internal fun PersonWithCounts.toDomain() =
    person.toDomain().copy(dialogueCount = dialogueCount, sampleCount = sampleCount, lastSeen = lastSeen, speechMs = speechMs)

internal fun SpeakerRow.toDomain() = Speaker(speaker, personId, name, photoPath, isSelf == true, speechMs)

internal fun SegmentEntity.toDomain() = Line(id, speaker, startMs, endMs, text, words.toWordMarks())

/** "0.9 1c.4": hundredths of a second in base 36, and the confidence in tenths, rounded down. */
internal fun List<WordMark>.encoded(): String =
    joinToString(" ") { "${(it.offsetMs.coerceAtLeast(0) / 10).toString(36)}.${(it.confidence * 10).toInt().coerceIn(0, 9)}" }

internal fun String.toWordMarks(): List<WordMark> {
    if (isEmpty()) return emptyList()
    return split(' ').map {
        val dot = it.indexOf('.')
        val offset = it.substring(0, dot.coerceAtLeast(0)).toIntOrNull(36) ?: return emptyList()
        val tenths = it.substring(dot + 1).toIntOrNull() ?: return emptyList()
        WordMark(offset * 10, (tenths + 0.5f) / 10)
    }
}

internal fun DialogueEntity.toDomain(speakers: List<Speaker>) = Dialogue(
    id = id,
    title = title,
    audioFile = audioFile,
    recordedAt = recordedAt,
    durationMs = durationMs,
    language = language,
    state = when (state) {
        DialogueEntity.STATE_READY -> DialogueState.Ready
        DialogueEntity.STATE_FAILED -> DialogueState.Failed
        DialogueEntity.STATE_AGAIN -> DialogueState.Again
        else -> DialogueState.Waiting
    },
    waveform = waveform.map { it / 127f },
    speakers = speakers,
    ear = ear,
    heard = Heard.decode(heard),
)

internal fun FloatArray.toBytes(): ByteArray =
    ByteBuffer.allocate(size * 4).order(ByteOrder.LITTLE_ENDIAN).also { it.asFloatBuffer().put(this) }.array()

internal fun ByteArray.toFloats(): FloatArray =
    FloatArray(size / 4).also { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }

package com.whisperlm.app.data

import com.whisperlm.app.core.database.DialogueEntity
import com.whisperlm.app.core.database.PersonEntity
import com.whisperlm.app.core.database.PersonWithCounts
import com.whisperlm.app.core.database.SegmentEntity
import com.whisperlm.app.core.database.SpeakerRow
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Line
import com.whisperlm.app.domain.Person
import com.whisperlm.app.domain.Speaker
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun PersonEntity.toDomain() = Person(id, name, relation, age, notes, photoPath, isSelf)

internal fun PersonWithCounts.toDomain() =
    person.toDomain().copy(dialogueCount = dialogueCount, sampleCount = sampleCount, lastSeen = lastSeen, speechMs = speechMs)

internal fun SpeakerRow.toDomain() = Speaker(speaker, personId, name, photoPath, isSelf == true, speechMs)

internal fun SegmentEntity.toDomain() = Line(id, speaker, startMs, endMs, text)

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
        else -> DialogueState.Waiting
    },
    waveform = waveform.map { it / 127f },
    speakers = speakers,
)

internal fun FloatArray.toBytes(): ByteArray =
    ByteBuffer.allocate(size * 4).order(ByteOrder.LITTLE_ENDIAN).also { it.asFloatBuffer().put(this) }.array()

internal fun ByteArray.toFloats(): FloatArray =
    FloatArray(size / 4).also { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }

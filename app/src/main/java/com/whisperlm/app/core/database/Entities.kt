package com.whisperlm.app.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "persons", indices = [Index("is_self")])
data class PersonEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val relation: String = "",
    val age: Int? = null,
    val notes: String = "",
    @ColumnInfo(name = "photo_path") val photoPath: String? = null,
    @ColumnInfo(name = "is_self") val isSelf: Boolean = false,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
)

/** One sample of how a person sounds: a unit vector from the speaker model. */
@Entity(
    tableName = "voice_samples",
    foreignKeys = [
        ForeignKey(
            entity = PersonEntity::class,
            parentColumns = ["id"],
            childColumns = ["person_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = DialogueEntity::class,
            parentColumns = ["id"],
            childColumns = ["dialogue_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("person_id"), Index("dialogue_id")],
)
class VoiceSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "person_id") val personId: Long,
    /** The recording it was taken from; null for a sample recorded on purpose. */
    @ColumnInfo(name = "dialogue_id") val dialogueId: Long? = null,
    @ColumnInfo(name = "speech_ms") val speechMs: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    val vector: ByteArray,
)

@Entity(tableName = "dialogues", indices = [Index("recorded_at")])
data class DialogueEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    /** File name inside the recordings folder of the app. */
    @ColumnInfo(name = "audio_file") val audioFile: String? = null,
    @ColumnInfo(name = "recorded_at") val recordedAt: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "duration_ms") val durationMs: Long = 0,
    val language: String = "",
    /** One of the STATE_ constants. */
    val state: Int = STATE_WAITING,
    /** Loudness over time, one byte per slice, drawn as the signal of the recording. */
    val waveform: ByteArray = ByteArray(0),
    /** The file name of the hearing model that wrote it down, or of a better one that listened later and found nothing to write. */
    @ColumnInfo(defaultValue = "") val ear: String = "",
    /** What became of the sound when it was written down, see Heard.encoded; empty for what an older version listened to. */
    @ColumnInfo(defaultValue = "") val heard: String = "",
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is DialogueEntity && id == other.id && title == other.title &&
            audioFile == other.audioFile && recordedAt == other.recordedAt && createdAt == other.createdAt &&
            durationMs == other.durationMs && language == other.language && state == other.state && ear == other.ear &&
            heard == other.heard && waveform.contentEquals(other.waveform))

    override fun hashCode(): Int = id.hashCode() * 31 + title.hashCode()

    companion object {
        /** The sound is stored, nobody has written down yet what was said. */
        const val STATE_WAITING = 0
        const val STATE_READY = 1
        const val STATE_FAILED = 2

        /** Listened to, and to be listened to once more. The old text, if there is one, counts until there is a new one. */
        const val STATE_AGAIN = 3
    }
}

/** A voice in a recording. It may or may not belong to a person we know. */
@Entity(
    tableName = "speakers",
    primaryKeys = ["dialogue_id", "speaker"],
    foreignKeys = [
        ForeignKey(
            entity = DialogueEntity::class,
            parentColumns = ["id"],
            childColumns = ["dialogue_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = PersonEntity::class,
            parentColumns = ["id"],
            childColumns = ["person_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("person_id")],
)
class SpeakerEntity(
    @ColumnInfo(name = "dialogue_id") val dialogueId: Long,
    /** 0, 1, 2 ... in order of appearance. */
    val speaker: Int,
    @ColumnInfo(name = "person_id") val personId: Long? = null,
    @ColumnInfo(name = "speech_ms") val speechMs: Long = 0,
    /** Voice print of this voice in this recording, kept so it can be named later. */
    val vector: ByteArray? = null,
)

@Entity(
    tableName = "segments",
    foreignKeys = [
        ForeignKey(
            entity = DialogueEntity::class,
            parentColumns = ["id"],
            childColumns = ["dialogue_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("dialogue_id", "start_ms")],
)
data class SegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "dialogue_id") val dialogueId: Long,
    val speaker: Int,
    @ColumnInfo(name = "start_ms") val startMs: Long,
    @ColumnInfo(name = "end_ms") val endMs: Long,
    val text: String,
    /** When each word was said and how clearly it was heard, see Mapping.kt. Empty after a correction. */
    @ColumnInfo(defaultValue = "") val words: String = "",
)

@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String,
    val text: String,
    /** Places in the recordings the answer was based on, see ChatRepository. */
    val sources: String = "",
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
)

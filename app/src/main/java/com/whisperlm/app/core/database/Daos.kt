package com.whisperlm.app.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

class PersonWithCounts(
    @Embedded val person: PersonEntity,
    @ColumnInfo(name = "dialogue_count") val dialogueCount: Int,
    @ColumnInfo(name = "sample_count") val sampleCount: Int,
    @ColumnInfo(name = "last_seen") val lastSeen: Long?,
    @ColumnInfo(name = "speech_ms") val speechMs: Long,
)

/** A conversation, the file name of the hearing model that wrote it down, and the language that was heard. */
class Written(val id: Long, val ear: String, val language: String)

/** A voice of a recording together with the name it was given, if any. */
class SpeakerRow(
    @ColumnInfo(name = "dialogue_id") val dialogueId: Long,
    val speaker: Int,
    @ColumnInfo(name = "person_id") val personId: Long?,
    @ColumnInfo(name = "speech_ms") val speechMs: Long,
    val name: String?,
    @ColumnInfo(name = "photo_path") val photoPath: String?,
    @ColumnInfo(name = "is_self") val isSelf: Boolean?,
)

/** A spoken line with everything the search needs to know about it. */
class SpokenLine(
    @ColumnInfo(name = "segment_id") val segmentId: Long,
    @ColumnInfo(name = "dialogue_id") val dialogueId: Long,
    val title: String,
    @ColumnInfo(name = "recorded_at") val recordedAt: Long,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
    val speaker: Int,
    @ColumnInfo(name = "start_ms") val startMs: Long,
    @ColumnInfo(name = "end_ms") val endMs: Long,
    val text: String,
    @ColumnInfo(name = "person_id") val personId: Long?,
    val name: String?,
    @ColumnInfo(name = "is_self") val isSelf: Boolean?,
)

@Dao
interface PersonDao {
    @Query(
        """
        SELECT p.*,
            (SELECT COUNT(DISTINCT s.dialogue_id) FROM speakers s WHERE s.person_id = p.id) AS dialogue_count,
            (SELECT COUNT(*) FROM voice_samples v WHERE v.person_id = p.id) AS sample_count,
            (SELECT MAX(d.recorded_at) FROM speakers s JOIN dialogues d ON d.id = s.dialogue_id
                WHERE s.person_id = p.id) AS last_seen,
            (SELECT IFNULL(SUM(s.speech_ms), 0) FROM speakers s WHERE s.person_id = p.id) AS speech_ms
        FROM persons p
        ORDER BY p.is_self DESC, p.name COLLATE LOCALIZED
        """,
    )
    fun observeAll(): Flow<List<PersonWithCounts>>

    @Query("SELECT * FROM persons WHERE id = :id")
    fun observe(id: Long): Flow<PersonEntity?>

    @Query("SELECT * FROM persons WHERE id = :id")
    suspend fun get(id: Long): PersonEntity?

    @Query("SELECT * FROM persons WHERE is_self = 1 ORDER BY id LIMIT 1")
    fun observeSelf(): Flow<PersonEntity?>

    @Query("SELECT * FROM persons WHERE is_self = 1 ORDER BY id LIMIT 1")
    suspend fun getSelf(): PersonEntity?

    @Query("SELECT * FROM persons ORDER BY is_self DESC, name COLLATE LOCALIZED")
    suspend fun getAll(): List<PersonEntity>

    // ABORT, not REPLACE: a replace deletes the row first and takes the voice
    // samples and every link to the person with it.
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(person: PersonEntity): Long

    @Update
    suspend fun update(person: PersonEntity)

    @Query("DELETE FROM persons WHERE id = :id")
    suspend fun delete(id: Long)

    @Insert
    suspend fun insertSample(sample: VoiceSampleEntity): Long

    @Query("SELECT * FROM voice_samples")
    suspend fun allSamples(): List<VoiceSampleEntity>

    @Query("SELECT COUNT(*) FROM voice_samples WHERE person_id = :personId")
    fun observeSampleCount(personId: Long): Flow<Int>

    @Query("DELETE FROM voice_samples WHERE person_id = :personId")
    suspend fun deleteSamples(personId: Long)

    /** Samples recorded on purpose are replaced by a new one, not piled up. */
    @Query("DELETE FROM voice_samples WHERE person_id = :personId AND dialogue_id IS NULL")
    suspend fun deleteEnrolledSamples(personId: Long)

    @Query("DELETE FROM voice_samples WHERE dialogue_id = :dialogueId AND person_id = :personId")
    suspend fun deleteSamplesFrom(dialogueId: Long, personId: Long)
}

@Dao
interface DialogueDao {
    @Query("SELECT * FROM dialogues ORDER BY recorded_at DESC, id DESC")
    fun observeAll(): Flow<List<DialogueEntity>>

    @Query("SELECT * FROM dialogues WHERE id = :id")
    fun observe(id: Long): Flow<DialogueEntity?>

    @Query("SELECT * FROM dialogues WHERE id = :id")
    suspend fun get(id: Long): DialogueEntity?

    @Query("SELECT COUNT(*) FROM dialogues")
    fun observeCount(): Flow<Int>

    @Insert
    suspend fun insert(dialogue: DialogueEntity): Long

    @Query("UPDATE dialogues SET title = :title, recorded_at = :recordedAt WHERE id = :id")
    suspend fun updateDetails(id: Long, title: String, recordedAt: Long)

    /**
     * What was written down before stays when a second hearing fails. A recording that waited
     * to be listened to again without a text, as an older version left it, has nothing to keep.
     */
    @Query("UPDATE dialogues SET state = CASE WHEN EXISTS (SELECT 1 FROM segments WHERE dialogue_id = dialogues.id) THEN 1 ELSE 2 END WHERE id = :id")
    suspend fun markFailed(id: Long)

    /** To be listened to again, also what gave no words the last time. What nobody has listened to yet, or only in vain, simply waits. */
    @Query("UPDATE dialogues SET state = CASE WHEN state IN (1, 3) OR EXISTS (SELECT 1 FROM segments WHERE dialogue_id = dialogues.id) THEN 3 ELSE 0 END WHERE id IN (:ids)")
    suspend fun hearAgain(ids: List<Long>)

    @Query("SELECT id FROM dialogues WHERE state = 3")
    suspend fun toHearAgain(): List<Long>

    @Query("UPDATE dialogues SET state = 1 WHERE state = 3")
    suspend fun leaveAsTheyAre()

    /** Those that wait to be listened to again and have a text. */
    @Query("SELECT id, ear, language FROM dialogues WHERE state = 3 AND EXISTS (SELECT 1 FROM segments WHERE dialogue_id = dialogues.id)")
    suspend fun writtenAndWaiting(): List<Written>

    @Query("UPDATE dialogues SET state = 1 WHERE state = 3 AND id IN (:ids)")
    suspend fun leaveAsTheyAre(ids: List<Long>)

    @Query("UPDATE dialogues SET state = 1, language = :language, ear = :ear, heard = :heard WHERE id = :id")
    suspend fun markReady(id: Long, language: String, ear: String, heard: String)

    /**
     * The text that is there stays, whatever was planned for it. [ear], when given, is a better model
     * that has listened since and found nothing to write, and [heard] what is still true of the text then.
     */
    @Query("UPDATE dialogues SET state = 1, ear = COALESCE(:ear, ear), heard = COALESCE(:heard, heard) WHERE id = :id")
    suspend fun keepText(id: Long, ear: String? = null, heard: String? = null)

    @Query("SELECT COUNT(*) FROM segments WHERE dialogue_id = :dialogueId")
    suspend fun countSegments(dialogueId: Long): Int

    /** What is remembered of the hearing of every conversation that has a text with the name of this hearing model on it. */
    @Query("SELECT heard FROM dialogues WHERE ear = :ear AND EXISTS (SELECT 1 FROM segments WHERE dialogue_id = dialogues.id)")
    suspend fun heardWithTextBy(ear: String): List<String>

    /** What could not be written down is tried once more, now that something has changed. */
    @Query("UPDATE dialogues SET state = 0 WHERE state = 2 AND audio_file IS NOT NULL")
    suspend fun retryFailed()

    @Query("SELECT id FROM dialogues WHERE state = 2 AND audio_file IS NOT NULL")
    suspend fun failedIds(): List<Long>

    /** What nobody has listened to yet comes first. */
    @Query("SELECT id FROM dialogues WHERE state IN (0, 3) AND audio_file IS NOT NULL ORDER BY state, id")
    suspend fun waitingIds(): List<Long>

    @Query("DELETE FROM dialogues WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM segments WHERE dialogue_id = :dialogueId")
    suspend fun deleteSegments(dialogueId: Long)

    @Query("DELETE FROM speakers WHERE dialogue_id = :dialogueId")
    suspend fun deleteSpeakers(dialogueId: Long)

    @Query("SELECT audio_file FROM dialogues WHERE audio_file IS NOT NULL")
    suspend fun audioFiles(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSpeakers(speakers: List<SpeakerEntity>)

    @Query("SELECT * FROM speakers WHERE dialogue_id = :dialogueId ORDER BY speaker")
    suspend fun speakers(dialogueId: Long): List<SpeakerEntity>

    @Query("UPDATE speakers SET person_id = :personId WHERE dialogue_id = :dialogueId AND speaker = :speaker")
    suspend fun assignSpeaker(dialogueId: Long, speaker: Int, personId: Long?)

    @Query(
        """
        SELECT s.dialogue_id, s.speaker, s.person_id, s.speech_ms, p.name, p.photo_path, p.is_self
        FROM speakers s LEFT JOIN persons p ON p.id = s.person_id
        ORDER BY s.dialogue_id, s.speaker
        """,
    )
    fun observeAllSpeakers(): Flow<List<SpeakerRow>>

    @Query(
        """
        SELECT s.dialogue_id, s.speaker, s.person_id, s.speech_ms, p.name, p.photo_path, p.is_self
        FROM speakers s LEFT JOIN persons p ON p.id = s.person_id
        WHERE s.dialogue_id = :dialogueId ORDER BY s.speaker
        """,
    )
    fun observeSpeakers(dialogueId: Long): Flow<List<SpeakerRow>>

    @Insert
    suspend fun insertSegments(segments: List<SegmentEntity>)

    @Query("SELECT * FROM segments WHERE dialogue_id = :dialogueId ORDER BY start_ms, id")
    fun observeSegments(dialogueId: Long): Flow<List<SegmentEntity>>

    @Query("SELECT * FROM segments WHERE id = :id")
    suspend fun segment(id: Long): SegmentEntity?

    @Query("SELECT * FROM segments WHERE dialogue_id = :dialogueId ORDER BY start_ms, id")
    suspend fun segments(dialogueId: Long): List<SegmentEntity>

    @Query("UPDATE segments SET text = :text, words = '' WHERE id = :id")
    suspend fun updateSegmentText(id: Long, text: String)

    @Query("UPDATE segments SET speaker = :speaker WHERE id = :id")
    suspend fun updateSegmentSpeaker(id: Long, speaker: Int)

    @Query("DELETE FROM segments WHERE id = :id")
    suspend fun deleteSegment(id: Long)

    @Query(
        """
        SELECT g.id AS segment_id, g.dialogue_id, d.title, d.recorded_at, d.duration_ms, g.speaker, g.start_ms, g.end_ms,
            g.text, s.person_id, p.name, p.is_self
        FROM segments g
        JOIN dialogues d ON d.id = g.dialogue_id
        LEFT JOIN speakers s ON s.dialogue_id = g.dialogue_id AND s.speaker = g.speaker
        LEFT JOIN persons p ON p.id = s.person_id
        WHERE d.state IN (1, 3)
        ORDER BY d.recorded_at, g.dialogue_id, g.start_ms, g.id
        """,
    )
    fun observeLines(): Flow<List<SpokenLine>>
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_messages ORDER BY id")
    fun observeAll(): Flow<List<ChatMessageEntity>>

    @Insert
    suspend fun insert(message: ChatMessageEntity): Long

    @Query("DELETE FROM chat_messages")
    suspend fun clear()

    @Query("DELETE FROM chat_messages WHERE id >= :id")
    suspend fun deleteFrom(id: Long)
}

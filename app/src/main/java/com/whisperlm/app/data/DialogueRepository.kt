package com.whisperlm.app.data

import androidx.room.withTransaction
import com.whisperlm.app.core.audio.SAMPLE_RATE
import com.whisperlm.app.core.audio.WavFile
import com.whisperlm.app.core.audio.WaveformBuilder
import com.whisperlm.app.core.database.DialogueEntity
import com.whisperlm.app.core.database.MnemeDatabase
import com.whisperlm.app.core.database.SegmentEntity
import com.whisperlm.app.core.database.SpeakerEntity
import com.whisperlm.app.core.database.VoiceSampleEntity
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.Line
import com.whisperlm.app.memory.MemoryLine
import com.whisperlm.app.ml.speaker.VoicePrint
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** What was found out about a recording. */
class ProcessedDialogue(val language: String, val lines: List<ProcessedLine>, val voices: List<ProcessedVoice>)
class ProcessedLine(val speaker: Int, val startMs: Long, val endMs: Long, val text: String)
class ProcessedVoice(val index: Int, val print: VoicePrint?, val speechMs: Long, val personId: Long?)

@Singleton
class DialogueRepository @Inject constructor(private val database: MnemeDatabase, private val files: AppFiles) {
    private val dao = database.dialogues()
    private val persons = database.persons()

    val dialogues: Flow<List<Dialogue>> = combine(dao.observeAll(), dao.observeAllSpeakers()) { dialogues, speakers ->
        val bySpeaker = speakers.groupBy({ it.dialogueId }, { it.toDomain() })
        dialogues.map { it.toDomain(bySpeaker[it.id].orEmpty()) }
    }.flowOn(Dispatchers.Default)

    /** Everything that was ever said, oldest first. */
    val memory: Flow<List<MemoryLine>> = dao.observeLines().map { lines ->
        lines.map {
            MemoryLine(
                it.dialogueId, it.title, it.recordedAt, it.startMs, it.endMs,
                it.name ?: com.whisperlm.app.domain.Speaker.anonymousLabel(it.speaker), it.personId, it.text,
            )
        }
    }.flowOn(Dispatchers.Default)

    fun observe(id: Long): Flow<Dialogue?> =
        combine(dao.observe(id), dao.observeSpeakers(id)) { dialogue, speakers -> dialogue?.toDomain(speakers.map { it.toDomain() }) }

    fun observeLines(id: Long): Flow<List<Line>> = dao.observeSegments(id).map { list -> list.map { it.toDomain() } }

    suspend fun get(id: Long): DialogueEntity? = dao.get(id)

    suspend fun waiting(): List<Long> = dao.waitingIds()

    suspend fun create(audio: File, title: String, recordedAt: Long, durationMs: Long, waveform: ByteArray): Long = dao.insert(
        DialogueEntity(title = title, audioFile = audio.name, recordedAt = recordedAt, durationMs = durationMs, waveform = waveform),
    )

    /** Replaces everything known about what was said, in one step: readers never see half of it. */
    suspend fun saveResult(id: Long, result: ProcessedDialogue) = database.withTransaction {
        if (dao.get(id) == null) return@withTransaction // deleted while we were listening
        dao.deleteSegments(id)
        dao.deleteSpeakers(id)
        dao.insertSpeakers(result.voices.map { SpeakerEntity(id, it.index, it.personId, it.speechMs, it.print?.vector?.toBytes()) })
        dao.insertSegments(
            result.lines.map { SegmentEntity(dialogueId = id, speaker = it.speaker, startMs = it.startMs, endMs = it.endMs, text = it.text) },
        )
        dao.updateState(id, DialogueEntity.STATE_READY, result.language)
    }

    suspend fun markFailed(id: Long) = dao.updateState(id, DialogueEntity.STATE_FAILED, "")

    suspend fun markWaiting(id: Long) = dao.updateState(id, DialogueEntity.STATE_WAITING, "")

    suspend fun rename(id: Long, title: String, recordedAt: Long) = dao.updateDetails(id, title.trim(), recordedAt)

    /**
     * Says who a voice belongs to, or null for nobody known. The voice is remembered,
     * so the person is recognised in the next recording.
     */
    suspend fun assignSpeaker(dialogueId: Long, speaker: Int, personId: Long?) = database.withTransaction {
        val row = dao.speakers(dialogueId).firstOrNull { it.speaker == speaker } ?: return@withTransaction
        if (row.personId == personId) return@withTransaction
        row.personId?.let { persons.deleteSamplesFrom(dialogueId, it) }
        dao.assignSpeaker(dialogueId, speaker, personId)
        if (personId != null && row.vector != null && row.speechMs >= MIN_SPEECH_TO_LEARN_MS) {
            persons.insertSample(
                VoiceSampleEntity(personId = personId, dialogueId = dialogueId, speechMs = row.speechMs, vector = row.vector),
            )
        }
    }

    suspend fun editLine(id: Long, text: String) {
        if (text.isBlank()) dao.deleteSegment(id) else dao.updateSegmentText(id, text.trim())
    }

    suspend fun moveLine(id: Long, speaker: Int) = dao.updateSegmentSpeaker(id, speaker)

    suspend fun delete(id: Long) {
        val dialogue = dao.get(id) ?: return
        dao.delete(id)
        dialogue.audioFile?.let { files.recording(it).delete() }
    }

    /**
     * Finds recordings that never made it into the memory because the app or the
     * phone stopped in the middle, and brings them back. Returns their ids.
     *
     * @param before when this run of the app began; what was written later is still being worked on
     */
    suspend fun rescueLostRecordings(before: Long): List<Long> = withContext(Dispatchers.IO) {
        val known = dao.audioFiles().toSet()
        files.recordings.listFiles().orEmpty()
            .filter { it.extension == "wav" && it.name !in known && it.lastModified() < before }
            .mapNotNull { file ->
                val rescued = runCatching {
                    WavFile(file).use { wav ->
                        if (wav.samples < SAMPLE_RATE * 2) return@use null
                        val waveform = WaveformBuilder()
                        var at = 0L
                        while (at < wav.samples) {
                            val part = wav.read(at, minOf(SAMPLE_RATE.toLong(), wav.samples - at).toInt())
                            waveform.add(ShortArray(part.size) { (part[it] * 32767f).toInt().toShort() })
                            at += part.size
                        }
                        val started = file.lastModified() - wav.durationMs
                        create(file, "Συνομιλία που διασώθηκε", started, wav.durationMs, waveform.build())
                    }
                }.getOrNull()
                if (rescued == null) file.delete()
                rescued
            }
    }

    private companion object {
        const val MIN_SPEECH_TO_LEARN_MS = 4_000L
    }
}

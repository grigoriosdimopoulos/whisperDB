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
import com.whisperlm.app.core.database.Written
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.Heard
import com.whisperlm.app.domain.Line
import com.whisperlm.app.domain.WordMark
import com.whisperlm.app.memory.MemoryLine
import com.whisperlm.app.ml.models.Recommended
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

/** What was found out about a recording, the file name of the model that listened, and what became of the sound. */
class ProcessedDialogue(
    val language: String, val lines: List<ProcessedLine>, val voices: List<ProcessedVoice>, val ear: String = "", val heard: Heard? = null,
)
class ProcessedLine(val speaker: Int, val startMs: Long, val endMs: Long, val text: String, val words: List<WordMark> = emptyList())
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

    /**
     * Replaces everything known about what was said, in one step: readers never see half
     * of it. Names that somebody gave to the voices stay with them.
     *
     * A hearing that understood nothing never takes the place of a text: then the text
     * stays as it is, and the answer is false.
     */
    suspend fun saveResult(id: Long, result: ProcessedDialogue): Boolean = database.withTransaction {
        val before = dao.get(id) ?: return@withTransaction true // deleted while we were listening
        if (result.lines.isEmpty() && dao.countSegments(id) > 0) {
            if (Recommended.rank(result.ear) < Recommended.rank(before.ear)) {
                // That the better ear has listened is remembered, or it would be offered this recording for ever.
                // The text is not its work, so how long the one before it took is no longer said of anybody.
                dao.keepText(id, result.ear, Heard.decode(before.heard)?.copy(voicesMs = 0, wordsMs = 0)?.encoded())
            } else {
                dao.keepText(id)
            }
            return@withTransaction false
        }
        val names = namesBefore(id, result.lines)
        dao.deleteSegments(id)
        dao.deleteSpeakers(id)
        dao.insertSpeakers(result.voices.map { SpeakerEntity(id, it.index, names[it.index] ?: it.personId?.takeIf { p -> p !in names.values }, it.speechMs, it.print?.vector?.toBytes()) })
        dao.insertSegments(
            result.lines.map { SegmentEntity(dialogueId = id, speaker = it.speaker, startMs = it.startMs, endMs = it.endMs, text = it.text, words = it.words.encoded()) },
        )
        dao.markReady(id, result.language, result.ear, result.heard?.encoded().orEmpty())
        true
    }

    /** Whose voice each of the new voices was the last time this recording was listened to: the one that spoke at the same moments. */
    private suspend fun namesBefore(id: Long, lines: List<ProcessedLine>): Map<Int, Long> {
        class Match(val voice: Int, val person: Long, val ms: Long)

        val named = dao.speakers(id).mapNotNull { s -> s.personId?.let { s.speaker to it } }.toMap()
        if (named.isEmpty()) return emptyMap()
        val before = dao.segments(id)
        val matches = lines.groupBy { it.speaker }.mapNotNull { (voice, own) ->
            val shared = HashMap<Int, Long>()
            for (line in own) {
                for (old in before) shared.merge(old.speaker, maxOf(0L, minOf(line.endMs, old.endMs) - maxOf(line.startMs, old.startMs)), Long::plus)
            }
            val best = shared.maxByOrNull { it.value } ?: return@mapNotNull null
            // A voice from further away may not have been noticed at all the last time.
            val enough = best.value > 0 && best.value * 2 >= shared.values.sum() && best.value * 4 >= own.sumOf { it.endMs - it.startMs }
            named[best.key]?.takeIf { enough }?.let { Match(voice, it, best.value) }
        }
        // Nobody speaks with two voices.
        return matches.sortedByDescending { it.ms }.distinctBy { it.person }.associate { it.voice to it.person }
    }

    suspend fun markFailed(id: Long) = dao.markFailed(id)

    /** Recordings to be listened to again. What is known about them stays until then. */
    suspend fun hearAgain(ids: List<Long>) = database.withTransaction { ids.chunked(500).forEach { dao.hearAgain(it) } }

    /** Forgets that some recordings were to be listened to again, and says which. */
    suspend fun leaveAsTheyAre(): Set<Long> = database.withTransaction { dao.toHearAgain().toSet().also { dao.leaveAsTheyAre() } }

    /**
     * The same for those alone whose text is [goodEnough]. What has no text has nothing to lose and goes on waiting,
     * and so does [except], which is being written down.
     */
    suspend fun leaveAsTheyAre(except: Long?, goodEnough: (Written) -> Boolean): Set<Long> = database.withTransaction {
        dao.writtenAndWaiting().filter { it.id != except && goodEnough(it) }.map { it.id }.toSet().also { ids -> ids.chunked(500).forEach { dao.leaveAsTheyAre(it) } }
    }

    /** Those that could not be written down wait for their turn once more. Says which. */
    suspend fun retryFailed(): Set<Long> = database.withTransaction { dao.failedIds().toSet().also { dao.retryFailed() } }

    suspend fun hasText(id: Long): Boolean = dao.countSegments(id) > 0

    /** Whether a hearing model of this name has written a text here itself: then it works on this phone. */
    suspend fun hasTextBy(ear: String): Boolean = dao.heardWithTextBy(ear).any(Heard::wroteIt)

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
        const val MIN_SPEECH_TO_LEARN_MS = 2_500L
    }
}

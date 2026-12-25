package com.whisperlm.app.data

import android.net.Uri
import com.whisperlm.app.core.database.MnemeDatabase
import com.whisperlm.app.core.database.PersonEntity
import com.whisperlm.app.core.database.VoiceSampleEntity
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.text.Phonetics
import com.whisperlm.app.domain.Person
import com.whisperlm.app.ml.speaker.VoicePrint
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

@Singleton
class PeopleRepository @Inject constructor(database: MnemeDatabase, private val files: AppFiles) {
    private val dao = database.persons()

    val people: Flow<List<Person>> = dao.observeAll().map { list -> list.map { it.toDomain() } }
    val self: Flow<Person?> = people.map { list -> list.firstOrNull { it.isSelf } }

    fun observe(id: Long): Flow<Person?> = people.map { list -> list.firstOrNull { it.id == id } }

    /** The person with this name, or a new one. Typing a known name never makes a double. */
    suspend fun findOrCreate(name: String): Long {
        val clean = name.trim().replace(Regex("\\s+"), " ")
        require(clean.isNotEmpty()) { "a person needs a name" }
        val key = Phonetics.plain(clean)
        dao.getAll().firstOrNull { Phonetics.plain(it.name) == key }?.let { return it.id }
        return dao.insert(PersonEntity(name = clean))
    }

    suspend fun save(person: Person): Long {
        val old = if (person.id == 0L) null else dao.get(person.id)
        if (old == null) {
            return dao.insert(
                PersonEntity(
                    name = person.name.trim(), relation = person.relation.trim(), age = person.age, notes = person.notes.trim(),
                    photoPath = person.photoPath, isSelf = person.isSelf,
                ),
            )
        }
        dao.update(
            old.copy(
                name = person.name.trim(), relation = person.relation.trim(), age = person.age, notes = person.notes.trim(),
                photoPath = person.photoPath,
            ),
        )
        if (old.photoPath != person.photoPath) files.delete(old.photoPath)
        return old.id
    }

    /** Creates or renames the owner of the phone. */
    suspend fun saveSelf(name: String): Long {
        val self = dao.getSelf()
        if (self != null) {
            dao.update(self.copy(name = name.trim()))
            return self.id
        }
        return dao.insert(PersonEntity(name = name.trim(), isSelf = true))
    }

    suspend fun setPhoto(personId: Long, uri: Uri) {
        val path = files.importPhoto(uri)
        val person = dao.get(personId)
        if (person == null) {
            files.delete(path)
            return
        }
        dao.update(person.copy(photoPath = path))
        files.delete(person.photoPath)
    }

    suspend fun delete(id: Long) {
        val person = dao.get(id) ?: return
        dao.delete(id)
        files.delete(person.photoPath)
    }

    /** Remembers how a person sounds, from a recording made for this purpose. */
    suspend fun enroll(personId: Long, voice: VoicePrint) {
        dao.deleteEnrolledSamples(personId)
        dao.insertSample(VoiceSampleEntity(personId = personId, speechMs = voice.speechMs, vector = voice.vector.toBytes()))
    }

    suspend fun forgetVoice(personId: Long) = dao.deleteSamples(personId)

    /** All known voices, by person. */
    suspend fun knownVoices(): Map<Long, List<FloatArray>> = dao.allSamples().groupBy({ it.personId }, { it.vector.toFloats() })

    suspend fun names(): List<String> = people.first().map { it.name }
}

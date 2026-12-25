package com.whisperlm.app.processing

import com.whisperlm.app.core.database.MnemeDatabase
import com.whisperlm.app.data.PeopleRepository
import com.whisperlm.app.data.toFloats
import com.whisperlm.app.ml.speaker.VoiceMatcher
import javax.inject.Inject

/** Who the voices without a name might be: «Μήπως είναι η Μαρία;» */
class VoiceSuggestions @Inject constructor(private val database: MnemeDatabase, private val people: PeopleRepository) {

    /** Person id by speaker number, only for voices that have no name yet. */
    suspend fun forDialogue(dialogueId: Long): Map<Int, Long> {
        val unnamed = database.dialogues().speakers(dialogueId).filter { it.personId == null && it.vector != null }
        if (unnamed.isEmpty()) return emptyMap()
        val matches = VoiceMatcher.match(unnamed.map { it.vector!!.toFloats() }, people.knownVoices())
        return unnamed.zip(matches).mapNotNull { (row, match) -> match?.let { row.speaker to it.personId } }.toMap()
    }
}

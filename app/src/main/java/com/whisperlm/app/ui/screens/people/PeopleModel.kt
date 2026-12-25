package com.whisperlm.app.ui.screens.people

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.data.PeopleRepository
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.Person
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Two people who were heard together, and how often. */
data class Bond(val a: Long, val b: Long, val times: Int)

data class Circle(val people: List<Person>, val bonds: List<Bond>, /** Voices that nobody has given a name. */ val unknownVoices: Int)

@HiltViewModel
class PeopleModel @Inject constructor(private val people: PeopleRepository, dialogues: DialogueRepository) : ViewModel() {
    val circle: StateFlow<Circle?> = combine(people.people, dialogues.dialogues) { all, conversations -> Circle(order(all), bonds(conversations), unknown(conversations)) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun save(person: Person, onSaved: (Long) -> Unit) {
        viewModelScope.launch { onSaved(people.save(person)) }
    }

    companion object {
        /** The owner first, then those who are heard most. */
        fun order(people: List<Person>): List<Person> = people.sortedWith(compareByDescending<Person> { it.isSelf }.thenByDescending { it.dialogueCount }.thenByDescending { it.speechMs })

        fun bonds(conversations: List<Dialogue>): List<Bond> {
            val times = HashMap<Pair<Long, Long>, Int>()
            for (conversation in conversations) {
                val present = conversation.speakers.mapNotNull { it.personId }.distinct().sorted()
                for (i in present.indices) for (j in i + 1 until present.size) times.merge(present[i] to present[j], 1, Int::plus)
            }
            return times.map { (pair, n) -> Bond(pair.first, pair.second, n) }.sortedByDescending { it.times }.take(60)
        }

        fun unknown(conversations: List<Dialogue>): Int = conversations.sumOf { c -> c.speakers.count { it.personId == null } }
    }
}

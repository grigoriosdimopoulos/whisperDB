package com.whisperlm.app.memory

import com.whisperlm.app.core.text.Phonetics
import com.whisperlm.app.domain.Dialogue

/** A conversation that fits what was typed, with the line that says so, if it was not the title or a name. */
data class Found(val dialogue: Dialogue, val line: MemoryLine? = null)

/** Finds conversations while somebody is typing. */
class Search(private val lines: List<MemoryLine>) {
    private val index = MemoryIndex(lines)
    private val plain: List<String> = lines.map { Phonetics.plain(it.text) }

    fun find(typed: String, dialogues: List<Dialogue>): List<Found> {
        val key = Phonetics.plain(typed.trim())
        if (key.isEmpty()) return dialogues.map(::Found)
        val quotes = LinkedHashMap<Long, MemoryLine>()

        // Exactly these letters, also in the middle of a word that is not finished yet.
        for (i in lines.indices.reversed()) if (key in plain[i]) quotes.putIfAbsent(lines[i].dialogueId, lines[i])

        // Then the same words in another form, and no others: whoever types a word looks for that word.
        val terms = MemoryIndex.terms(typed).toSet()
        for (hit in index.search(terms, exactly = terms)) {
            if (quotes.size >= 60) break
            val best = hit.passage.lines.maxBy { line -> MemoryIndex.terms(line.text).count { it in terms } }
            quotes.putIfAbsent(hit.passage.dialogueId, best)
        }

        val named = dialogues.filter { d -> key in Phonetics.plain(d.title) || d.speakers.any { it.name != null && key in Phonetics.plain(it.name) } }
        val byId = dialogues.associateBy { it.id }
        val spoken = quotes.entries.filter { (id, _) -> named.none { it.id == id } }.mapNotNull { (id, line) -> byId[id]?.let { Found(it, line) } }
        return named.map { Found(it, quotes[it.id]) } + spoken
    }
}

package com.whisperlm.app.memory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Has everything that was ever said ready to be searched. It asks for the lines anew every time: the conversation
 * that somebody wants to know about may have been written down a moment ago. Only the work of putting them in
 * order is not done twice.
 */
internal class Keeper(private val lines: Flow<List<MemoryLine>>, private val names: Flow<Map<Long, String>>) {
    @Volatile private var last: Recall? = null

    suspend fun recall(): Recall = withContext(Dispatchers.Default) {
        val lines = lines.first()
        val names = names.first()
        last?.takeIf { it.knows(lines, names) } ?: Recall(MemoryIndex(lines), lines, names).also { last = it }
    }
}

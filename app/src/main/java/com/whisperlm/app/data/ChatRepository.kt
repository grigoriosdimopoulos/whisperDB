package com.whisperlm.app.data

import com.whisperlm.app.core.database.ChatMessageEntity
import com.whisperlm.app.core.database.MnemeDatabase
import com.whisperlm.app.domain.ChatMessage
import com.whisperlm.app.domain.ChatRole
import com.whisperlm.app.domain.Source
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

@Singleton
class ChatRepository @Inject constructor(database: MnemeDatabase) {
    private val dao = database.chat()

    /** Sources are stored as "dialogue:start" pairs, so a renamed conversation shows its new name and a deleted one disappears. */
    val messages: Flow<List<ChatMessage>> = combine(dao.observeAll(), database.dialogues().observeAll()) { messages, dialogues ->
        val byId = dialogues.associateBy { it.id }
        messages.map { m ->
            ChatMessage(
                id = m.id,
                role = if (m.role == USER) ChatRole.User else ChatRole.Assistant,
                text = m.text,
                sources = m.sources.split(' ').mapNotNull { pair ->
                    val dialogue = byId[pair.substringBefore(':').toLongOrNull()] ?: return@mapNotNull null
                    Source(dialogue.id, pair.substringAfter(':').toLongOrNull() ?: 0, dialogue.title, dialogue.recordedAt)
                },
                createdAt = m.createdAt,
            )
        }
    }

    suspend fun addQuestion(text: String): Long = dao.insert(ChatMessageEntity(role = USER, text = text))

    suspend fun addAnswer(text: String, sources: List<Source>): Long = dao.insert(
        ChatMessageEntity(role = ASSISTANT, text = text, sources = sources.joinToString(" ") { "${it.dialogueId}:${it.startMs}" }),
    )

    /** Removes a message and everything after it. */
    suspend fun deleteFrom(id: Long) = dao.deleteFrom(id)

    suspend fun clear() = dao.clear()

    private companion object {
        const val USER = "user"
        const val ASSISTANT = "assistant"
    }
}

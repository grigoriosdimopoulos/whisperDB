package com.whisperlm.app.ml.llm

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** A language model, as whoever wants to talk with it sees it. */
interface Mind {
    val state: StateFlow<LlmState>

    /** Loads the active model if it is not in memory already. With [urgent], somebody is waiting for an answer. */
    suspend fun wakeUp(urgent: Boolean = false): Boolean

    /** Reads the fixed beginning of every conversation ahead of the first question. */
    suspend fun warmUp(messages: List<LlmMessage>)

    suspend fun countTokens(text: String): Int

    suspend fun countTokens(messages: List<LlmMessage>): Int

    /** What the model says to these messages, bit by bit. */
    fun generate(messages: List<LlmMessage>, maxTokens: Int, temperature: Float = 0.3f): Flow<LlmEvent>

    /** Ends the answer that is being made. */
    fun stop()
}

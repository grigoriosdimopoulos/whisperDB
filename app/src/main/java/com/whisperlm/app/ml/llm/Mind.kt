package com.whisperlm.app.ml.llm

import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * A language model, as whoever wants to talk with it sees it. There may be several, of which only one fits into the
 * memory at a time: «who» is the one that is meant, and without it the one in use.
 */
interface Mind {
    val state: StateFlow<LlmState>

    /** The one with which the app has come to a bad end again and again, so that there is nothing left to try with it. */
    suspend fun hopeless(): String?

    /** Loads the model if it is not in memory already. With [urgent], somebody is waiting for an answer. */
    suspend fun wakeUp(urgent: Boolean = false, who: File? = null): Boolean

    /** Lets whoever is awake read the fixed beginning of every conversation ahead of the first question. */
    suspend fun warmUp(messages: List<LlmMessage>)

    suspend fun countTokens(text: String): Int

    suspend fun countTokens(messages: List<LlmMessage>): Int

    /** What the model says to these messages, bit by bit. */
    fun generate(messages: List<LlmMessage>, maxTokens: Int, temperature: Float = 0.3f, who: File? = null): Flow<LlmEvent>

    /** Ends the answer that is being made. */
    fun stop()
}

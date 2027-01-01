package com.whisperlm.app.ml.llm

/** The C++ side, see cpp/jni/llm_jni.cpp. All text is UTF-8 bytes. */
internal object LlamaNative {
    interface LoadListener {
        fun onProgress(fraction: Float): Boolean
    }

    interface GenerateListener {
        fun onPrompt(done: Int, total: Int): Boolean
        fun onText(utf8: ByteArray): Boolean
    }

    @JvmStatic external fun nativeLoad(
        path: ByteArray, contextSize: Int, threads: Int, threadsBatch: Int, gpu: Boolean, light: Boolean, lexicon: ByteArray, listener: LoadListener?,
    ): ByteArray?

    @JvmStatic external fun nativeUnload()
    @JvmStatic external fun nativeCancel()
    @JvmStatic external fun nativeSetThreads(threads: Int, threadsBatch: Int)
    @JvmStatic external fun nativeInfoText(): ByteArray
    @JvmStatic external fun nativeInfoNumbers(): LongArray
    @JvmStatic external fun nativeCountTokens(text: ByteArray): Int
    @JvmStatic external fun nativeCountChatTokens(roles: Array<ByteArray>, contents: Array<ByteArray>): Int
    @JvmStatic external fun nativeWarmUp(roles: Array<ByteArray>, contents: Array<ByteArray>): Boolean

    @JvmStatic external fun nativeGenerate(
        roles: Array<ByteArray>, contents: Array<ByteArray>, maxTokens: Int, temperature: Float, topK: Int, topP: Float,
        minP: Float, repeatPenalty: Float, seed: Int, listener: GenerateListener,
    ): LongArray?

    /** How likely each of the texts is after what stands before it, as the logarithm of its probability. Empty when it was stopped or went wrong. */
    @JvmStatic external fun nativeWeigh(before: ByteArray, texts: Array<ByteArray>): FloatArray

    @JvmStatic external fun nativeBench(promptTokens: Int, outputTokens: Int): FloatArray
}

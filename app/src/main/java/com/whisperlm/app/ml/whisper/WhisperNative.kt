package com.whisperlm.app.ml.whisper

/** The C++ side, see cpp/jni/stt_jni.cpp. All text is UTF-8 bytes, lists are separated by U+001F, all times are milliseconds. */
internal object WhisperNative {
    interface Listener {
        fun onProgress(fraction: Float)

        /** Where there is speech, as pairs of begin and end. */
        fun onSpeech(spans: LongArray)

        /**
         * [times] holds begin and end of each word, [sure] how certain it is, [strange] whether no dictionary has it.
         * [reading] is 0 for what was written down. When the doubts are wanted, other ways to read the same [piece] of the
         * sound come after it, with the numbers 1, 2, ... and a [score] each: how likely the model finds it, in nats.
         */
        fun onSegment(
            startMs: Long, endMs: Long, noSpeech: Float, confidence: Float, words: ByteArray, times: LongArray, sure: FloatArray, strange: BooleanArray,
            piece: Int, reading: Int, score: Float,
        )

        /** Not a word was understood: all of it is listened to once more, from the start. */
        fun onAgain()

        /** At the end of a recording, what became of its sound: see [com.whisperlm.app.domain.Heard.of]. */
        fun onHeard(numbers: LongArray)
    }

    /**
     * Null when it is loaded, and else why not, beginning with one word: unreadable, cut, foreign, memory or cpu.
     * With [light] the weights stay in the file: slower, but with little memory of its own. Whisper has only one way.
     */
    @JvmStatic external fun nativeLoad(path: ByteArray, light: Boolean): ByteArray?
    @JvmStatic external fun nativeUnload()
    /** Stops the work that was, or will be, started with this ticket, and no other. */
    @JvmStatic external fun nativeCancel(ticket: Long)
    @JvmStatic external fun nativeDescription(): ByteArray
    @JvmStatic external fun nativeMultilingual(): Boolean

    /**
     * Returns the language, "?" when none was found, "" when it was stopped, and "!" with the reason behind it when it failed.
     * That begins with one word, too: numbers (what the model computes are none), memory, compute, sound or unloaded.
     * [pieces] says where the recording is cut already, as pairs of begin and end, in samples; empty when it is not.
     */
    @JvmStatic external fun nativeTranscribe(
        audio: ByteArray, vad: ByteArray, lexicon: ByteArray, language: ByteArray, names: ByteArray, pieces: LongArray, doubts: Boolean, ticket: Long,
        listener: Listener,
    ): ByteArray?
}

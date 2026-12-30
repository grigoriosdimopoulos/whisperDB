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

    @JvmStatic external fun nativeLoad(path: ByteArray): Boolean
    @JvmStatic external fun nativeUnload()
    /** Stops the work that was, or will be, started with this ticket, and no other. */
    @JvmStatic external fun nativeCancel(ticket: Long)
    @JvmStatic external fun nativeDescription(): ByteArray
    @JvmStatic external fun nativeMultilingual(): Boolean

    /** Returns the language, "?" when none was found, "" when it was stopped, "!" when the model does not work, null when it failed otherwise. */
    @JvmStatic external fun nativeTranscribe(
        audio: ByteArray, vad: ByteArray, lexicon: ByteArray, language: ByteArray, names: ByteArray, doubts: Boolean, ticket: Long, listener: Listener,
    ): ByteArray?
}

package com.whisperlm.app.ml.whisper

/** The C++ side, see cpp/jni/stt_jni.cpp. All text is UTF-8 bytes, lists are separated by U+001F, all times are milliseconds. */
internal object WhisperNative {
    interface Listener {
        fun onProgress(fraction: Float)

        /** Where there is speech, as pairs of begin and end. */
        fun onSpeech(spans: LongArray)

        /** [times] holds begin and end of each word, [sure] how certain it is. */
        fun onSegment(startMs: Long, endMs: Long, noSpeech: Float, confidence: Float, words: ByteArray, times: LongArray, sure: FloatArray)
    }

    @JvmStatic external fun nativeLoad(path: ByteArray): Boolean
    @JvmStatic external fun nativeUnload()
    @JvmStatic external fun nativeCancel()
    @JvmStatic external fun nativeDescription(): ByteArray
    @JvmStatic external fun nativeMultilingual(): Boolean

    @JvmStatic external fun nativeTranscribe(
        audio: ByteArray, vad: ByteArray, lexicon: ByteArray, language: ByteArray, names: ByteArray, listener: Listener,
    ): ByteArray?

    @JvmStatic external fun nativeDetectSpeech(audio: ByteArray, vad: ByteArray): LongArray?
}

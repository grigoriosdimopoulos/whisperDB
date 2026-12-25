package com.whisperlm.app.ml.whisper

/** The C++ side, see cpp/jni/stt_jni.cpp. All text is UTF-8 bytes, all times are milliseconds. */
internal object WhisperNative {
    interface Listener {
        fun onProgress(fraction: Float)

        /** Where there is speech, as pairs of begin and end. */
        fun onSpeech(spans: LongArray)

        /** [words] are separated by U+001F; [times] holds begin and end of each. */
        fun onSegment(startMs: Long, endMs: Long, noSpeech: Float, confidence: Float, words: ByteArray, times: LongArray)
    }

    @JvmStatic external fun nativeLoad(path: ByteArray): Boolean
    @JvmStatic external fun nativeUnload()
    @JvmStatic external fun nativeCancel()
    @JvmStatic external fun nativeDescription(): ByteArray
    @JvmStatic external fun nativeMultilingual(): Boolean

    @JvmStatic external fun nativeTranscribe(
        audio: ByteArray, vad: ByteArray, language: ByteArray, initialPrompt: ByteArray, translate: Boolean, threads: Int,
        listener: Listener,
    ): ByteArray?

    @JvmStatic external fun nativeDetectSpeech(audio: ByteArray, vad: ByteArray): LongArray?
}

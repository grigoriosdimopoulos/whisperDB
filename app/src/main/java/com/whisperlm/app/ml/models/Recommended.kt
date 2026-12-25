package com.whisperlm.app.ml.models

/**
 * Models that were tried with Greek conversations. The app cannot download them itself,
 * because it has no access to the internet; the browser of the phone can.
 */
data class Recommended(val kind: ModelKind, val title: String, val size: String, val why: String, val url: String) {
    val fileName: String get() = url.substringAfterLast('/')

    companion object {
        private const val HF = "https://huggingface.co"

        val all: List<Recommended> = listOf(
            Recommended(
                ModelKind.Speech, "Whisper Large v3 Turbo", "574 MB", "Τα καλύτερα ελληνικά. Για νεότερα, δυνατά κινητά.",
                "$HF/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin",
            ),
            Recommended(
                ModelKind.Speech, "Whisper Small", "190 MB", "Πολύ πιο γρήγορο, με μερικά λάθη περισσότερα.",
                "$HF/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin",
            ),
            Recommended(
                ModelKind.Chat, "Gemma 3 · 1B", "720 MB", "Ο πιο γρήγορος νους που ξέρει καλά ελληνικά. Ξεκίνα από αυτόν.",
                "$HF/ggml-org/gemma-3-1b-it-qat-GGUF/resolve/main/gemma-3-1b-it-qat-Q4_0.gguf",
            ),
            Recommended(
                ModelKind.Chat, "Gemma 4 · E2B", "2,6 GB", "Πιο έξυπνος και ακριβής, γράφει πιο αργά. Θέλει κινητό με 8 GB μνήμη ή περισσότερη.",
                "$HF/unsloth/gemma-4-E2B-it-qat-GGUF/resolve/main/gemma-4-E2B-it-qat-UD-Q4_K_XL.gguf",
            ),
        )

        fun of(kind: ModelKind): List<Recommended> = all.filter { it.kind == kind }
    }
}

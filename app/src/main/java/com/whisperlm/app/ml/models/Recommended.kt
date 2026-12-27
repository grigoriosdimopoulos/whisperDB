package com.whisperlm.app.ml.models

/**
 * Models that were tried with Greek conversations. The app cannot download them itself,
 * because it has no access to the internet; the browser of the phone can.
 */
data class Recommended(val kind: ModelKind, val title: String, val size: String, val why: String, val url: String) {
    val fileName: String get() = url.substringAfterLast('/')

    companion object {
        private const val HF = "https://huggingface.co"

        /** What the two first hearing models understand; "" means that they find out by themselves. */
        val SHARP_LANGUAGES = setOf("", "el", "en", "ar", "de", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh")

        val all: List<Recommended> = listOf(
            Recommended(
                ModelKind.Speech, "Cohere Transcribe 2", "1,4 GB", "Τα καλύτερα ελληνικά, και από μακριά. Για δυνατά κινητά με 8 GB μνήμη ή περισσότερη.",
                "$HF/handy-computer/cohere-transcribe-2.0-gguf/resolve/main/cohere-transcribe-2.0-Q4_K_M.gguf",
            ),
            Recommended(
                ModelKind.Speech, "Cohere Transcribe 2 Nano", "335 MB", "Πιο γρήγορο και ελαφρύ, με τα διπλάσια λάθη.",
                "$HF/handy-computer/cohere-transcribe-2.0-nano-gguf/resolve/main/cohere-transcribe-2.0-nano-Q4_K_M.gguf",
            ),
            Recommended(
                ModelKind.Speech, "Whisper Large v3 Turbo", "574 MB", "Μόνο για γλώσσες που δεν ξέρουν τα άλλα δύο, όπως αλβανικά, ρωσικά και τουρκικά.",
                "$HF/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin",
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

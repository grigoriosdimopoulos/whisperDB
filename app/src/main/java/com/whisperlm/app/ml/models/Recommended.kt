package com.whisperlm.app.ml.models

/**
 * Models to choose from. The hearing models and the small minds were measured with Greek conversations; a mind that
 * was not says so. The app cannot download them itself, because it has no access to the internet; the browser of
 * the phone can.
 *
 * @param bytes the size of the file, to the byte
 * @param errors for hearing: wrong words in a hundred, measured with the engine of this app on Greek sentences
 *   that are read out, placed by computation in rooms with some noise, three metres from the microphone: the two
 *   Cohere over ten recordings (1860 words), Whisper over the first five of them (908 words); null for what was not measured
 * @param rank for hearing: how well it hears Greek compared to the others, 1 for the best
 * @param first worth showing to everybody; the others are for whoever wants to try more
 */
data class Recommended(
    val kind: ModelKind,
    val title: String,
    val bytes: Long,
    val why: String,
    val url: String,
    val errors: Int? = null,
    val rank: Int = LARGE,
    val first: Boolean = true,
) {
    val fileName: String get() = url.substringAfterLast('/')
    val size: String get() = ModelStore.gigabytes(bytes)

    /** One of the Whisper family: the only ones that know languages like Albanian, Russian and Turkish. */
    val whisper: Boolean get() = kind == ModelKind.Speech && rank == WHISPER

    companion object {
        private const val HF = "https://huggingface.co"

        /** What a browser puts behind the name of a file that it downloads once more, as the app would store it. */
        private val COPY = Regex("""[ ._-]?[(_]?\d{1,3}[)_]?""")

        /**
         * Whether a file of this [name] is the one that the page calls [fileName]. A browser that has seen the name before
         * adds a number to it, like " (1)" or "-1", and the app keeps no brackets in the names of its files.
         */
        internal fun named(name: String, fileName: String): Boolean {
            if (name == fileName) return true
            val stem = fileName.substringBeforeLast('.')
            val ending = fileName.substring(stem.length)
            if (name.length <= fileName.length || !name.startsWith(stem) || !name.endsWith(ending)) return false
            var added = name.substring(stem.length, name.length - ending.length)
            // A browser that does not know what a .gguf is puts ".bin" behind it or in its place, and the app then adds ".gguf" once more.
            if (ending == ".gguf") added = added.removeSuffix(".bin").removeSuffix(ending)
            return added.isEmpty() || COPY.matches(added)
        }

        /** The ranks of hearing: the large Cohere Transcribe, the small one, and Whisper. */
        const val LARGE = 1
        const val NANO = 2
        const val WHISPER = 3

        /** The files of the small Cohere Transcribe stay under this size, those of the large one do not. */
        const val SMALL = 1_000_000_000L

        /** What the hearing models of Cohere understand; "" means that they find out by themselves. */
        val SHARP_LANGUAGES = setOf("", "el", "en", "ar", "de", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh")

        val all: List<Recommended> = listOf(
            Recommended(
                ModelKind.Speech, "Cohere Transcribe 2", 1_404_711_296,
                "Το πιο ακριβές για ελληνικά, και από μακριά. Θέλει περίπου τριπλάσιο χρόνο από το Nano, και κινητό με 8 GB μνήμη ή περισσότερη.",
                "$HF/handy-computer/cohere-transcribe-2.0-gguf/resolve/main/cohere-transcribe-2.0-Q4_K_M.gguf", errors = 5, rank = LARGE,
            ),
            Recommended(
                ModelKind.Speech, "Cohere Transcribe 2 Nano", 334_728_224,
                "Το πιο γρήγορο και ελαφρύ. Σε καθαρή ομιλία από κοντά γράφει σχεδόν όσο καλά και το μεγάλο, από μακριά κάνει τα διπλάσια λάθη.",
                "$HF/handy-computer/cohere-transcribe-2.0-nano-gguf/resolve/main/cohere-transcribe-2.0-nano-Q4_K_M.gguf", errors = 10, rank = NANO,
            ),
            Recommended(
                ModelKind.Speech, "Whisper Large v3 Turbo", 574_041_195,
                "Για γλώσσες που δεν ξέρουν τα δύο Cohere, όπως αλβανικά, ρωσικά και τουρκικά. Στα ελληνικά μένει πολύ πίσω, και θέλει πολλαπλάσιο χρόνο.",
                "$HF/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin", errors = 37, rank = WHISPER, first = false,
            ),
            Recommended(
                ModelKind.Chat, "Gemma 4 · E4B", 4_215_695_776, "Ο πιο σωστός από όσους έχω μετρήσει: κάνει τα λιγότερα λάθη, και όταν δεν βρίσκει κάτι, συνήθως το λέει. Θέλει πάνω από διπλάσιο χρόνο από το E2B, και κινητό με 12 GB μνήμη ή περισσότερη.",
                "$HF/unsloth/gemma-4-E4B-it-qat-GGUF/resolve/main/gemma-4-E4B-it-qat-UD-Q4_K_XL.gguf",
            ),
            Recommended(
                ModelKind.Chat, "Gemma 4 · E2B", 2_620_370_976, "Έξυπνος και αρκετά γρήγορος. Θέλει κινητό με 8 GB μνήμη ή περισσότερη.",
                "$HF/unsloth/gemma-4-E2B-it-qat-GGUF/resolve/main/gemma-4-E2B-it-qat-UD-Q4_K_XL.gguf",
            ),
            Recommended(
                ModelKind.Chat, "Nemotron 3.5 Bolt · E4B", 5_060_482_240, "Το E4B με επιπλέον εκπαίδευση από την NVIDIA, για να ακολουθεί πιο πιστά όσα του ζητάς. Στα ελληνικά δεν έχω μετρήσει τα λάθη του. Θέλει κινητό με 12 GB μνήμη ή περισσότερη.",
                "$HF/unsloth/NVIDIA-Nemotron-3.5-Bolt-E4B-GGUF/resolve/main/NVIDIA-Nemotron-3.5-Bolt-E4B-UD-Q4_K_XL.gguf",
            ),
            Recommended(
                ModelKind.Chat, "Gemma 4 · 12B", 6_716_356_800, "Ο μεγαλύτερος. Στα ελληνικά δεν έχω μετρήσει τα λάθη του. Σε κινητό με 12 GB μνήμη είναι στο όριο: διαβάζεται μέσα από το αρχείο του και απαντά πολύ αργά.",
                "$HF/unsloth/gemma-4-12B-it-qat-GGUF/resolve/main/gemma-4-12B-it-qat-UD-Q4_K_XL.gguf",
            ),
            Recommended(
                ModelKind.Chat, "Qwen 3.5 · 9B", 5_551_599_968, "Από άλλη οικογένεια, της Alibaba, άρα καλός για δεύτερη γνώμη. Στα ελληνικά δεν έχω μετρήσει τα λάθη του. Θέλει κινητό με 12 GB μνήμη ή περισσότερη, και αργεί.",
                "$HF/unsloth/Qwen3.5-9B-MTP-GGUF/resolve/main/Qwen3.5-9B-Q4_0.gguf",
            ),
            Recommended(
                ModelKind.Chat, "Gemma 3 · 1B", 720_425_600, "Ο πιο μικρός και γρήγορος. Μπερδεύεται εύκολα, γι' αυτό μόνο για κινητά με λίγη μνήμη.",
                "$HF/ggml-org/gemma-3-1b-it-qat-GGUF/resolve/main/gemma-3-1b-it-qat-Q4_0.gguf",
            ),
        )

        fun of(kind: ModelKind): List<Recommended> = all.filter { it.kind == kind }

        /**
         * The suggestion that a file on the phone is. A name that only looks like the suggested one
         * is believed when the size is right too: files of other models carry similar names.
         */
        fun of(model: ModelFile): Recommended? = all.firstOrNull { it.kind == model.kind && it.fileName == model.name } ?: known(model.kind, model.name, model.sizeBytes)

        /** The suggestion that a file is which has just arrived, whatever a browser has made of its name. */
        internal fun known(kind: ModelKind, name: String, bytes: Long): Recommended? = all.firstOrNull { it.kind == kind && it.bytes == bytes && named(name, it.fileName) }

        /** The hearing model that wrote a text, from the name of its file alone: the file may be gone by now. */
        private fun hearing(name: String): Recommended? = all.firstOrNull { it.kind == ModelKind.Speech && it.fileName == name }
            ?: all.firstOrNull { it.kind == ModelKind.Speech && named(name, it.fileName) }

        /** What to call a model in front of people. */
        fun title(model: ModelFile): String = of(model)?.title ?: plain(model.name)

        /** The same for a file that is only on its way in: nobody has looked into it yet. */
        fun title(name: String, bytes: Long): String = all.firstOrNull { it.bytes == bytes && named(name, it.fileName) }?.title ?: plain(name)

        /** The same for the hearing model that wrote a text, of which only the name of the file is left. */
        fun title(name: String): String = hearing(name)?.title ?: plain(name)

        /** The same when nothing is left of a hearing model but how well it hears. */
        fun title(rank: Int): String = if (rank >= WHISPER) "Whisper" else all.first { it.kind == ModelKind.Speech && it.rank == rank }.title

        private fun plain(name: String) = name.removeSuffix(".gguf").removeSuffix(".bin")

        /**
         * How well the hearing model in use hears Greek, 1 for the best. One that is not among the
         * suggestions is judged by what it is: the small Cohere Transcribe has "nano" in every name
         * it was given and its files stay under a gigabyte, those of the large one do not.
         * It is never better than what [rank] makes of its name alone.
         */
        fun rank(model: ModelFile): Int = of(model)?.rank ?: when {
            !model.sharp -> WHISPER
            "nano" in model.name.lowercase() || model.sizeBytes < SMALL -> NANO
            else -> LARGE
        }

        /**
         * The same for the model that wrote a text, from the name of its file alone. The files of
         * Whisper end in .bin. A text without a name was written before the app took notes, by Whisper.
         */
        fun rank(name: String): Int = hearing(name)?.rank ?: when {
            !ModelStore.wasSharp(name) -> WHISPER
            "nano" in name.lowercase() -> NANO
            else -> LARGE
        }

        /**
         * Whether a hearing model would write a text better than the one that wrote it did: [writer], by the name of its file.
         * The ranks were counted in Greek. Where the language that is [spoken] here is one that only Whisper knows, or such
         * a [language] was heard in the text, the others would write nonsense over it. "?" is a text without a word: there
         * is nothing to lose.
         *
         * @param equal one that hears just as well will do, too
         */
        fun betters(ear: ModelFile, writer: String, language: String, spoken: String, equal: Boolean = false): Boolean {
            if (ear.sharp && (spoken !in SHARP_LANGUAGES || language != "?" && language !in SHARP_LANGUAGES)) return false
            return rank(writer) > rank(ear) || equal && rank(writer) == rank(ear)
        }
    }
}

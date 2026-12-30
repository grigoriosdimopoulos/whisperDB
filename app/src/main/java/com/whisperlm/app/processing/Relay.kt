package com.whisperlm.app.processing

import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.settings.EarNote
import com.whisperlm.app.domain.Trial
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.ml.whisper.DeadModelException
import com.whisperlm.app.ml.whisper.NoModelException
import com.whisperlm.app.ml.whisper.Transcript
import kotlinx.coroutines.CancellationException

/**
 * Who listens to a recording, one after the other. The hearing model in use comes first. When it writes not a
 * word although there are voices, or breaks off, the next one listens as well: the words of a weaker model are
 * better than none.
 *
 * Nobody is given a recording before the trial with the words that the app knows has shown that it works on this
 * phone: half a minute, where a conversation may take an hour, and one that writes other words than were said would
 * never be found out by its silence. One that gave nothing is asked about its trial once more. Whoever fails does
 * not work here, whatever the reason is, and is taken out of use.
 *
 * @property listen lets a model write the recording down; `after` is the one before it that listened and gave
 *   nothing, `instead` the one before it that was not asked because it does not work here
 * @property trial what a model made of the recording with the known words, now or an earlier time; null when nobody
 *   can tell, or when nobody needs to ask: `before` it listens, what it has written here speaks for it
 * @property retire this model does not work here
 */
internal class Relay(
    private val listen: suspend (ear: ModelFile, after: ModelFile?, instead: ModelFile?) -> Transcript,
    private val trial: suspend (ear: ModelFile, before: Boolean) -> Trial?,
    private val retire: suspend (ear: ModelFile, trial: Trial) -> Unit,
) {
    /**
     * @param ears in the order in which they are asked
     * @param alone no other hearing model on this phone may work and knows the language that is spoken. That is more
     *   than the first of them being the only one in [ears]: others are left out when they would not better the text that is there
     */
    suspend fun run(ears: List<ModelFile>, alone: Boolean): Transcript {
        // What the first one said that works and found no words, and what went wrong first.
        var silence: Pair<ModelFile, Transcript>? = null
        var failure: Exception? = null
        // The last one that listened and gave nothing, and the last one that was passed over.
        var inVain: ModelFile? = null
        var passedOver: ModelFile? = null
        for ((i, ear) in ears.withIndex()) {
            val transcript = try {
                // One that is too much for the phone is asked all the same when there is no other: a slow one still writes, and
                // whoever counts the deaths puts an end to one that brings the app down.
                val unfit = failed(ear, before = true)?.takeIf { !it.tooMuch || !alone }
                if (unfit != null) {
                    if (failure == null) failure = doesNotWork(ear)
                    retire(ear, unfit)
                    passedOver = ear
                    continue
                }
                listen(ear, inVain, passedOver)
            } catch (e: CancellationException) {
                throw e
            } catch (e: NoModelException) {
                // Somebody has just deleted it. That of a stand-in changes nothing for the others.
                if (i == 0) throw e
                continue
            } catch (e: DeadModelException) {
                if (failure == null) failure = e
                retire(ear, Trial(end = if (e.unreadable) Trial.End.Unreadable else Trial.End.Broken))
                inVain = ear
                continue
            } catch (e: Exception) {
                if (failure == null) failure = e
                try {
                    failed(ear, before = false)?.let { retire(ear, it) }
                } catch (gone: NoModelException) {
                    if (i == 0) throw gone
                }
                inVain = ear
                continue
            }
            if (transcript.segments.isNotEmpty()) {
                val first = silence?.first ?: return transcript
                return transcript.copy(heard = transcript.heard?.copy(inVain = Recommended.rank(first)))
            }
            val heard = transcript.heard
            // Without any sound, there is nothing to find out about the model either.
            if (heard == null || heard.mute) return silence?.second ?: transcript
            val bad = try {
                failed(ear, before = false)
            } catch (gone: NoModelException) {
                // A stand-in that went while it was asked about its silence: nobody knows what that silence was worth.
                if (i == 0) throw gone
                continue
            }
            inVain = ear
            if (bad != null) {
                if (failure == null) failure = doesNotWork(ear)
                retire(ear, bad)
                continue
            }
            if (silence == null) silence = ear to transcript
            if (!heard.voiced) break
        }
        return silence?.second ?: throw failure ?: NoModelException("Δεν έχει οριστεί μοντέλο ακοής.")
    }

    /** Its trial, if that shows that it does not work. */
    private suspend fun failed(ear: ModelFile, before: Boolean): Trial? = trial(ear, before)?.takeIf { it.failed(ear.sharp) }

    private fun doesNotWork(ear: ModelFile) =
        Complaint("Το ${Recommended.title(ear)} δεν δουλεύει σε αυτό το κινητό. Στο Εργαστήριον γράφω από κάτω του τι πήγε στραβά, και εκεί θα βρεις άλλο μοντέλο ακοής.")
}

/**
 * Those that listen together: the hearing model in use and the ones that somebody has chosen to listen along with it,
 * the [council], as long as they may work here and know the language that is [spoken]. Nobody when none was chosen.
 */
internal fun together(ears: List<ModelFile>, notes: Map<String, EarNote>, council: Set<String>, spoken: String): List<ModelFile> {
    if (ears.none { it.name in council && !it.active }) return emptyList()
    return capable(ears, notes).filter { (it.active || it.name in council) && (!it.sharp || spoken in Recommended.SHARP_LANGUAGES) }
}

/**
 * Those among some hearing models that may work on this phone, as far as it has found out: none whose trial has
 * failed, and none that is at least as large as one that was too much for the memory. A trial of its own that it
 * has passed says more about a model than the size of its file.
 */
internal fun capable(ears: List<ModelFile>, notes: Map<String, EarNote>): List<ModelFile> {
    val trials = ears.associateWith { notes[it.name]?.trial }
    val tooMuch = ears.filter { trials[it]?.end == Trial.End.Fatal }.minOfOrNull { it.sizeBytes } ?: Long.MAX_VALUE
    return ears.filter { ear -> trials[ear]?.let { !it.failed(ear.sharp) } ?: (ear.sizeBytes < tooMuch) }
}

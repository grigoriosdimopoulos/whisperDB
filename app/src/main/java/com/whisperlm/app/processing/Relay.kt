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
 * @property listen lets a model write the recording down; `after` is the one before it that gave nothing
 * @property trial what a model made of the recording with the known words, now or an earlier time; null when nobody
 *   can tell, or when nobody needs to ask: `before` it listens, what it has written here speaks for it
 * @property retire this model does not work here
 */
internal class Relay(
    private val listen: suspend (ear: ModelFile, after: ModelFile?) -> Transcript,
    private val trial: suspend (ear: ModelFile, before: Boolean) -> Trial?,
    private val retire: suspend (ear: ModelFile, trial: Trial) -> Unit,
) {
    /** @param ears in the order in which they are asked */
    suspend fun run(ears: List<ModelFile>): Transcript {
        // What the first one said that works and found no words, and what went wrong first.
        var silence: Pair<ModelFile, Transcript>? = null
        var failure: Exception? = null
        for ((i, ear) in ears.withIndex()) {
            val transcript = try {
                // One that has brought the app down is asked all the same when there is no other: whoever counts the deaths puts an end to that.
                val unfit = failed(ear, before = true)?.takeIf { it.end != Trial.End.Fatal || ears.size > 1 }
                if (unfit != null) {
                    if (failure == null) failure = doesNotWork(ear)
                    retire(ear, unfit)
                    continue
                }
                listen(ear, ears.getOrNull(i - 1))
            } catch (e: CancellationException) {
                throw e
            } catch (e: NoModelException) {
                // Somebody has just deleted it. That of a stand-in changes nothing for the others.
                if (i == 0) throw e
                continue
            } catch (e: DeadModelException) {
                if (failure == null) failure = e
                retire(ear, Trial(end = if (e.unreadable) Trial.End.Unreadable else Trial.End.Broken))
                continue
            } catch (e: Exception) {
                if (failure == null) failure = e
                failed(ear, before = false)?.let { retire(ear, it) }
                continue
            }
            if (transcript.segments.isNotEmpty()) {
                val first = silence?.first ?: return transcript
                return transcript.copy(heard = transcript.heard?.copy(inVain = Recommended.rank(first)))
            }
            val heard = transcript.heard
            // Without any sound, there is nothing to find out about the model either.
            if (heard == null || heard.mute) return silence?.second ?: transcript
            val bad = failed(ear, before = false)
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

    /** Its trial, if that shows that it does not work. A small Whisper knows too little Greek for the trial to show anything. */
    private suspend fun failed(ear: ModelFile, before: Boolean): Trial? = if (ear.sharp) trial(ear, before)?.takeIf { it.failed(sharp = true) } else null

    private fun doesNotWork(ear: ModelFile) =
        Complaint("Το ${Recommended.title(ear)} δεν δουλεύει σε αυτό το κινητό. Στο Εργαστήριον γράφω από κάτω του τι πήγε στραβά, και εκεί θα βρεις άλλο μοντέλο ακοής.")
}

/**
 * Those among some hearing models that may work on this phone, as far as it has found out: none whose trial has
 * failed, and none that is at least as large as one that was too much for the memory.
 */
internal fun capable(ears: List<ModelFile>, notes: Map<String, EarNote>): List<ModelFile> {
    val trials = ears.associateWith { notes[it.name]?.trial }
    val tooMuch = ears.filter { trials[it]?.end == Trial.End.Fatal }.minOfOrNull { it.sizeBytes } ?: Long.MAX_VALUE
    return ears.filter { it.sizeBytes < tooMuch && trials[it]?.failed(it.sharp) != true }
}

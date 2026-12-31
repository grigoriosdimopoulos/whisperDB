package com.whisperlm.app.core.settings

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.whisperlm.app.domain.Heard
import com.whisperlm.app.domain.Trial
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * What this phone has found out about a hearing model.
 *
 * @param pace seconds of work for a minute of what it was given to listen to, over all its hearings that count
 * @param trial what it made of the recording that comes with the app, the last time it was tried
 * @param details the phone, the file, and what has happened with it, for whoever is to find out why it does not work
 */
data class EarNote(val pace: Int? = null, val trial: Trial? = null, val details: String? = null) {
    /** What has happened with it, one line for each time, the latest at the end. */
    val log: List<String> get() = details.orEmpty().lines().filter { it.startsWith(FINE) || it.startsWith(WRONG) }

    /** Whether something has gone wrong that is worth telling whoever makes the app. */
    val troubled: Boolean get() = log.any { it.startsWith(WRONG) }

    companion object {
        /** What a line of the [log] begins with. */
        const val FINE = "· "
        const val WRONG = "✗ "
    }
}

/**
 * How fast and how well each hearing model has worked on this phone, by the name of its file: what somebody
 * looks at who compares two of them. A conversation remembers only the model that heard it last, so this is
 * kept apart from the conversations, and where nothing is carried over to a new phone: there these would be
 * the notes of another one.
 */
@Singleton
class EarNotes @Inject constructor(@ApplicationContext context: Context) {
    private val store = PreferenceDataStoreFactory.create(corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }) {
        File(context.noBackupFilesDir, "ears.preferences_pb")
    }

    val all: Flow<Map<String, EarNote>> = store.data.map { saved ->
        saved.asMap().keys.map { it.name.removePrefix(TRIAL).removePrefix(DETAILS) }.distinct()
            .associateWith { EarNote(pace(saved, it), Trial.decode(saved[trial(it)].orEmpty()), saved[details(it)]) }
    }.distinctUntilChanged()

    suspend fun of(model: String): EarNote = all.first()[model] ?: EarNote()

    /**
     * Adds what one hearing has measured. It counts when its time can be trusted; when the model was given at least a
     * quarter of the recording, because the first look goes over all of it and its time is in there; and when it
     * went through the recording once: of a second pass only the time is known, not how much was given the first time.
     */
    suspend fun heard(model: String, heard: Heard?) {
        if (model.isEmpty() || heard == null || heard.wordsMs <= 0 || heard.twice) return
        if (heard.listenedMs < ENOUGH || heard.listenedMs * 4 < heard.totalMs) return
        store.edit { saved ->
            val (work, sound) = sums(saved[stringPreferencesKey(model)]) ?: (0L to 0L)
            saved[stringPreferencesKey(model)] = "${work + heard.wordsMs} ${sound + heard.listenedMs}"
        }
    }

    /** @param trial null leaves what is noted about its trial as it is */
    suspend fun tried(model: String, trial: Trial?, details: String? = null) {
        store.edit {
            if (trial != null) it[trial(model)] = trial.encoded()
            if (details == null) it.remove(details(model)) else it[details(model)] = details
        }
    }

    /** The file is gone, and one that comes later under its name may be another model. Or it has just come, and then a [pace] may still hold. */
    suspend fun forget(model: String, pace: Boolean = true) {
        store.edit {
            it.remove(trial(model))
            it.remove(details(model))
            if (pace) it.remove(stringPreferencesKey(model))
        }
    }

    private fun pace(saved: Preferences, model: String): Int? =
        sums(saved[stringPreferencesKey(model)])?.let { (work, sound) -> (work * 60.0 / sound).roundToInt().coerceAtLeast(1) }

    private fun sums(value: String?): Pair<Long, Long>? {
        val numbers = value?.split(' ')?.map { it.toLongOrNull() ?: return null } ?: return null
        return if (numbers.size == 2 && numbers[0] > 0 && numbers[1] > 0) numbers[0] to numbers[1] else null
    }

    private fun trial(model: String) = stringPreferencesKey(TRIAL + model)

    private fun details(model: String) = stringPreferencesKey(DETAILS + model)

    private companion object {
        const val ENOUGH = 10_000L

        /** In front of the name of a model, for its trial and for the details of that. No file in the app has them in its name. */
        const val TRIAL = "?"
        const val DETAILS = "!"
    }
}

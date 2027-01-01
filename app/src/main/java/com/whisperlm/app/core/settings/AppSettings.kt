package com.whisperlm.app.core.settings

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** How much life there is behind the screens. */
enum class BrainQuality { Full, Calm, Off }

enum class GpuMode {
    /** Use the graphics processor when a test on this phone showed that it is faster and correct. */
    Auto,
    Never,
}

data class Settings(
    val onboarded: Boolean = false,
    /** Spoken language: "" = recognise it, otherwise "el", "en", ... */
    val language: String = "",
    val whisperModel: String? = null,
    /** The hearing model that the one in use only stands in for: the app has taken it out of use because it did not work here, and nobody has chosen one since. */
    val displaced: String? = null,
    val chatModel: String? = null,
    val brain: BrainQuality = BrainQuality.Full,
    val haptics: Boolean = true,
    val gpu: GpuMode = GpuMode.Auto,
    /** Does not want to be told that there is a better hearing model. */
    val contentEar: Boolean = false,
    /** The files of the hearing models that listen along with the one in use, to settle what it is not sure of. */
    val council: Set<String> = emptySet(),
    /** Whether the brain has a say in that as well; null for whoever has not decided. */
    val judge: Boolean? = null,
    /** The files of the chat models that think about a question along with the one in use. */
    val minds: Set<String> = emptySet(),
) {
    /** Whoever lets another model listen along with the one in use wants to hear the brain, too. */
    val judges: Boolean get() = judge ?: council.any { it != whisperModel }
}

@Singleton
class AppSettings @Inject constructor(@ApplicationContext private val context: Context) {

    val settings: Flow<Settings> = context.store.data.map(::read).distinctUntilChanged()

    suspend fun current(): Settings = settings.first()

    suspend fun setOnboarded(value: Boolean) = write { it[ONBOARDED] = value }
    suspend fun setLanguage(value: String) = write { it[LANGUAGE] = value }
    suspend fun setBrain(value: BrainQuality) = write { it[BRAIN] = value.name }
    suspend fun setHaptics(value: Boolean) = write { it[HAPTICS] = value }
    suspend fun setGpu(value: GpuMode) = write { it[GPU] = value.name }
    suspend fun setContentEar(value: Boolean) = write { it[CONTENT_EAR] = value }
    suspend fun setCouncil(name: String, listens: Boolean) = write { it[COUNCIL] = it[COUNCIL].orEmpty().let { all -> if (listens) all + name else all - name } }
    suspend fun setJudge(value: Boolean) = write { it[JUDGE] = value }
    /** @param displaced see [Settings.displaced]; null when somebody has chosen it, or its place was empty */
    suspend fun setWhisperModel(name: String?, displaced: String? = null) = write {
        if (name == null) it.remove(WHISPER) else it[WHISPER] = name
        if (displaced == null) it.remove(DISPLACED) else it[DISPLACED] = displaced
    }
    /** When one that has been thinking along comes into use, the one before it takes its place: the same ones go on thinking together. */
    suspend fun setChatModel(name: String?) = write {
        val along = it[MINDS].orEmpty()
        if (name != null && name in along) it[MINDS] = along - name + listOfNotNull(it[CHAT])
        if (name == null) it.remove(CHAT) else it[CHAT] = name
    }
    suspend fun setMind(name: String, thinksAlong: Boolean) = write { it[MINDS] = it[MINDS].orEmpty().let { all -> if (thinksAlong) all + name else all - name } }

    /** Results of the speed test, one line per model. */
    suspend fun tuning(model: String): String? = context.store.data.first()[stringPreferencesKey("tuning:$model")]
    fun observeTuning(model: String): Flow<String?> =
        context.store.data.map { it[stringPreferencesKey("tuning:$model")] }.distinctUntilChanged()

    /** Those of all models, by the names of their files. */
    val tunings: Flow<Map<String, String>> = context.store.data.map { all ->
        all.asMap().entries.filter { it.key.name.startsWith("tuning:") }.associate { it.key.name.removePrefix("tuning:") to it.value.toString() }
    }.distinctUntilChanged()

    suspend fun setTuning(model: String, value: String?) = write {
        val key = stringPreferencesKey("tuning:$model")
        if (value == null) it.remove(key) else it[key] = value
    }

    /** Whether a model has been too much for this phone, and is used in the way that needs less memory. */
    suspend fun spares(model: String): Boolean = context.store.data.first()[booleanPreferencesKey("spares:$model")] ?: false
    suspend fun setSpares(model: String, value: Boolean) = write {
        val key = booleanPreferencesKey("spares:$model")
        if (value) it[key] = true else it.remove(key)
    }

    /** The minds whose file was damaged on its way to the phone: how many of its pieces are wrong, and how many it has, by the name of the file. */
    val hurts: Flow<Map<String, Pair<Int, Int>>> = context.store.data.map { all ->
        all.asMap().entries.filter { it.key.name.startsWith("hurt:") }.mapNotNull { (key, value) ->
            val numbers = value.toString().split('/').mapNotNull { it.toIntOrNull() }
            if (numbers.size == 2) key.name.removePrefix("hurt:") to (numbers[0] to numbers[1]) else null
        }.toMap()
    }.distinctUntilChanged()

    suspend fun setHurt(model: String, hurt: Int, pieces: Int) = write {
        val key = stringPreferencesKey("hurt:$model")
        if (hurt == 0) it.remove(key) else it[key] = "$hurt/$pieces"
    }

    /** The model that was on the graphics processor when this was written last, or null. */
    suspend fun gpuInUse(): String? = context.store.data.first()[GPU_IN_USE]
    suspend fun setGpuInUse(model: String?) = write { if (model == null) it.remove(GPU_IN_USE) else it[GPU_IN_USE] = model }

    private fun read(p: Preferences) = Settings(
        onboarded = p[ONBOARDED] ?: false,
        language = p[LANGUAGE] ?: defaultLanguage(),
        whisperModel = p[WHISPER],
        displaced = p[DISPLACED],
        chatModel = p[CHAT],
        brain = p[BRAIN]?.let { name -> BrainQuality.entries.find { it.name == name } } ?: BrainQuality.Full,
        haptics = p[HAPTICS] ?: true,
        gpu = p[GPU]?.let { name -> GpuMode.entries.find { it.name == name } } ?: GpuMode.Auto,
        contentEar = p[CONTENT_EAR] ?: false,
        council = p[COUNCIL].orEmpty(),
        judge = p[JUDGE],
        minds = p[MINDS].orEmpty(),
    )

    private suspend fun write(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.store.edit { block(it) }
    }

    /** Greek if the phone speaks Greek; otherwise let the model listen and decide. */
    private fun defaultLanguage(): String = if (Locale.getDefault().language == "el") "el" else ""

    private companion object {
        val ONBOARDED = booleanPreferencesKey("onboarded")
        val LANGUAGE = stringPreferencesKey("language")
        val WHISPER = stringPreferencesKey("whisper_model")
        val DISPLACED = stringPreferencesKey("displaced_model")
        val CHAT = stringPreferencesKey("chat_model")
        val BRAIN = stringPreferencesKey("brain")
        val HAPTICS = booleanPreferencesKey("haptics")
        val GPU = stringPreferencesKey("gpu")
        val GPU_IN_USE = stringPreferencesKey("gpu_in_use")
        val CONTENT_EAR = booleanPreferencesKey("content_ear")
        val COUNCIL = stringSetPreferencesKey("council")
        val JUDGE = booleanPreferencesKey("judge")
        val MINDS = stringSetPreferencesKey("minds")
    }
}

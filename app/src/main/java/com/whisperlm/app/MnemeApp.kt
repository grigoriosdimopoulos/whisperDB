package com.whisperlm.app

import android.app.Application
import android.os.Build
import com.whisperlm.app.core.Notifications
import com.whisperlm.app.core.di.AppScope
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.memory.Mnemosyne
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.models.ModelImporter
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.processing.Processor
import com.whisperlm.app.processing.Tryout
import com.whisperlm.app.ui.SEE_WORKSHOP
import com.whisperlm.app.ui.navigation.Places
import com.whisperlm.app.ui.navigation.Tab
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@HiltAndroidApp
class MnemeApp : Application() {
    // Lazy, because the test of the graphics processor runs in a process of its own and needs none of this.
    @Inject @AppScope lateinit var scope: Lazy<CoroutineScope>
    @Inject lateinit var models: Lazy<ModelStore>
    @Inject lateinit var dialogues: Lazy<DialogueRepository>
    @Inject lateinit var processor: Lazy<Processor>
    @Inject lateinit var mnemosyne: Lazy<Mnemosyne>
    @Inject lateinit var llm: Lazy<LlmEngine>
    @Inject lateinit var importer: Lazy<ModelImporter>
    @Inject lateinit var tryout: Lazy<Tryout>
    @Inject lateinit var notifications: Lazy<Notifications>

    private val isMain: Boolean by lazy { if (Build.VERSION.SDK_INT >= 28) getProcessName() == packageName else !File("/proc/self/cmdline").readText().contains(":gpu") }

    override fun onCreate() {
        val started = System.currentTimeMillis()
        super.onCreate()
        if (!isMain) return
        scope.get().launch {
            models.get().cleanUp(before = started)
            importer.get().takeUp()
            dialogues.get().rescueLostRecordings(before = started)
            processor.get().start()
        }
        // A new model is tried at once: then the person sees that it works. A new mind is also measured before the first question.
        scope.get().launch {
            importer.get().arrived.collect { model ->
                // Each of them may take its time, and what arrives after it does not wait with it.
                launch {
                    when (model.kind) {
                        // Somebody may have chosen another one in the meantime, and that one is being opened already.
                        ModelKind.Chat -> if (models.get().active(ModelKind.Chat) == model.file) llm.get().open(model.file)
                        ModelKind.Speech -> tryout.get().welcome(model)
                    }
                }
            }
        }
        scope.get().launch { tryout.get().secondChances() }
        // Gigabytes take a while. Whoever has left the app meanwhile hears how it ended.
        scope.get().launch {
            importer.get().state.collect { news -> if (news != null && news.brief.isNotEmpty()) notifications.get().model(news.brief, SEE_WORKSHOP, Places.WORKSHOP, missed = true) }
        }
        scope.get().launch {
            llm.get().opened.collect { notifications.get().model(it.inWords(), if (it.fine) "Ρώτα το κάτι." else SEE_WORKSHOP, if (it.fine) Tab.Oracle.route else Places.WORKSHOP) }
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Nobody is looking and nothing is being answered: give the gigabytes back.
        if (level >= TRIM_MEMORY_BACKGROUND && isMain && mnemosyne.get().thinking.value == null) scope.get().launch { llm.get().sleep() }
    }
}

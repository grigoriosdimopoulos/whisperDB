package com.whisperlm.app

import android.app.Application
import android.os.Build
import com.whisperlm.app.core.di.AppScope
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.memory.Mnemosyne
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.models.ModelImporter
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.processing.Processor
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

    private val isMain: Boolean by lazy { if (Build.VERSION.SDK_INT >= 28) getProcessName() == packageName else !File("/proc/self/cmdline").readText().contains(":gpu") }

    override fun onCreate() {
        val started = System.currentTimeMillis()
        super.onCreate()
        if (!isMain) return
        scope.get().launch {
            models.get().cleanUp()
            dialogues.get().rescueLostRecordings(before = started)
            processor.get().start()
        }
        // A new mind is woken up at once: then the person sees that it works, and the phone is measured before the first question.
        scope.get().launch {
            importer.get().arrived.collect { model ->
                if (model.kind == ModelKind.Chat && llm.get().reload()) llm.get().testGpu()
            }
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Nobody is looking and nothing is being answered: give the gigabytes back.
        if (level >= TRIM_MEMORY_BACKGROUND && isMain && mnemosyne.get().thinking.value == null) scope.get().launch { llm.get().sleep() }
    }
}

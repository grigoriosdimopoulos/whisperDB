package com.whisperlm.app.core

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What has happened to the models on this phone, step by step: for whoever is to find out why one of them does not come in
 * or does not open on a phone that they do not have. It stays here until somebody copies it in the workshop. Nothing of any
 * conversation is in it, only files of models and how far each of them has come.
 */
@Singleton
class Journal @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.noBackupFilesDir, "journal")

    @Synchronized
    fun note(what: String) {
        // Whatever goes wrong here must not stand in the way of what it tells about.
        runCatching {
            val time = SimpleDateFormat("dd/MM HH:mm:ss", Locale.ROOT).format(Date())
            file.writeText((lines() + "$time ${what.replace('\n', ' ')}").takeLast(LINES).joinToString("\n"))
        }
    }

    @Synchronized
    fun lines(): List<String> = runCatching { file.readLines() }.getOrDefault(emptyList())

    private companion object {
        const val LINES = 80
    }
}

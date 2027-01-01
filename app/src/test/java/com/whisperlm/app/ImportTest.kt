package com.whisperlm.app

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.Journal
import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelImport
import com.whisperlm.app.ml.models.ModelImporter
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.processing.KeepAlive
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Whoever chooses a file hears what became of it: always, and also when nothing did. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ImportTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val store = ModelStore(context, AppFiles(context), AppSettings(context), EarNotes(context))
    private val keepAlive = KeepAlive(context, Wakefulness(context))
    private val journal = Journal(context)
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val note = File(context.noBackupFilesDir, "bringing")

    @After fun stop() = scope.cancel()

    /** Every start of the app has a new one. */
    private fun importer() = ModelImporter(context, store, keepAlive, CrashGuard(context), journal, scope)

    /** The first bytes of a mind, and [length] of them in all. */
    private fun mind(length: Int = 256): ByteArray = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN).put("GGUF".toByteArray()).putInt(3).putLong(100).putLong(1)
        .apply { for (text in listOf("general.architecture", "llama")) { putLong(text.length.toLong()).put(text.toByteArray()); if (text != "llama") putInt(8) } }.array()

    private fun file(name: String, length: Int = 256): Uri = Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(mind(length)) })

    /** A mind whose copy into the app does not end before somebody says so. The first look, which tells what kind of file it is, is free. */
    private fun slowly(name: String, until: CountDownLatch, looks: Int = 1): Uri {
        val uri = Uri.parse("content://chosen.test/$name")
        var opened = 0
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            val copy = opened++ >= looks
            object : ByteArrayInputStream(mind()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (copy) until.await()
                    return super.read(b, off, len)
                }
            }
        }
        return uri
    }

    private suspend fun ModelImporter.until(what: (ModelImport?) -> Boolean) = withTimeout(20_000) { state.first(what) }
    private suspend fun names() = store.models.first().map { it.name }
    private suspend fun inUse() = store.active(ModelKind.Chat)?.name

    @Test fun whoeverComesBackWithoutAFileIsToldSoEveryTime() = runBlocking {
        val importer = importer()
        assertNull(importer.state.value)
        importer.add(emptyList())
        val told = importer.state.value!!
        assertTrue(told.error!!, told.error!!.startsWith("Δεν μου ήρθε κανένα αρχείο.") && "«Επιλογή»" in told.error!!)
        assertTrue(told.again && !told.copying)
        // The same once more is news once more, or the screen would stand still.
        importer.add(emptyList())
        assertNotEquals(told, importer.state.value)
        assertEquals(told.error, importer.state.value?.error)
        importer.dismiss()
        assertNull(importer.state.value)

        // A copy that is under way has nothing to do with it.
        val copied = CountDownLatch(1)
        importer.add(listOf(slowly("a.gguf", copied)))
        importer.until { it?.name == "a" }
        importer.add(emptyList())
        assertTrue(importer.state.value!!.copying)
        copied.countDown()
        assertTrue(importer.until { it?.copying == false }!!.arrived)
        assertEquals("a.gguf", inUse())
    }

    @Test fun ofSeveralMindsOnlyTheOneInUseIsOpened() = runBlocking {
        val importer = importer()
        val arrived = CopyOnWriteArrayList<ModelFile>()
        scope.launch(Dispatchers.Unconfined) { importer.arrived.collect { arrived += it } }
        importer.add(listOf(file("a.gguf"), file("b.gguf"), file("c.gguf")))
        val end = importer.until { it?.copying == false }!!
        assertEquals(listOf(true, "c.gguf", null), listOf(end.arrived, end.model?.name, end.error))
        withTimeout(5_000) { while (arrived.isEmpty()) delay(20) }
        delay(200)
        assertEquals(listOf("c.gguf" to true), arrived.map { it.name to it.active })
        assertEquals(listOf("a.gguf", "b.gguf", "c.gguf"), names())
        assertFalse("Nothing is left to do after the next start", note.exists())
        assertEquals(listOf(false, false), listOf(keepAlive.busy.value, keepAlive.lasting.value))
    }

    @Test fun whatSomebodyChoosesMeanwhileStays() = runBlocking {
        val importer = importer()
        for (name in listOf("old.gguf", "older.gguf")) store.add(file(name), null) {}
        val copied = CountDownLatch(1)
        importer.add(listOf(slowly("new.gguf", copied), file("newer.gguf")))
        importer.until { it?.name == "new" }
        assertTrue("It goes on when somebody leaves the app, and it keeps nobody from anything", keepAlive.lasting.value && !keepAlive.busy.value)
        store.choose(store.models.first().first { it.name == "old.gguf" })
        copied.countDown()
        val end = importer.until { it?.copying == false }!!
        assertEquals("old.gguf" to false, inUse() to end.model?.active)
        assertEquals(listOf("new.gguf", "newer.gguf", "old.gguf", "older.gguf"), names())
        // Whoever brings one afterwards wants to use it.
        importer.add(listOf(file("last.gguf")))
        importer.until { it?.model?.name == "last.gguf" }
        assertEquals("last.gguf", inUse())
    }

    @Test fun moreFilesCanBeChosenWhileOneIsOnItsWay() = runBlocking {
        val importer = importer()
        val copied = CountDownLatch(1)
        val first = slowly("a.gguf", copied)
        importer.add(listOf(first))
        assertEquals(1, importer.until { it?.name == "a" }!!.of)
        // The same one again does not come twice.
        importer.add(listOf(first, file("b.gguf")))
        copied.countDown()
        assertEquals("b.gguf", importer.until { it?.copying == false }!!.model?.name)
        assertEquals(listOf("a.gguf", "b.gguf"), names())
    }

    @Test fun whoeverStopsACopyCanBeginAnother() = runBlocking {
        val importer = importer()
        // Before it has begun, and in the middle of it.
        for (late in listOf(false, true)) {
            val never = CountDownLatch(1)
            importer.add(listOf(slowly("a$late.gguf", never), file("b.gguf")))
            if (late) importer.until { it?.name == "atrue" }
            importer.cancel()
            never.countDown()
            importer.until { it == null }
            assertEquals(emptyList<String>(), names())
        }
        importer.add(listOf(file("c.gguf")))
        assertEquals("c.gguf", importer.until { it?.arrived == true }!!.model?.name)
        withTimeout(5_000) { while (note.exists()) delay(20) }
    }

    /** What is on the disk when Android takes the app away in the middle of a copy, which [copied] has held up until then. */
    private suspend fun diedCopying(uri: Uri, copied: CountDownLatch) {
        importer().add(listOf(uri))
        withTimeout(5_000) { while (!note.exists()) delay(20) }
        val left = note.readText()
        scope.cancel()
        copied.countDown()
        withTimeout(5_000) { while (note.exists()) delay(20) }
        note.writeText(left)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @Test fun aCopyThatWasCutShortGoesOnAtTheNextStart() = runBlocking {
        val copied = CountDownLatch(1)
        val uri = slowly("large.gguf", copied)
        diedCopying(uri, copied)
        assertEquals(emptyList<String>(), names())
        val next = importer()
        store.cleanUp(before = System.currentTimeMillis())
        next.takeUp()
        assertEquals("large.gguf", next.until { it?.copying == false }!!.model?.name)
        assertEquals("large.gguf", inUse())
        withTimeout(5_000) { while (note.exists()) delay(20) }
        // The start after that has nothing to take up, and nothing to tell.
        importer().run {
            takeUp()
            assertNull(state.value)
        }
        assertTrue(journal.lines().joinToString(), journal.lines().any { "Η αντιγραφή κόπηκε" in it } && journal.lines().last().contains("Ήρθε"))
    }

    @Test fun aCopyThatCannotGoOnIsNotForgottenInSilence() = runBlocking {
        // The one who keeps the file does not let the app read it any more.
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.parse("content://gone.test/large.gguf")) { throw SecurityException("Permission Denial") }
        note.writeText("0\ncontent://gone.test/large.gguf")
        val importer = importer()
        importer.takeUp()
        assertTrue(importer.state.value!!.error!!.startsWith("Η αντιγραφή κόπηκε στη μέση"))
        assertTrue(importer.state.value!!.again)
        assertFalse(note.exists())

        // Or the app has come to its end every time: then it may be this file that brings it there.
        note.writeText("3\n${file("large.gguf")}")
        val last = importer()
        last.takeUp()
        assertTrue(last.state.value!!.error!!.startsWith("Η αντιγραφή κόπηκε στη μέση"))
        assertEquals(emptyList<String>(), names())
    }

    /** Files of any size that take no room. */
    class Huge : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(uri.lastPathSegment!!, SIZE)) }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(File(context!!.cacheDir, "head"), ParcelFileDescriptor.MODE_READ_ONLY)
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    @Test fun whatDoesNotFitIsSaidWithItsNameAndItsSize() = runBlocking {
        Robolectric.buildContentProvider(Huge::class.java).create(ProviderInfo().apply { authority = "huge.test"; packageName = context.packageName })
        File(context.cacheDir, "head").writeBytes(mind(9_000))
        val importer = importer()
        val huge = Uri.parse("content://huge.test/huge.gguf")
        importer.add(listOf(huge))
        val end = importer.until { it?.copying == false }!!
        assertTrue(end.error!!, end.error!!.startsWith("Δεν χωράει: το huge θέλει 1099,7 GB ελεύθερα, και στο κινητό υπάρχουν ") && end.again)

        // The same file is in the app already: then it comes into use, and nothing has to fit.
        store.add(file("small.gguf"), null) {}
        val here = File(AppFiles(context).models, "chat/huge.gguf")
        RandomAccessFile(here, "rw").use {
            it.write(mind(9_000))
            it.setLength(SIZE)
        }
        assertEquals("small.gguf", inUse())
        importer.add(listOf(huge))
        assertEquals("huge.gguf", importer.until { it?.arrived == true }!!.model?.name)
        assertEquals("huge.gguf", inUse())
        here.delete()
        Unit
    }

    /** A browser calls a model what it calls every file that it does not know. */
    @Test fun aTouchOnTheDownloadedFileLeadsIntoTheApp() {
        val packages = context.packageManager
        fun takes(intent: Intent) = packages.queryIntentActivities(intent.setPackage(context.packageName), 0).any { it.activityInfo.name == "com.whisperlm.app.MainActivity" }
        val file = Uri.parse("content://downloads/all_downloads/17")
        for (type in listOf("application/octet-stream", "binary/octet-stream", "audio/wav")) {
            assertTrue(type, takes(Intent(Intent.ACTION_SEND).setType(type)))
            assertTrue(type, takes(Intent(Intent.ACTION_SEND_MULTIPLE).setType(type)))
        }
        assertTrue(takes(Intent(Intent.ACTION_VIEW).setDataAndType(file, "application/octet-stream")))
        assertTrue("Some list of files says only that it does not know", takes(Intent(Intent.ACTION_VIEW).setDataAndType(file, "*/*")))
        assertFalse(takes(Intent(Intent.ACTION_VIEW).setDataAndType(file, "application/pdf")))
    }

    private companion object {
        const val SIZE = 1_099_511_627_776L
    }
}

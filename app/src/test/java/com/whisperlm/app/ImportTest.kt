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

    /** A mind whose copy into the app does not end before somebody says so. Its beginning, which tells what kind of file it is, comes at once. */
    private fun slowly(name: String, until: CountDownLatch): Uri {
        val uri = Uri.parse("content://chosen.test/$name")
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            object : ByteArrayInputStream(mind(20_000)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos >= 8_192) until.await()
                    return super.read(b, off, len)
                }
            }
        }
        return uri
    }

    /** A file that is no mind and nothing else that the app can use. */
    private fun letter(name: String): Uri = Uri.fromFile(File(context.cacheDir, name).apply { writeText("Αγαπητή μου".repeat(50)) })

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

        // A copy that is under way goes on, and still they hear that nothing has come to it.
        val copied = CountDownLatch(1)
        assertNull("The card says it", importer.add(listOf(slowly("a.gguf", copied))))
        importer.until { it?.name == "a" }
        assertTrue(importer.add(emptyList())!!.startsWith("Δεν μου ήρθε άλλο αρχείο."))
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
        assertEquals("All that have come are named", listOf("a", "b", "c"), end.names)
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
        val alone = importer.until { it?.name == "a" }!!
        assertEquals(1, alone.of)
        // The same one again does not come twice. But whoever hands it over looks for an answer.
        importer.add(listOf(first))
        assertEquals(listOf(1, alone.call + 1), importer.state.value!!.run { listOf(of, call) })
        importer.add(listOf(first, file("b.gguf")))
        assertEquals(listOf(2, alone.call + 2), importer.state.value!!.run { listOf(of, call) })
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

    @Test fun everyFileThatDidNotComeIsNamed() = runBlocking {
        val importer = importer()
        importer.add(listOf(letter("letter.gguf")))
        val one = importer.until { it?.copying == false }!!
        assertTrue(one.error!!, one.error!!.startsWith("Αυτό το αρχείο δεν είναι μοντέλο") && one.again)
        assertEquals("Το letter δεν ήρθε όπως έπρεπε", one.brief)

        val shut = Uri.parse("content://shut.test/7")
        shadowOf(context.contentResolver).registerInputStreamSupplier(shut) { throw SecurityException("Permission Denial") }
        importer.add(listOf(letter("letter.gguf"), file("a.gguf"), shut, letter("photo.gguf"), file("b.gguf")))
        val some = importer.until { it?.copying == false && it.round > one.round }!!
        val told = some.error!!.split("\n\n")
        assertEquals("Αντιγράφηκαν: a, b.", told[0])
        assertTrue(told.joinToString(), told[1].startsWith("letter: Αυτό το αρχείο δεν είναι μοντέλο") && told[2].startsWith("Αρχείο 3: Το αρχείο δεν ") && told[3].startsWith("photo: Αυτό"))
        assertEquals(4, told.size)
        assertEquals(listOf(false, true, "Δεν ήρθαν όλα τα αρχεία όπως έπρεπε"), listOf(some.arrived, some.again, some.brief))
        assertEquals("b.gguf", inUse())
    }

    /** What another app hands over can be opened only as long as nobody has left the page that it came to. */
    @Test fun whatIsOnlyLentIsOpenedAtOnce() = runBlocking {
        val importer = importer()
        val copied = CountDownLatch(1)
        val opened = CountDownLatch(1)
        var left = false
        var closed = 0
        fun lent(name: String) = Uri.parse("content://lent.test/$name").also { uri ->
            shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
                if (left) throw SecurityException("Permission Denial")
                object : ByteArrayInputStream(mind()) {
                    override fun close() {
                        closed++
                    }
                }.also { if (name == "c.gguf") opened.countDown() }
            }
        }
        importer.add(listOf(slowly("a.gguf", copied)), lent = true)
        importer.until { it?.name == "a" }
        importer.add(listOf(lent("b.gguf"), lent("c.gguf")), lent = true)
        withTimeout(5_000) { while (opened.count > 0) delay(20) }
        delay(200)
        left = true
        copied.countDown()
        val end = importer.until { it?.copying == false }!!
        assertEquals(null to listOf("a", "b", "c"), end.error to end.names)
        assertEquals("Read once, and closed", 2, closed.coerceAtMost(2))

        // Whoever does not want them any more leaves none of them open.
        left = false
        closed = 0
        val never = CountDownLatch(1)
        importer.add(listOf(slowly("d.gguf", never), lent("e.gguf")), lent = true)
        importer.until { it?.name == "d" }
        importer.cancel()
        never.countDown()
        importer.until { it == null }
        withTimeout(5_000) { while (closed == 0) delay(20) }
        assertEquals(listOf("a.gguf", "b.gguf", "c.gguf"), names())
    }

    @Test fun whatWentWrongIsToldUntilSomebodyHasReadIt() = runBlocking {
        val unread = File(context.noBackupFilesDir, "not-brought")
        val first = importer()
        first.add(listOf(letter("letter.gguf"), letter("photo.gguf")))
        val end = first.until { it?.copying == false }!!
        withTimeout(5_000) { while (!unread.exists()) delay(20) }
        // The app is gone before anybody looks.
        val next = importer()
        next.takeUp()
        assertEquals(listOf(end.error, true, end.brief, false), next.state.value!!.run { listOf(error, again, brief, copying) })
        // Once it has been on the screen for somebody to read, it stays there, and nobody is told of it anywhere else.
        next.read()
        assertEquals(listOf(end.error, true, "", false), next.state.value!!.run { listOf(error, again, brief, copying) })
        next.dismiss()
        assertNull(next.state.value)
        withTimeout(5_000) { while (unread.exists()) delay(20) }
        importer().run {
            takeUp()
            assertNull(state.value)
        }
        // What came well is nothing to come back to, and it ends what was told before.
        val last = importer()
        last.add(listOf(letter("letter.gguf")))
        last.until { it?.error != null }
        last.add(listOf(file("a.gguf")))
        last.until { it?.arrived == true }
        assertFalse(unread.exists())
    }

    /** What is on the disk when Android takes the app away in the middle of a copy, which [copied] has held up until then. */
    private suspend fun diedCopying(uri: Uri, copied: CountDownLatch) {
        val importer = importer()
        importer.add(listOf(uri))
        importer.until { it?.name?.isNotEmpty() == true }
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

        // Another one that was waiting with it comes, and that does not make it forgotten.
        note.writeText("0\ncontent://gone.test/large.gguf\n${file("small.gguf")}")
        val some = importer()
        some.takeUp()
        val end = some.until { it?.copying == false }!!
        assertEquals("Αντιγράφηκε: small.\n\nΈνα αρχείο που είχες διαλέξει δεν διαβάζεται πια, γιατί στο μεταξύ έκλεισε η εφαρμογή. Διάλεξέ το ξανά.", end.error)
        store.delete(store.models.first().single())

        // Or the app has come to its end every time: then it may be this file that brings it there.
        note.writeText("3\n${file("large.gguf")}")
        val last = importer()
        last.takeUp()
        assertTrue(last.state.value!!.error!!.startsWith("Η αντιγραφή κόπηκε στη μέση"))
        assertEquals(emptyList<String>(), names())
    }

    /** A loss is told once. Whoever has made up for it since, or wants nothing of all that any more, does not hear of it with what comes later. */
    @Test fun whatWasLostIsNotCountedAgainstWhatComesLater() = runBlocking {
        val lost = Uri.parse("content://gone.test/lost.gguf")
        shadowOf(context.contentResolver).registerInputStreamSupplier(lost) { throw SecurityException("Permission Denial") }
        val copied = CountDownLatch(1)
        note.writeText("0\n${slowly("a.gguf", copied)}\n$lost")
        val importer = importer()
        importer.takeUp()
        importer.until { it?.name == "a" }
        importer.add(listOf(file("lost.gguf")))
        copied.countDown()
        assertEquals(null to listOf("a", "lost"), importer.until { it?.copying == false }!!.let { it.error to it.names })
        withTimeout(5_000) { while (note.exists()) delay(20) }

        // Before the app has even looked for what was left.
        note.writeText("0\n${file("b.gguf")}\n$lost")
        val second = importer()
        second.add(listOf(file("lost.gguf")))
        second.takeUp()
        withTimeout(20_000) { while ("b.gguf" !in names() || second.state.value?.copying != false) delay(20) }
        assertNull(second.state.value!!.error)
        withTimeout(5_000) { while (note.exists()) delay(20) }

        val never = CountDownLatch(1)
        note.writeText("0\n${slowly("c.gguf", never)}\n$lost")
        val third = importer()
        third.takeUp()
        third.until { it?.name == "c" }
        third.cancel()
        never.countDown()
        third.until { it == null }
        third.add(listOf(file("d.gguf")))
        assertEquals(null to listOf("d"), third.until { it?.copying == false }!!.let { it.error to it.names })
    }

    /** Whoever keeps a file may have to fetch it before it opens. Meanwhile the card speaks of this one and not of the one before. */
    @Test fun whoseTurnItIsShowsBeforeTheFileOpens() = runBlocking {
        Robolectric.buildContentProvider(Named::class.java).create(ProviderInfo().apply { authority = "far.test"; packageName = context.packageName })
        val far = Uri.parse("content://far.test/far.gguf")
        val asked = CountDownLatch(1)
        val fetched = CountDownLatch(1)
        val closed = CountDownLatch(1)
        shadowOf(context.contentResolver).registerInputStreamSupplier(far) {
            asked.countDown()
            fetched.await()
            object : ByteArrayInputStream(mind()) {
                override fun close() = closed.countDown()
            }
        }
        val importer = importer()
        importer.add(listOf(file("a.gguf"), far))
        assertEquals(listOf("far", 0f, 2), importer.until { it?.nth == 2 }!!.run { listOf(name, fraction, of) })
        withTimeout(5_000) { while (asked.count > 0) delay(20) }
        // Nobody waits for it any more. It opens all the same, and does not stay open.
        importer.cancel()
        importer.until { it == null }
        assertEquals(1, closed.count)
        fetched.countDown()
        withTimeout(5_000) { while (closed.count > 0) delay(20) }
        assertNull(importer.state.value)
        assertEquals(listOf("a.gguf"), names())

        // One that does not open at all is called by its name, too.
        shadowOf(context.contentResolver).registerInputStreamSupplier(far) { throw SecurityException("Permission Denial") }
        importer.add(listOf(far))
        assertEquals("Το far δεν ήρθε όπως έπρεπε", importer.until { it?.copying == false }!!.brief)
    }

    /** Files of which only the name is known. */
    class Named : Huge() {
        override val size: Long? = null
    }

    /** Files of any size that take no room. */
    open class Huge : ContentProvider() {
        protected open val size: Long? = SIZE
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>(uri.lastPathSegment!!, size)) }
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

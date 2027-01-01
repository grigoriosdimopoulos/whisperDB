package com.whisperlm.app

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.ml.models.Condition
import com.whisperlm.app.ml.models.Fingerprint
import com.whisperlm.app.ml.models.Marks
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Files that were damaged on their way to the phone, and what becomes of them. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class FingerprintTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val settings = AppSettings(context)
    private val store = ModelStore(context, AppFiles(context), settings, EarNotes(context))

    /** A Whisper model of three pieces, the last of them shorter than the others. */
    private val right = Random(7).nextBytes(2 * Fingerprint.PIECE + 70_000).also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(0x67676d6c).putInt(51_866) }
    private val print = printOf("known.bin", right)

    private fun printOf(name: String, bytes: ByteArray) = Fingerprint(name, bytes.size.toLong(), Marks().apply { add(bytes, bytes.size) }.all().toLongArray())

    /** The right file with [length] wrong bytes from [at] on. */
    private fun hurt(vararg at: Int, length: Int = 16) = right.copyOf().also { for (from in at) it.fill(0, from, from + length) }

    private suspend fun bring(name: String, bytes: ByteArray) =
        store.add(Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(bytes) }), null) {}

    private suspend fun inUse() = store.active(ModelKind.Speech)?.name

    @Test fun whatTheAppSuggestsIsKnownPieceByPiece() {
        val prints = store.prints
        for (option in Recommended.all) {
            val print = prints.single { it.name == option.fileName }
            assertEquals(option.title, option.bytes, print.bytes)
        }
        for (print in prints) assertEquals(print.name, ((print.bytes + Fingerprint.PIECE - 1) / Fingerprint.PIECE).toInt(), print.pieces)
        assertEquals("No two of them begin alike", prints.size, prints.map { it.first }.toSet().size)
    }

    @Test fun aMarkIsTheBeginningOfTheSha256OfItsPiece() {
        val expected = listOf(0 to Fingerprint.PIECE, Fingerprint.PIECE to 2 * Fingerprint.PIECE, 2 * Fingerprint.PIECE to right.size).map { (from, to) ->
            ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(right.copyOfRange(from, to))).long
        }
        // However the file is handed over.
        val marks = Marks()
        var at = 0
        while (at < right.size) {
            val n = minOf(999_983, right.size - at)
            marks.add(right.copyOfRange(at, at + n), n)
            assertEquals("The first one is known as soon as it is complete", if (at + n >= Fingerprint.PIECE) expected[0] else null, marks.first)
            at += n
        }
        assertEquals(expected, marks.all())
        val line = "x.bin ${right.size} " + expected.joinToString("") { it.toULong().toString(16).padStart(16, '0') }
        assertEquals(Condition(3, emptyList()), Fingerprint.read("$line\n").single().compare(expected))
    }

    @Test fun aDamagedDownloadIsMendedByTheNextOne() = runBlocking {
        store.prints = listOf(print)
        bring("other.bin", ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(0x67676d6c).putInt(51_866).array())
        val first = bring("known.bin", hurt(Fingerprint.PIECE + 5, 2 * Fingerprint.PIECE + 100))
        assertEquals(Condition(3, listOf(1, 2)) to 0, first.condition to first.mended)
        assertEquals("What is damaged does not come into use while there is another one", "other.bin" to false, inUse() to first.model.active)
        assertEquals(Condition(3, listOf(1, 2)), store.inspect(first.model))

        // The next download is wrong at two places as well, but only one of them is the same. A browser gives it another name.
        val second = bring("known (1).bin", hurt(30, 2 * Fingerprint.PIECE + 60_000))
        assertEquals("What is wrong in only one of them is right in both together", Condition(3, listOf(2)) to 1, second.condition to second.mended)
        val third = bring("known-2.bin", right)
        assertEquals(Condition(3, emptyList()) to 0, third.condition to third.mended)
        assertEquals("A file that is right comes into use, under the name that the app knows it by", "known.bin" to true, inUse() to third.model.active)
        assertArrayEquals(right, third.model.file.readBytes())
        assertEquals("All three are the same model", listOf("known.bin", "other.bin"), third.model.file.parentFile!!.list()!!.sorted())
    }

    @Test fun twoDamagedDownloadsMakeOneThatIsRight() = runBlocking {
        store.prints = listOf(print)
        val first = bring("known.bin", hurt(Fingerprint.PIECE + 5))
        assertEquals("Better than none", "known.bin", inUse())
        assertEquals(listOf(1), first.condition?.hurt)
        val second = bring("known.bin", hurt(2 * Fingerprint.PIECE + 100))
        assertEquals(Condition(3, emptyList()) to 1, second.condition to second.mended)
        assertArrayEquals(right, second.model.file.readBytes())
        assertEquals(Condition(3, emptyList()), store.inspect(second.model))
        // A bad download over a good file does no harm.
        val worse = bring("known.bin", hurt(30, Fingerprint.PIECE + 5, 2 * Fingerprint.PIECE + 100, length = 1))
        assertNull("Not a piece of it is right: whatever that is, it is not the file that the app knows", worse.condition)
        assertEquals(1, bring("known.bin", right).let { bring("known.bin", hurt(Fingerprint.PIECE + 5)) }.mended)
        assertArrayEquals(right, second.model.file.readBytes())
    }

    @Test fun halfAFileIsRefusedAtOnce() = runBlocking {
        store.prints = listOf(print)
        val refused = runCatching { bring("whatever.bin", right.copyOf(Fingerprint.PIECE + 5)) }.exceptionOrNull()
        assertTrue("$refused", refused?.message!!.startsWith("Το αρχείο του known δεν έχει κατέβει ολόκληρο, μόνο το 49% του."))
        assertNull(inUse())
        assertEquals("Nothing of it stays", 0, File(AppFiles(context).models, "speech").list().orEmpty().size)
        // One that an older version of the app has let in is found out by its trial.
        val old = bring("known.bin", right).model
        old.file.writeBytes(right.copyOf(Fingerprint.PIECE + 5))
        assertEquals(Condition(3, listOf(1, 2)), store.inspect(old))
    }

    @Test fun nothingIsSaidAboutAFileThatNobodyKnows() = runBlocking {
        store.prints = listOf(print)
        val other = Random(8).nextBytes(right.size).also { right.copyInto(it, 0, 0, 8) }
        val arrival = bring("other.bin", other)
        assertEquals(null to "other.bin", arrival.condition to inUse())
        assertNull(store.inspect(arrival.model))
        // Of the same size and under the same name, as a new version of it may be.
        assertNull(bring("known.bin", other).condition)
    }
}

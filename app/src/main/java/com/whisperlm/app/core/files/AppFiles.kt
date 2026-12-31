package com.whisperlm.app.core.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Every folder of the app. Recordings and photos stay inside the app: no other app can read them. */
@Singleton
class AppFiles @Inject constructor(@ApplicationContext private val context: Context) {
    val recordings: File get() = folder(File(context.filesDir, "recordings"))
    val photos: File get() = folder(File(context.filesDir, "photos"))

    /** Models are large and can be downloaded again, so they stay out of backups. */
    val models: File get() = folder(File(context.noBackupFilesDir, "models"))
    private val unpacked: File get() = folder(File(context.noBackupFilesDir, "bundled"))

    /** What each voice of a recording says by itself, while the recording is being written down. Not in the cache, which the system may empty at any time. */
    val tracks: File get() = File(context.noBackupFilesDir, "tracks.wav")
    val gpuCache: File get() = folder(File(context.cacheDir, "gpu"))
    val libraries: File get() = File(context.applicationInfo.nativeLibraryDir)

    fun recording(name: String): File = File(recordings, name)

    fun newRecording(): File = File(recordings, "${UUID.randomUUID()}.wav")

    /** Copies a file that ships inside the app, in the assets, to disk: once per app version. */
    @Synchronized
    fun bundled(folder: String, name: String): File {
        val target = File(unpacked, name)
        val stamp = File(unpacked, "$name.stamp")
        val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        if (target.exists() && stamp.exists() && stamp.readText() == version) return target
        val part = File(unpacked, "$name.part")
        context.assets.open("$folder/$name").use { input -> part.outputStream().use { input.copyTo(it, 1 shl 16) } }
        if (!part.renameTo(target)) throw IOException("cannot store $name")
        stamp.writeText(version)
        return target
    }

    /** The Greek words that exist, for whoever writes some: the ears and the mind. */
    fun lexicon(): List<String> = LEXICON.map { bundled("lexicon", it).path }

    /** Stores a small upright copy of a photo and returns its path. */
    suspend fun importPhoto(uri: Uri): String = withContext(Dispatchers.IO) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) throw IOException("not a picture")
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PHOTO_SIZE) sample *= 2
        val decoded = open(uri).use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IOException("not a picture")
        val rotation = runCatching {
            open(uri).use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        }.getOrDefault(0f)
        val side = minOf(decoded.width, decoded.height)
        val scale = minOf(1f, PHOTO_SIZE.toFloat() / side)
        val matrix = Matrix().apply {
            postScale(scale, scale)
            postRotate(rotation)
        }
        val square = Bitmap.createBitmap(decoded, (decoded.width - side) / 2, (decoded.height - side) / 2, side, side, matrix, true)
        // A new name every time, so that no cache shows the old face.
        val target = File(photos, "${UUID.randomUUID()}.jpg")
        target.outputStream().use { square.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        target.path
    }

    fun delete(path: String?) {
        val file = File(path ?: return)
        // Only ever delete our own files.
        if (file.canonicalPath.startsWith(context.filesDir.canonicalPath)) file.delete()
    }

    private fun open(uri: Uri) = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot open")

    private fun folder(dir: File): File = dir.apply { mkdirs() }

    private companion object {
        const val PHOTO_SIZE = 512
        val LEXICON = listOf("el-words.bin", "el-spoken.bin")
    }
}

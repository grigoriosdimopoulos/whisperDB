package com.whisperlm.app.core.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.whisperlm.app.core.Complaint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class ImportedAudio(val name: String, val recordedAt: Long?, val durationMs: Long, val waveform: ByteArray)

/** Decodes anything Android can play (m4a, mp3, ogg, opus, amr, flac, wav, video) into our own format. */
@Singleton
class AudioImporter @Inject constructor(@ApplicationContext private val context: Context) {

    suspend fun importFrom(uri: Uri, target: File, onProgress: (Float) -> Unit): ImportedAudio = withContext(Dispatchers.IO) {
        val name = displayName(uri)
        val date = recordingDate(uri)
        val extractor = MediaExtractor()
        try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { extractor.setDataSource(it) }
                ?: throw Complaint("Το αρχείο δεν ανοίγει.")
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw Complaint("Αυτό το αρχείο δεν έχει ήχο.")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            val job = coroutineContext
            WavWriter(target).use { writer ->
                val waveform = WaveformBuilder()
                val sink = PcmSink(writer, waveform)
                decode(extractor, format, sink) { positionUs ->
                    job.ensureActive()
                    if (durationUs > 0) onProgress((positionUs.toFloat() / durationUs).coerceIn(0f, 1f))
                }
                sink.finish()
                if (writer.samples < SAMPLE_RATE / 2) throw Complaint("Αυτό το αρχείο δεν έχει ήχο που να διαβάζεται.")
                ImportedAudio(name, date, writer.samples * 1000 / SAMPLE_RATE, waveform.build())
            }
        } catch (e: Exception) {
            target.delete()
            throw e
        } finally {
            extractor.release()
        }
    }

    private fun decode(extractor: MediaExtractor, format: MediaFormat, sink: PcmSink, onPosition: (Long) -> Unit) {
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
            // Uncompressed files need no decoder.
            val buffer = ByteBuffer.allocateDirect(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
            sink.configure(format)
            while (true) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) return
                buffer.position(0).limit(size)
                sink.write(buffer)
                onPosition(extractor.sampleTime)
                extractor.advance()
            }
        }

        val codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            sink.configure(codec.outputFormat)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            while (true) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> sink.configure(codec.outputFormat)
                    index >= 0 -> {
                        idle = 0
                        if (info.size > 0) {
                            val out = codec.getOutputBuffer(index)!!.order(ByteOrder.LITTLE_ENDIAN)
                            out.position(info.offset).limit(info.offset + info.size)
                            sink.write(out)
                        }
                        codec.releaseOutputBuffer(index, false)
                        onPosition(info.presentationTimeUs)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                    // Some decoders forget to announce the end of the stream.
                    inputDone && ++idle > 200 -> return
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private fun displayName(uri: Uri): String {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        return name.substringAfterLast('/').substringBeforeLast('.').replace('_', ' ').trim()
    }

    /** When it was recorded: from the file itself, else the date of the file. */
    private fun recordingDate(uri: Uri): Long? {
        val now = System.currentTimeMillis()
        val fromTags = runCatching {
            MediaMetadataRetriever().let { retriever ->
                try {
                    retriever.setDataSource(context, uri)
                    parseMediaDate(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))
                } finally {
                    retriever.release()
                }
            }
        }.getOrNull()
        val valid = { t: Long? -> t != null && t > YEAR_2000 && t <= now + 86_400_000 }
        if (valid(fromTags)) return fromTags
        val fromFile = runCatching {
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use {
                if (it.moveToFirst()) it.getLong(0) else null
            }
        }.getOrNull()
        return fromFile.takeIf { valid(it) }
    }

    private companion object {
        const val TIMEOUT_US = 10_000L
    }
}

private const val YEAR_2000 = 946_684_800_000L

/** Media files write dates as "20260512T143000.000Z"; cameras also as "2026 05 12". */
internal fun parseMediaDate(value: String?): Long? {
    if (value.isNullOrBlank()) return null
    for (pattern in listOf("yyyyMMdd'T'HHmmss.SSS'Z'", "yyyyMMdd'T'HHmmss", "yyyy-MM-dd'T'HH:mm:ss")) {
        val format = SimpleDateFormat(pattern, Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }
        runCatching { format.parse(value) }.getOrNull()?.let { return it.time }
    }
    return null
}

/** Mixes to mono, resamples and stores decoded sound. */
private class PcmSink(private val writer: WavWriter, private val waveform: WaveformBuilder) {
    private var channels = 1
    private var encoding = AudioFormat.ENCODING_PCM_16BIT
    private var rate = 0
    private var resampler: Resampler? = null

    fun configure(format: MediaFormat) {
        channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }
        val newRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        if (newRate != rate) {
            finish()
            rate = newRate
            resampler = Resampler(newRate)
        }
    }

    fun write(buffer: ByteBuffer) {
        val mono = toMono(buffer, channels, encoding)
        store(resampler!!.process(mono))
    }

    fun finish() {
        resampler?.let { store(it.finish()) }
        resampler = null
    }

    private fun store(samples: FloatArray) {
        if (samples.isEmpty()) return
        val pcm = ShortArray(samples.size) { (samples[it] * 32767f).toInt().coerceIn(-32768, 32767).toShort() }
        writer.write(pcm)
        waveform.add(pcm)
    }
}

internal fun toMono(buffer: ByteBuffer, channels: Int, encoding: Int): FloatArray {
    val width = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 1
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
        else -> 2
    }
    val frames = buffer.remaining() / (width * channels)
    val start = buffer.position()
    return FloatArray(frames) { f ->
        var sum = 0f
        for (c in 0 until channels) {
            val at = start + (f * channels + c) * width
            sum += when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get(at).toInt() and 0xFF) - 128) / 128f
                AudioFormat.ENCODING_PCM_24BIT_PACKED ->
                    ((buffer.get(at).toInt() and 0xFF) or ((buffer.get(at + 1).toInt() and 0xFF) shl 8) or
                        (buffer.get(at + 2).toInt() shl 16)) / 8_388_608f
                AudioFormat.ENCODING_PCM_32BIT -> buffer.getInt(at) / 2_147_483_648f
                AudioFormat.ENCODING_PCM_FLOAT -> buffer.getFloat(at)
                else -> buffer.getShort(at) / 32768f
            }
        }
        sum / channels
    }
}

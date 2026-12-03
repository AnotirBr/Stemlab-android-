package com.anotir.stemlab.player

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.anotir.stemlab.dsp.WavReader
import com.anotir.stemlab.dsp.WavWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

enum class ExportFormat(val label: String, val extension: String, val mime: String) {
    M4A("M4A (AAC 256 kbps, arquivo menor)", "m4a", "audio/mp4"),
    WAV("WAV (sem perdas, arquivo grande)", "wav", "audio/wav"),
}

/** Result of a download: [savedTo] is a human-readable folder when the file landed in Downloads. */
data class Delivery(val uri: Uri, val mime: String, val savedTo: String?)

/** Mixdowns, AAC encoding, saving to Downloads/StemLab and share intents. */
class Exporter(private val context: Context) {

    private val dir get() = File(context.cacheDir, "exports").apply { mkdirs() }

    /** Offline mix of [stemFiles] with linear [gains] into a temporary WAV. */
    suspend fun mixdown(stemFiles: List<File>, gains: FloatArray, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.Default) {
            val out = File(dir, "mix-${System.nanoTime()}.wav")
            val readers = stemFiles.map { WavReader(it) }
            try {
                val total = readers.maxOf { it.frameCount }
                val chunk = 8192
                val l = FloatArray(chunk); val r = FloatArray(chunk)
                val ml = FloatArray(chunk); val mr = FloatArray(chunk)
                WavWriter(out, readers.first().sampleRate).use { writer ->
                    var pos = 0L
                    while (pos < total) {
                        coroutineContext.ensureActive()
                        val n = minOf(chunk.toLong(), total - pos).toInt()
                        ml.fill(0f, 0, n); mr.fill(0f, 0, n)
                        readers.forEachIndexed { t, reader ->
                            val g = gains[t]
                            if (g == 0f) return@forEachIndexed
                            val got = reader.read(pos, l, r, 0, n)
                            for (i in 0 until got) { ml[i] += l[i] * g; mr[i] += r[i] * g }
                        }
                        writer.write(ml, mr, 0, n)
                        pos += n
                        onProgress(pos.toFloat() / total)
                    }
                }
            } finally {
                readers.forEach { it.close() }
            }
            out
        }

    /**
     * Encodes [wav] in [format] and saves it as "[name].ext" in Downloads/StemLab (Android 10+).
     * On older Android versions the file is prepared for the share sheet instead.
     */
    suspend fun deliver(wav: File, name: String, format: ExportFormat, onProgress: (Float) -> Unit): Delivery =
        withContext(Dispatchers.IO) {
            val fileName = sanitize(name) + "." + format.extension
            val encoded = when (format) {
                ExportFormat.WAV -> wav
                ExportFormat.M4A -> File(dir, "enc-${System.nanoTime()}.m4a").also { encodeAac(wav, it, onProgress) }
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                        put(MediaStore.MediaColumns.MIME_TYPE, format.mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/StemLab")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IOException("Não foi possível criar o arquivo em Downloads")
                    try {
                        resolver.openOutputStream(uri)?.use { out -> encoded.inputStream().use { it.copyTo(out, 256 * 1024) } }
                            ?: throw IOException("Não foi possível gravar em Downloads")
                        values.clear()
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    } catch (e: Exception) {
                        resolver.delete(uri, null, null)
                        throw e
                    }
                    Delivery(uri, format.mime, "Downloads/StemLab/$fileName")
                } else {
                    val shared = File(dir, fileName)
                    encoded.copyTo(shared, overwrite = true)
                    Delivery(FileProvider.getUriForFile(context, context.packageName + ".files", shared), format.mime, null)
                }
            } finally {
                if (encoded != wav) encoded.delete()
            }
        }

    fun shareIntent(delivery: Delivery): Intent = Intent.createChooser(
        Intent(Intent.ACTION_SEND).apply {
            type = delivery.mime
            putExtra(Intent.EXTRA_STREAM, delivery.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
        "Compartilhar",
    )

    /** PCM WAV → AAC-LC in an MP4 container using the platform encoder. */
    private suspend fun encodeAac(wav: File, out: File, onProgress: (Float) -> Unit) {
        WavReader(wav).use { reader ->
            val rate = reader.sampleRate
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 256_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var track = -1
            var muxing = false
            val info = MediaCodec.BufferInfo()
            val l = FloatArray(4096); val r = FloatArray(4096)
            var frame = 0L
            var inputDone = false
            var outputDone = false
            try {
                while (!outputDone) {
                    coroutineContext.ensureActive()
                    if (!inputDone) {
                        val index = codec.dequeueInputBuffer(10_000)
                        if (index >= 0) {
                            val buf = codec.getInputBuffer(index)!!.order(ByteOrder.nativeOrder())
                            buf.clear()
                            val frames = minOf(buf.capacity() / 4, l.size)
                            val n = reader.read(frame, l, r, 0, frames)
                            val pts = frame * 1_000_000L / rate
                            if (n <= 0) {
                                codec.queueInputBuffer(index, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                for (i in 0 until n) {
                                    buf.putShort(WavWriter.toPcm16(l[i]))
                                    buf.putShort(WavWriter.toPcm16(r[i]))
                                }
                                codec.queueInputBuffer(index, 0, n * 4, pts, 0)
                                frame += n
                                onProgress(frame.toFloat() / reader.frameCount.coerceAtLeast(1))
                            }
                        }
                    }
                    val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                    if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxing = true
                    } else if (outIndex >= 0) {
                        val data = codec.getOutputBuffer(outIndex)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && muxing) {
                            data.position(info.offset)
                            data.limit(info.offset + info.size)
                            muxer.writeSampleData(track, data, info)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
                if (muxing) runCatching { muxer.stop() }
                muxer.release()
            }
        }
    }

    private fun sanitize(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(90)
}

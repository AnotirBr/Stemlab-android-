package com.anotir.stemlab.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.anotir.stemlab.dsp.WavReader
import com.anotir.stemlab.dsp.WavWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/** Offline mixdown of stems with the current gains, plus share-sheet helpers. */
class Exporter(private val context: Context) {

    private val dir get() = File(context.cacheDir, "exports").apply { mkdirs() }

    suspend fun mixdown(
        stemFiles: List<File>,
        gains: FloatArray,
        name: String,
        onProgress: (Float) -> Unit,
    ): File = withContext(Dispatchers.Default) {
        val out = File(dir, sanitize(name) + ".wav")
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

    suspend fun copyForShare(file: File, name: String): File = withContext(Dispatchers.IO) {
        File(dir, sanitize(name) + ".wav").also { file.copyTo(it, overwrite = true) }
    }

    fun shareIntent(file: File): Intent {
        val uri: Uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        return Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            "Compartilhar ${file.name}",
        )
    }

    private fun sanitize(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80)
}

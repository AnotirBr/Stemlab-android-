package com.anotir.stemlab.separation

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Downloads and caches the Spleeter 4-stems ONNX models (Apache-2.0 graph, MIT weights by Deezer)
 * on first use, keeping the APK small. Downloads are resumable-safe: they go to a `.part` file and
 * are renamed atomically only when complete.
 */
class ModelManager(context: Context) {

    private val dir = File(context.filesDir, "models").apply { mkdirs() }

    fun modelFile(stem: Stem, variant: ModelVariant) = File(dir, variant.fileName(stem))

    fun isReady(variant: ModelVariant) = Stem.entries.all { modelFile(it, variant).let { f -> f.exists() && f.length() > MIN_SIZE } }

    fun delete(variant: ModelVariant) = Stem.entries.forEach { modelFile(it, variant).delete() }

    /** Ensures all four models exist. [onProgress] receives 0..1 across the whole download. */
    suspend fun ensure(variant: ModelVariant, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val stems = Stem.entries
        val total = variant.approxBytesPerStem * stems.size
        var doneBytes = 0L
        for (stem in stems) {
            val target = modelFile(stem, variant)
            if (target.exists() && target.length() > MIN_SIZE) {
                doneBytes += variant.approxBytesPerStem
                onProgress((doneBytes.toFloat() / total).coerceAtMost(1f))
                continue
            }
            val base = doneBytes
            download(URL("$BASE_URL/${variant.fileName(stem)}"), target) { bytes ->
                onProgress(((base + bytes).toFloat() / total).coerceAtMost(1f))
            }
            doneBytes += variant.approxBytesPerStem
        }
        onProgress(1f)
    }

    private suspend fun download(url: URL, target: File, onBytes: (Long) -> Unit) {
        val part = File(target.parentFile, target.name + ".part")
        var attempt = 0
        while (true) {
            try {
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "StemLab-Android")
                }
                try {
                    if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode} ao baixar ${url.path}")
                    conn.inputStream.use { input ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(256 * 1024)
                            var read = 0L
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                read += n
                                onBytes(read)
                            }
                        }
                    }
                } finally {
                    conn.disconnect()
                }
                if (part.length() < MIN_SIZE) throw IOException("Download incompleto de ${target.name}")
                if (!part.renameTo(target)) throw IOException("Falha ao salvar ${target.name}")
                return
            } catch (e: IOException) {
                part.delete()
                if (++attempt >= 3) throw e
                kotlinx.coroutines.delay(2_000L * attempt)
            }
        }
    }

    companion object {
        const val BASE_URL = "https://huggingface.co/Best-Practice/spleeter-4stems-onnx/resolve/main"
        private const val MIN_SIZE = 1_000_000L
    }
}

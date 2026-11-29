package com.anotir.stemlab.separation

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Downloads and caches the ONNX models on first use, keeping the APK small.
 * Each file goes to a `.part` file and is renamed atomically only when complete.
 */
class ModelManager(context: Context) {

    private val dir = File(context.filesDir, "models").apply { mkdirs() }

    // --- Spleeter (fast, 4 stems) ---

    fun spleeterFile(stem: Stem, variant: ModelVariant) = File(dir, variant.fileName(stem))

    fun isSpleeterReady(variant: ModelVariant) =
        ModelVariant.SPLEETER_STEMS.all { spleeterFile(it, variant).isComplete() }

    fun deleteSpleeter(variant: ModelVariant) = ModelVariant.SPLEETER_STEMS.forEach { spleeterFile(it, variant).delete() }

    suspend fun ensureSpleeter(variant: ModelVariant, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val stems = ModelVariant.SPLEETER_STEMS
        val total = variant.approxBytesPerStem * stems.size
        var doneBytes = 0L
        for (stem in stems) {
            val target = spleeterFile(stem, variant)
            if (!target.isComplete()) {
                val base = doneBytes
                download(URL("$SPLEETER_BASE_URL/${variant.fileName(stem)}"), target) { bytes ->
                    onProgress(((base + bytes).toFloat() / total).coerceAtMost(1f))
                }
            }
            doneBytes += variant.approxBytesPerStem
            onProgress((doneBytes.toFloat() / total).coerceAtMost(1f))
        }
    }

    // --- HT-Demucs (high quality, 6 stems) ---

    val demucsFile: File get() = File(dir, Demucs.FILE_NAME)

    fun isDemucsReady() = demucsFile.isComplete()

    suspend fun ensureDemucs(onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        if (!demucsFile.isComplete()) {
            download(URL(Demucs.URL), demucsFile) { bytes ->
                onProgress((bytes.toFloat() / Demucs.APPROX_BYTES).coerceAtMost(1f))
            }
        }
        onProgress(1f)
    }

    private fun File.isComplete() = exists() && length() > MIN_SIZE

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
                    if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode} ao baixar ${target.name}")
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
                if (++attempt >= 3) throw IOException("Sem conexão para baixar o modelo de IA (${e.message})", e)
                delay(2_000L * attempt)
            }
        }
    }

    companion object {
        const val SPLEETER_BASE_URL = "https://huggingface.co/Best-Practice/spleeter-4stems-onnx/resolve/main"
        private const val MIN_SIZE = 1_000_000L
    }
}

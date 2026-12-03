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

    fun file(spec: ModelSpec) = File(dir, spec.fileName)

    fun isReady(specs: List<ModelSpec>) = specs.all { file(it).isComplete() }

    /** Downloads whatever is missing from [specs]; [onProgress] covers all of them (0..1). */
    suspend fun ensure(specs: List<ModelSpec>, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val total = specs.sumOf { it.approxBytes }.toFloat()
        var done = 0L
        for (spec in specs) {
            val target = file(spec)
            if (!target.isComplete()) {
                val base = done
                download(URL(spec.url), target) { bytes -> onProgress(((base + bytes) / total).coerceAtMost(1f)) }
            }
            done += spec.approxBytes
            onProgress((done / total).coerceAtMost(1f))
        }
    }

    // --- Spleeter (fast, 4 stems) ---

    private fun spleeterSpec(stem: Stem, variant: ModelVariant) =
        ModelSpec(variant.fileName(stem), "$SPLEETER_BASE_URL/${variant.fileName(stem)}", variant.approxBytesPerStem)

    fun spleeterSpecs(variant: ModelVariant) = ModelVariant.SPLEETER_STEMS.map { spleeterSpec(it, variant) }

    fun spleeterFile(stem: Stem, variant: ModelVariant) = file(spleeterSpec(stem, variant))

    fun deleteSpleeter(variant: ModelVariant) = spleeterSpecs(variant).forEach { file(it).delete() }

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

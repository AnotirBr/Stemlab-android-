package com.anotir.stemlab.work

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.anotir.stemlab.MainActivity
import com.anotir.stemlab.R
import com.anotir.stemlab.StemLabApp
import com.anotir.stemlab.audio.AudioDecoder
import com.anotir.stemlab.data.SongStatus
import com.anotir.stemlab.dsp.ResamplingSource
import com.anotir.stemlab.dsp.SeparationCancelledException
import com.anotir.stemlab.dsp.SeparationEngine
import com.anotir.stemlab.dsp.StereoSource
import com.anotir.stemlab.dsp.WavReader
import com.anotir.stemlab.dsp.WavStereoSource
import com.anotir.stemlab.dsp.WavWriter
import com.anotir.stemlab.separation.ModelVariant
import com.anotir.stemlab.separation.OnnxStemEstimator
import com.anotir.stemlab.separation.Stem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Long-running foreground job: download models → decode → resample → separate → write stems.
 * Progress is mirrored to Room (drives the UI) and to an ongoing notification.
 */
class SeparationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val container = (context.applicationContext as StemLabApp).container
    private val repository = container.repository
    private val dao = container.database.songs()
    private val notificationId = (params.id.hashCode() and 0x7FFFFFFF) or 1

    private data class Progress(val stage: String, val value: Float)

    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_SONG_ID) ?: return Result.failure()
        val song = repository.get(id) ?: return Result.failure()
        ensureChannel()
        runCatching { setForeground(foregroundInfo(song.title, "Na fila", 0f)) }
            .onFailure { Log.w(TAG, "Could not promote to foreground", it) }

        return heavyWorkLock.withLock {
            val started = System.currentTimeMillis()
            try {
                process(id, song.title)
                dao.updateProcessingTime(id, System.currentTimeMillis() - started)
                dao.updateState(id, SongStatus.READY, null, 1f, null)
                notifyFinished(id, song.title, success = true)
                Result.success()
            } catch (e: CancellationException) {
                dao.updateState(id, SongStatus.FAILED, null, 0f, "Cancelado")
                throw e
            } catch (e: SeparationCancelledException) {
                dao.updateState(id, SongStatus.FAILED, null, 0f, "Cancelado")
                Result.failure()
            } catch (e: Throwable) {
                Log.e(TAG, "Separation failed for $id", e)
                val message = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                dao.updateState(id, SongStatus.FAILED, null, 0f, message)
                notifyFinished(id, song.title, success = false)
                Result.failure(workDataOf("error" to message))
            }
        }
    }

    private suspend fun process(id: String, title: String) = coroutineScope {
        val progress = MutableStateFlow(Progress("Preparando", 0f))
        val reporter = launch {
            var last: Progress? = null
            while (isActive) {
                val p = progress.value
                if (p != last) {
                    last = p
                    dao.updateState(id, SongStatus.PROCESSING, p.stage, p.value, null)
                    runCatching { setForeground(foregroundInfo(title, p.stage, p.value)) }
                    setProgress(workDataOf("progress" to p.value))
                }
                delay(400)
            }
        }
        try {
            // 1) Models (first run only).
            val prefs = applicationContext.getSharedPreferences("engine", Context.MODE_PRIVATE)
            var variant = ModelVariant.valueOf(prefs.getString("variant", ModelVariant.FP16.name)!!)
            if (!container.models.isReady(variant)) {
                container.models.ensure(variant) { progress.value = Progress("Baixando modelos de IA (1ª vez)", it * 0.15f) }
            }

            // 2) Decode to PCM.
            val dir = repository.songDir(id)
            val decoded = File(dir, "decoded.wav")
            val audio = withContext(Dispatchers.IO) {
                AudioDecoder().decode(repository.sourceFile(id), decoded, onProgress = {
                    progress.value = Progress("Decodificando áudio", 0.15f + it * 0.1f)
                }, isCancelled = { isStopped })
            }
            dao.updateDuration(id, audio.durationMs)

            // 3) Separate.
            val env = OrtEnvironment.getEnvironment()
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            val estimators = try {
                createEstimators(env, variant, threads)
            } catch (e: OrtException) {
                // Some devices/ORT builds lack FP16 kernels for these ops: fall back to FP32 once.
                if (variant != ModelVariant.FP16) throw e
                Log.w(TAG, "FP16 models unsupported, falling back to FP32", e)
                variant = ModelVariant.FP32
                container.models.ensure(variant) { progress.value = Progress("Baixando modelos de alta precisão", 0.15f + it * 0.1f) }
                createEstimators(env, variant, threads).also {
                    prefs.edit().putString("variant", variant.name).apply()
                    container.models.delete(ModelVariant.FP16)
                }
            }

            val tmpFiles = Stem.entries.map { File(dir, "${it.id}.wav.tmp") }
            withContext(Dispatchers.Default) {
                WavReader(decoded).use { reader ->
                    var source: StereoSource = WavStereoSource(reader)
                    if (reader.sampleRate != SAMPLE_RATE) source = ResamplingSource(source, reader.sampleRate, SAMPLE_RATE)
                    val writers = tmpFiles.map { WavWriter(it, SAMPLE_RATE) }
                    try {
                        SeparationEngine().run(
                            source = source,
                            estimators = estimators,
                            sinks = writers,
                            onProgress = { done, total ->
                                progress.value = Progress("Separando instrumentos", 0.25f + 0.75f * done / total)
                            },
                            isCancelled = { isStopped },
                        )
                    } finally {
                        writers.forEach { it.close() }
                        estimators.forEach { it.close() }
                    }
                }
            }
            Stem.entries.forEachIndexed { i, stem ->
                val target = repository.stemFile(id, stem)
                target.delete()
                check(tmpFiles[i].renameTo(target)) { "Falha ao salvar ${stem.label}" }
            }
            decoded.delete()
            repository.sourceFile(id).delete()
        } finally {
            reporter.cancel()
            repository.songDir(id).listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
        }
    }

    private fun createEstimators(env: OrtEnvironment, variant: ModelVariant, threads: Int): List<OnnxStemEstimator> {
        val created = mutableListOf<OnnxStemEstimator>()
        try {
            for (stem in Stem.entries) created += OnnxStemEstimator(env, container.models.modelFile(stem, variant), threads)
            return created
        } catch (e: Throwable) {
            created.forEach { it.close() }
            throw e
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureChannel()
        return foregroundInfo("StemLab", "Preparando", 0f)
    }

    private fun foregroundInfo(title: String, stage: String, value: Float): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText("$stage • ${(value * 100).toInt()}%")
            .setProgress(100, (value * 100).toInt(), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent(null))
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    @SuppressLint("MissingPermission") // guarded by areNotificationsEnabled() + SecurityException
    private fun notifyFinished(id: String, title: String, success: Boolean) {
        val nm = NotificationManagerCompat.from(applicationContext)
        if (!nm.areNotificationsEnabled()) return
        val n = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (success) "Faixas prontas" else "Falha na separação")
            .setContentText(title)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(if (success) id else null))
            .build()
        try {
            nm.notify(notificationId + 1, n)
        } catch (_: SecurityException) {
        }
    }

    private fun openAppIntent(songId: String?): PendingIntent {
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (songId != null) putExtra(MainActivity.EXTRA_SONG_ID, songId)
        }
        return PendingIntent.getActivity(
            applicationContext, songId?.hashCode() ?: 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Separação de faixas", NotificationManager.IMPORTANCE_LOW))
        }
    }

    companion object {
        const val KEY_SONG_ID = "songId"
        const val TAG = "separation"
        const val SAMPLE_RATE = 44_100
        private const val CHANNEL_ID = "separation"
        private val heavyWorkLock = Mutex()
    }
}

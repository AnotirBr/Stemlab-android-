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
import com.anotir.stemlab.dsp.ChunkedWaveformSeparator
import com.anotir.stemlab.dsp.InferencePool
import com.anotir.stemlab.dsp.KeyDetector
import com.anotir.stemlab.dsp.MdxSeparator
import com.anotir.stemlab.dsp.StereoSink
import com.anotir.stemlab.separation.Mdx
import com.anotir.stemlab.engine.Accelerator
import com.anotir.stemlab.engine.AcceleratorPicker
import com.anotir.stemlab.engine.OnnxSpectrogramModel
import com.anotir.stemlab.engine.OrtConfig
import com.anotir.stemlab.dsp.MdxConfig
import com.anotir.stemlab.separation.ModelSpec
import com.anotir.stemlab.separation.Stem
import com.anotir.stemlab.dsp.ResamplingSource
import com.anotir.stemlab.dsp.SeparationCancelledException
import com.anotir.stemlab.dsp.SeparationEngine
import com.anotir.stemlab.dsp.StereoSource
import com.anotir.stemlab.dsp.WavReader
import com.anotir.stemlab.dsp.WavStereoSource
import com.anotir.stemlab.dsp.WavWriter
import com.anotir.stemlab.separation.Demucs
import com.anotir.stemlab.separation.DeviceCores
import com.anotir.stemlab.separation.EngineType
import com.anotir.stemlab.separation.ModelVariant
import com.anotir.stemlab.separation.OnnxStemEstimator
import com.anotir.stemlab.engine.OnnxWaveformModel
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
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val notificationId = (params.id.hashCode() and 0x7FFFFFFF) or 1

    private data class Progress(val stage: String, val value: Float)

    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_SONG_ID) ?: return Result.failure()
        val song = repository.get(id) ?: return Result.failure()
        ensureChannel()
        runCatching { setForeground(foregroundInfo(song.title, "Na fila", 0f)) }
            .onFailure { Log.w(TAG, "Could not promote to foreground", it) }

        return heavyWorkLock.withLock {
            val engine = EngineType.parse(song.engine)
            // If the process died mid-separation (usually out of memory) WorkManager re-runs us.
            // Stop after repeated deaths instead of crash-looping, and suggest the lighter engine.
            val attemptsKey = "attempts-$id"
            val attempts = prefs.getInt(attemptsKey, 0) + 1
            prefs.edit().putInt(attemptsKey, attempts).commit()
            if (attempts > MAX_ATTEMPTS) {
                prefs.edit().remove(attemptsKey).apply()
                val message = if (engine == EngineType.HIGH_QUALITY) {
                    "O celular ficou sem memória. Tente o modo Rápido."
                } else {
                    "O processamento foi interrompido várias vezes."
                }
                dao.updateState(id, SongStatus.FAILED, null, 0f, message)
                notifyFinished(id, song.title, success = false)
                return@withLock Result.failure()
            }
            val started = System.currentTimeMillis()
            try {
                process(id, song.title, engine)
                dao.updateProcessingTime(id, System.currentTimeMillis() - started)
                recordSpeed(id, engine)
                dao.updateState(id, SongStatus.READY, null, 1f, null)
                notifyFinished(id, song.title, success = true)
                Result.success()
            } catch (e: CancellationException) {
                dao.updateState(id, SongStatus.FAILED, null, 0f, "Cancelado")
                throw e
            } catch (e: SeparationCancelledException) {
                dao.updateState(id, SongStatus.FAILED, null, 0f, "Cancelado")
                Result.failure()
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "OOM for $id", e)
                dao.updateState(id, SongStatus.FAILED, null, 0f, "Memória insuficiente. Tente o modo Rápido.")
                notifyFinished(id, song.title, success = false)
                Result.failure()
            } catch (e: Throwable) {
                Log.e(TAG, "Separation failed for $id", e)
                val message = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                dao.updateState(id, SongStatus.FAILED, null, 0f, message)
                notifyFinished(id, song.title, success = false)
                Result.failure(workDataOf("error" to message))
            } finally {
                prefs.edit().remove(attemptsKey).apply()
            }
        }
    }

    private suspend fun process(id: String, title: String, engine: EngineType) = coroutineScope {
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
        val dir = repository.songDir(id)
        val scratch = mutableListOf<File>()
        try {
            // 1) Models (first run only).
            val specs = when (engine) {
                EngineType.HIGH_QUALITY -> listOf(Mdx.VOCALS.first, Mdx.KARAOKE.first, Demucs.SPEC)
                EngineType.VOICES -> listOf(Mdx.VOCALS.first, Mdx.KARAOKE.first)
                EngineType.FAST -> container.models.spleeterSpecs(spleeterVariant())
            }
            if (!container.models.isReady(specs)) {
                container.models.ensure(specs) { progress.value = Progress("Baixando IA (1ª vez, use Wi-Fi)", it * 0.10f) }
            }

            // 2) Decode, then resample once to 44.1 kHz so every stage reads the same file.
            val decoded = File(dir, "decoded.wav").also { scratch += it }
            val audio = withContext(Dispatchers.IO) {
                AudioDecoder().decode(repository.sourceFile(id), decoded, onProgress = {
                    progress.value = Progress("Lendo o áudio", 0.10f + it * 0.03f)
                }, isCancelled = { isStopped })
            }
            dao.updateDuration(id, audio.durationMs)
            val mix = if (audio.sampleRate == SAMPLE_RATE) decoded else File(dir, "mix.wav").also { out ->
                scratch += out
                progress.value = Progress("Preparando o áudio", 0.13f)
                transform(listOf(decoded), listOf(out)) { (src), sinks -> copy(ResamplingSource(src, audio.sampleRate, SAMPLE_RATE), sinks[0]) }
            }

            val env = OrtEnvironment.getEnvironment()
            val threads = DeviceCores.performanceCores
            processingStarted = System.currentTimeMillis()
            fun stage(name: String, from: Float, to: Float) = { done: Int, total: Int ->
                progress.value = Progress(name, from + (to - from) * done / total)
            }
            /** Moves finished temp files into place so the mixer can already play them. */
            suspend fun publish(files: Map<Stem, File>) {
                for ((stem, file) in files) {
                    val target = repository.stemFile(id, stem)
                    target.delete()
                    check(file.renameTo(target)) { "Falha ao salvar ${stem.label}" }
                }
                dao.setPlayable(id, true)
            }
            val heavy = engine != EngineType.FAST
            val hq = engine == EngineType.HIGH_QUALITY
            val vocalsEnd = if (hq) 0.42f else 0.70f
            val calibrating = "Otimizando para o seu celular (só na 1ª vez)"

            if (heavy) {
                // 3a) Dedicated vocal model → clean vocals + instrumental (published right away).
                val vocals = File(dir, "vocals.wav.tmp").also { scratch += it }
                val instrumental = File(dir, "instrumental.wav.tmp").also { scratch += it }
                progress.value = Progress("Isolando a voz", 0.14f)
                val (vocalModel, chunksInFlight) = openVocalModel(env, threads) { progress.value = Progress(calibrating, 0.14f) }
                vocalModel.use { model ->
                    transform(listOf(mix), listOf(vocals, instrumental)) { (src), sinks ->
                        MdxSeparator(Mdx.VOCALS.second).run(
                            src, model, sinks[0], sinks[1], denoise = false,
                            onProgress = stage("Isolando a voz", 0.14f, vocalsEnd), isCancelled = { isStopped },
                            parallelism = chunksInFlight,
                        )
                    }
                }
                publish(mapOf(Stem.VOCALS to vocals, Stem.INSTRUMENTAL to instrumental))

                // 3b) Karaoke (lead vs backing) and, in the full mode, HT-Demucs on the instrumental.
                // Demucs alone can't keep every core busy, so on phones with room for both models they
                // run at the same time on half the cores each (measured ~20% faster than one after the other).
                val concurrent = hq && bigMemory && threads >= 4
                val stageThreads = if (concurrent) threads / 2 else threads
                val done = StageProgress()
                val label = if (concurrent) "Separando vozes e instrumentos" else "Separando voz principal e vozes de apoio"
                fun report() {
                    val share = if (hq) done.karaoke * 0.4f + done.demucs * 0.6f else done.karaoke
                    progress.value = Progress(
                        if (!concurrent && hq && done.karaoke >= 1f) "Separando instrumentos" else label,
                        vocalsEnd + (0.98f - vocalsEnd) * share,
                    )
                }

                // Open (and on first use calibrate) models one at a time so measurements don't interfere.
                progress.value = Progress(label, vocalsEnd)
                val karaokeModel = fastestMdx(env, Mdx.KARAOKE.first, Mdx.KARAOKE.second, stageThreads) { progress.value = Progress(calibrating, vocalsEnd) }
                val demucsModel = if (hq && concurrent) fastestDemucs(env, stageThreads) { progress.value = Progress(calibrating, vocalsEnd) } else null

                suspend fun karaoke() {
                    val nonLead = File(dir, "nonlead.tmp").also { scratch += it }
                    val lead = File(dir, "lead.tmp").also { scratch += it }
                    var energies = 0.0 to 0.0
                    karaokeModel.use { model ->
                        transform(listOf(repository.stemFile(id, Stem.VOCALS)), listOf(nonLead, lead)) { (src), sinks ->
                            val meterBacking = MeteringSink(sinks[0])
                            val meterLead = MeteringSink(sinks[1])
                            MdxSeparator(Mdx.KARAOKE.second).apply { silenceThreshold = 0.002f }.run(
                                src, model, meterBacking, meterLead, denoise = false,
                                onProgress = { d, t -> done.karaoke = d.toFloat() / t; report() },
                                isCancelled = { isStopped },
                            )
                            energies = meterBacking.energy to meterLead.energy
                        }
                    }
                    // The lead singer is almost always the louder part; if the model's output is clearly
                    // the louder one, its semantics are the other way round for this song: swap.
                    val swapped = energies.first > energies.second * 1.5
                    publish(
                        mapOf(
                            Stem.LEAD_VOCALS to if (swapped) nonLead else lead,
                            Stem.BACKING_VOCALS to if (swapped) lead else nonLead,
                        ),
                    )
                }

                suspend fun instruments(model: OnnxWaveformModel) {
                    val outputs = Demucs.OUTPUT_ORDER.map { stem -> stem?.let { File(dir, "${it.id}.wav.tmp").also { f -> scratch += f } } }
                    model.use { m ->
                        transform(listOf(repository.stemFile(id, Stem.INSTRUMENTAL)), outputs) { (src), sinks ->
                            ChunkedWaveformSeparator(m.segment, Demucs.OUTPUT_ORDER.size, overlap = 0.1f).run(
                                src, m, sinks, { d, t -> done.demucs = d.toFloat() / t; report() }, isCancelled = { isStopped },
                            )
                        }
                    }
                    publish(Demucs.OUTPUT_ORDER.zip(outputs).mapNotNull { (stem, f) -> if (stem != null && f != null) stem to f else null }.toMap())
                }

                if (demucsModel != null) {
                    try {
                        coroutineScope {
                            launch { karaoke() }
                            launch { instruments(demucsModel) }
                        }
                    } finally {
                        runCatching { karaokeModel.close() }
                        runCatching { demucsModel.close() }
                    }
                } else {
                    karaoke()
                    if (hq) {
                        instruments(fastestDemucs(env, threads) { progress.value = Progress(calibrating, progress.value.value) })
                    }
                }
                repository.stemFile(id, Stem.VOCALS).delete()
            }

            if (engine == EngineType.FAST) {
                val estimators = createSpleeterEstimators(env, threads) { progress.value = Progress("Baixando IA de alta precisão", 0.10f + it * 0.04f) }
                try {
                    val files = ModelVariant.SPLEETER_STEMS.map { File(dir, "${it.id}.wav.tmp").also { f -> scratch += f } }
                    transform(listOf(mix), files) { (src), sinks ->
                        SeparationEngine().run(src, estimators, sinks, stage("Separando instrumentos", 0.14f, 0.98f), isCancelled = { isStopped })
                    }
                    publish(ModelVariant.SPLEETER_STEMS.zip(files).toMap())
                } finally {
                    estimators.forEach { it.close() }
                }
            }

            // 4) Key detection on what is left without the voice (falls back to the full mix).
            progress.value = Progress("Detectando o tom", 0.99f)
            val keySource = repository.stemFile(id, Stem.INSTRUMENTAL).takeIf { it.exists() } ?: mix
            withContext(Dispatchers.Default) {
                runCatching {
                    WavReader(keySource).use { KeyDetector.detect(WavStereoSource(it)).key }
                }.onSuccess { dao.setKey(id, it.root, it.minor) }
            }

            // 5) In the full mode the instrumental only served as Demucs input.
            if (engine == EngineType.HIGH_QUALITY) repository.stemFile(id, Stem.INSTRUMENTAL).delete()
            repository.sourceFile(id).delete()
        } finally {
            reporter.cancel()
            scratch.forEach { it.delete() }
            repository.songDir(id).listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
        }
    }

    /**
     * Opens [inputs] as 44.1 kHz sources and one WAV writer per output (a `null` output is discarded),
     * runs [block] on a background thread and always closes everything.
     */
    private suspend fun transform(
        inputs: List<File>,
        outputs: List<File?>,
        block: (List<StereoSource>, List<StereoSink>) -> Unit,
    ) = withContext(Dispatchers.Default) {
        val readers = inputs.map { WavReader(it) }
        val writers = outputs.map { f -> f?.let { WavWriter(it, SAMPLE_RATE) } }
        try {
            block(readers.map { WavStereoSource(it) }, writers.map { it ?: NullSink })
        } finally {
            writers.forEach { it?.close() }
            readers.forEach { it.close() }
        }
    }

    private fun copy(source: StereoSource, sink: StereoSink) {
        val l = FloatArray(8192); val r = FloatArray(8192)
        while (true) {
            if (isStopped) throw SeparationCancelledException()
            val n = source.read(l, r, 0, l.size)
            if (n <= 0) break
            sink.write(l, r, 0, n)
        }
    }

    private fun spleeterVariant() = ModelVariant.valueOf(prefs.getString("variant", ModelVariant.FP16.name)!!)

    /** Spleeter FP16 first; some devices lack FP16 kernels, so fall back to FP32 once and remember it. */
    private suspend fun createSpleeterEstimators(
        env: OrtEnvironment,
        threads: Int,
        onFallbackDownload: (Float) -> Unit,
    ): List<OnnxStemEstimator> {
        val variant = spleeterVariant()
        return try {
            createEstimators(env, variant, threads)
        } catch (e: OrtException) {
            if (variant != ModelVariant.FP16) throw e
            Log.w(TAG, "FP16 models unsupported, falling back to FP32", e)
            container.models.ensure(container.models.spleeterSpecs(ModelVariant.FP32), onFallbackDownload)
            createEstimators(env, ModelVariant.FP32, threads).also {
                prefs.edit().putString("variant", ModelVariant.FP32.name).apply()
                container.models.deleteSpleeter(ModelVariant.FP16)
            }
        }
    }

    /** Wall-clock start of the actual separation (after model downloads), for the speed estimate. */
    private var processingStarted = 0L

    /** Remembers how fast this phone separates (exponential moving average), for import-time estimates. */
    private suspend fun recordSpeed(id: String, engine: EngineType) {
        val duration = dao.get(id)?.durationMs ?: return
        if (duration < 10_000 || processingStarted == 0L) return
        val factor = (System.currentTimeMillis() - processingStarted).toFloat() / duration
        val key = speedKey(engine)
        val old = prefs.getFloat(key, -1f)
        prefs.edit().putFloat(key, if (old < 0f) factor else old * 0.6f + factor * 0.4f).apply()
    }

    /**
     * Opens [spec] on the fastest backend for this phone. The first time, CPU, XNNPACK and NNAPI are
     * timed on the same input and the winner (whose output must match the CPU) is remembered.
     */
    private fun <M : AutoCloseable> openFastest(
        spec: ModelSpec,
        threads: Int,
        open: (OrtConfig) -> M,
        probe: (M) -> FloatArray,
        onCalibrating: () -> Unit,
    ): M {
        val key = "accel-${spec.fileName}-$threads"
        prefs.getString(key, null)?.let { saved ->
            val acc = runCatching { Accelerator.valueOf(saved) }.getOrNull()
            if (acc != null) {
                runCatching { return open(OrtConfig(threads, acc)) }
                    .onFailure { Log.w(TAG, "Saved accelerator $acc failed, recalibrating", it) }
            }
        }
        onCalibrating()
        val (best, trials) = AcceleratorPicker.pick(listOf(Accelerator.XNNPACK, Accelerator.NNAPI)) { acc ->
            if (isStopped) throw SeparationCancelledException()
            AcceleratorPicker.timeOnce({ open(OrtConfig(threads, acc)) }, probe)
        }
        Log.i(TAG, "Accelerator for ${spec.fileName}: $best ← $trials")
        prefs.edit().putString(key, best.name).apply()
        return open(OrtConfig(threads, best))
    }

    /** Progress of the two stages that may run concurrently (written from worker threads). */
    private class StageProgress {
        @Volatile var karaoke = 0f
        @Volatile var demucs = 0f
    }

    /** Phones with ≥ 6 GB RAM can hold two models (or two chunks in flight) at once. */
    private val bigMemory: Boolean by lazy {
        val info = android.app.ActivityManager.MemoryInfo()
        applicationContext.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(info)
        info.totalMem >= 5_500_000_000L
    }

    /**
     * The vocal model is the most expensive stage. On CPU, two chunks in flight on half the cores
     * each can beat one chunk on all cores (one inference rarely keeps every core busy). That depends
     * on the phone, so it is measured once and remembered.
     */
    private fun openVocalModel(env: OrtEnvironment, threads: Int, onCalibrating: () -> Unit): Pair<OnnxSpectrogramModel, Int> {
        val (spec, config) = Mdx.VOCALS
        val single = fastestMdx(env, spec, config, threads, onCalibrating)
        if (!bigMemory || threads < 4 || prefs.getString("accel-${spec.fileName}-$threads", null) != Accelerator.CPU.name) {
            return single to 1
        }
        val key = "par-${spec.fileName}-$threads"
        val saved = prefs.getInt(key, 0)
        val inFlight = if (saved > 0) saved else {
            onCalibrating()
            val input = AcceleratorPicker.probeInput(config.tensorSize)
            fun ms(block: () -> Unit): Long { val t0 = System.nanoTime(); block(); return (System.nanoTime() - t0) / 1_000_000 }
            single.predict(input)
            val sequential = ms { single.predict(input); single.predict(input) }
            val parallel = OnnxSpectrogramModel(env, container.models.file(spec), OrtConfig(threads / 2), config).use { half ->
                InferencePool(2).use { pool ->
                    val pair = listOf({ half.predict(input); Unit }, { half.predict(input); Unit })
                    pool.runAll(pair)
                    ms { pool.runAll(pair) }
                }
            }
            val choice = if (parallel < sequential * 0.85) 2 else 1
            Log.i(TAG, "Vocal model: 2 chunks sequential ${sequential}ms vs parallel ${parallel}ms → $choice in flight")
            prefs.edit().putInt(key, choice).apply()
            choice
        }
        if (inFlight == 1) return single to 1
        single.close()
        return OnnxSpectrogramModel(env, container.models.file(spec), OrtConfig(threads / 2), config) to 2
    }

    private fun fastestMdx(env: OrtEnvironment, spec: ModelSpec, config: MdxConfig, threads: Int, onCalibrating: () -> Unit) =
        openFastest(
            spec, threads,
            open = { OnnxSpectrogramModel(env, container.models.file(spec), it, config) },
            probe = { it.predict(AcceleratorPicker.probeInput(config.tensorSize)) },
            onCalibrating = onCalibrating,
        )

    private fun fastestDemucs(env: OrtEnvironment, threads: Int, onCalibrating: () -> Unit) =
        openFastest(
            Demucs.SPEC, threads,
            open = { OnnxWaveformModel(env, container.models.file(Demucs.SPEC), it, Demucs.SEGMENT, Demucs.OUTPUT_ORDER.size) },
            probe = { it.separate(AcceleratorPicker.probeInput(2 * Demucs.SEGMENT)) },
            onCalibrating = onCalibrating,
        )

    private object NullSink : StereoSink {
        override fun write(left: FloatArray, right: FloatArray, offset: Int, count: Int) = Unit
    }

    /** Passes audio through while accumulating its energy. */
    private class MeteringSink(private val inner: StereoSink) : StereoSink {
        var energy = 0.0
            private set
        override fun write(left: FloatArray, right: FloatArray, offset: Int, count: Int) {
            for (i in offset until offset + count) energy += left[i] * left[i] + right[i] * right[i]
            inner.write(left, right, offset, count)
        }
    }

    private fun createEstimators(env: OrtEnvironment, variant: ModelVariant, threads: Int): List<OnnxStemEstimator> {
        val created = mutableListOf<OnnxStemEstimator>()
        try {
            for (stem in ModelVariant.SPLEETER_STEMS) created += OnnxStemEstimator(env, container.models.spleeterFile(stem, variant), threads)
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
        const val PREFS = "engine"
        fun speedKey(engine: EngineType) = "speed-${engine.name}"
        const val TAG = "separation"
        const val SAMPLE_RATE = 44_100
        private const val CHANNEL_ID = "separation"
        private const val MAX_ATTEMPTS = 3
        private val heavyWorkLock = Mutex()
    }
}

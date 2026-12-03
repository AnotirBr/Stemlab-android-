package com.anotir.stemlab.bench

import ai.onnxruntime.OrtEnvironment
import com.anotir.stemlab.dsp.ChunkedWaveformSeparator
import com.anotir.stemlab.dsp.ComplexFft
import com.anotir.stemlab.dsp.BluesteinFft
import com.anotir.stemlab.dsp.HarmonyGenerator
import com.anotir.stemlab.dsp.HarmonyInterval
import com.anotir.stemlab.dsp.HarmonyPlanner
import com.anotir.stemlab.dsp.KeyDetector
import com.anotir.stemlab.dsp.MdxConfig
import com.anotir.stemlab.dsp.MdxSeparator
import com.anotir.stemlab.dsp.StereoSink
import com.anotir.stemlab.dsp.WavReader
import com.anotir.stemlab.dsp.WavStereoSource
import com.anotir.stemlab.dsp.WavWriter
import com.anotir.stemlab.engine.Accelerator
import com.anotir.stemlab.engine.AcceleratorPicker
import com.anotir.stemlab.engine.OnnxSpectrogramModel
import com.anotir.stemlab.engine.OrtConfig
import com.anotir.stemlab.engine.OnnxWaveformModel
import java.io.File
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Offline benchmark of the real separation pipeline on real songs (MUSDB18 excerpts).
 * Usage: bench <modelsDir> <dataDir> <outDir> [modelSuffix, e.g. ".int8"] [full|quick]
 * dataDir contains one folder per track with mixture.wav (and the reference stems for scoring).
 * Prints `BENCH` lines (timings, harmony metrics) that the CI log shows; score.py computes SDR.
 */
fun main(args: Array<String>) {
    val models = File(args[0])
    val data = File(args[1])
    val outRoot = File(args[2]).apply { mkdirs() }
    val suffix = args.getOrElse(3) { "fp32" }.let { if (it == "fp32") "" else it }
    val full = args.getOrElse(4) { "full" } == "full"
    println("BENCH variant='${suffix.ifEmpty { "fp32" }}'")
    val env = OrtEnvironment.getEnvironment()
    val threads = Runtime.getRuntime().availableProcessors()
    println("BENCH threads=$threads")

    if (full) fftMicrobench()

    val vocFtFile = File(models, "UVR-MDX-NET-Voc_FT$suffix.onnx")
    val demucsFile = File(models, "htdemucs_6s_fp16weights$suffix.onnx")
    if (full) latencyBench(env, threads, vocFtFile, demucsFile)

    val ort = OrtConfig(threads)
    val karaFile = File(models, "UVR_MDXNET_KARA_2$suffix.onnx")
    // Models are opened per stage and closed right after, like the app does, to keep memory bounded.
    fun vocFt(block: (OnnxSpectrogramModel) -> Unit) = OnnxSpectrogramModel(env, vocFtFile, ort, MdxConfig.VOC_FT).use(block)
    fun kara(block: (OnnxSpectrogramModel) -> Unit) = OnnxSpectrogramModel(env, karaFile, ort, MdxConfig.KARAOKE_2).use(block)
    fun demucs(block: (OnnxWaveformModel) -> Unit) = OnnxWaveformModel(env, demucsFile, ort, 343_980, 6).use(block)

    val totals = LinkedHashMap<String, Long>()
    var audioMs = 0L
    for (track in data.listFiles()!!.filter { File(it, "mixture.wav").exists() && !it.name.startsWith("_") }.sortedBy { it.name }) {
        val out = File(outRoot, track.name).apply { mkdirs() }
        val mixture = File(track, "mixture.wav")
        val durationMs = WavReader(mixture).use { it.frameCount * 1000 / it.sampleRate }
        audioMs += durationMs
        println("BENCH track=${track.name} durationMs=$durationMs")

        fun timed(name: String, block: () -> Unit) {
            val t0 = System.nanoTime()
            block()
            val ms = (System.nanoTime() - t0) / 1_000_000
            totals[name] = (totals[name] ?: 0) + ms
            println("BENCH   stage=$name ms=$ms rtf=${"%.3f".format(ms.toDouble() / durationMs)}")
        }

        timed("vocft") { vocFt { m -> mdx(m, MdxConfig.VOC_FT, mixture, File(out, "vocals.wav"), File(out, "accompaniment.wav"), denoise = false) } }
        timed("karaoke") { kara { m -> mdx(m, MdxConfig.KARAOKE_2, File(out, "vocals.wav"), File(out, "nonlead.wav"), File(out, "lead.wav"), denoise = false) } }
        timed("demucs_on_instrumental") {
            demucs { m -> demucsRun(m, File(out, "accompaniment.wav"), listOf("drums", "bass", "other", "vocres", "guitar", "piano").map { File(out, "$it.wav") }) }
        }
        if (full) timed("harmony") { harmonyMetrics(track, out) }
    }
    if (full) longTiming(env, threads, File(data, "_long"), File(outRoot, "_long").apply { mkdirs() }, vocFtFile, karaFile, demucsFile)
    println("BENCH total_audio_ms=$audioMs")
    for ((k, v) in totals) println("BENCH total stage=$k ms=$v rtf=${"%.3f".format(v.toDouble() / audioMs)}")
}

private fun mdx(model: OnnxSpectrogramModel, cfg: MdxConfig, input: File, primary: File, secondary: File, denoise: Boolean, parallelism: Int = 1) {
    WavReader(input).use { reader ->
        WavWriter(primary, 44_100).use { p ->
            WavWriter(secondary, 44_100).use { s ->
                MdxSeparator(cfg).run(WavStereoSource(reader), model, p, s, denoise = denoise, parallelism = parallelism)
            }
        }
    }
}

private fun demucsRun(model: OnnxWaveformModel, input: File, outputs: List<File>, parallelism: Int = 1) {
    WavReader(input).use { reader ->
        val writers = outputs.map { WavWriter(it, 44_100) }
        try {
            ChunkedWaveformSeparator(model.segment, outputs.size, overlap = 0.1f)
                .run(WavStereoSource(reader), model, writers.map { it as StereoSink }, parallelism = parallelism)
        } finally {
            writers.forEach { it.close() }
        }
    }
}

/**
 * Wall-clock comparison on a longer track (several chunks), all on the same machine:
 * sequential full-thread runs vs two chunks in flight vs karaoke ‖ Demucs at the same time.
 */
private fun longTiming(env: OrtEnvironment, threads: Int, dir: File, out: File, vocFt: File, kara: File, demucs: File) {
    val mixture = File(dir, "mixture.wav")
    if (!mixture.exists()) return
    val durationMs = WavReader(mixture).use { it.frameCount * 1000 / it.sampleRate }
    val full = OrtConfig(threads)
    val half = OrtConfig(maxOf(1, threads / 2))
    fun t(label: String, block: () -> Unit) {
        val t0 = System.nanoTime(); block()
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("BENCH long durationMs=$durationMs [$label] ms=$ms rtf=${"%.3f".format(ms.toDouble() / durationMs)}")
    }
    val stems = listOf("drums", "bass", "other", "vocres", "guitar", "piano")
    t("vocft p1 threads=$threads") { OnnxSpectrogramModel(env, vocFt, full, MdxConfig.VOC_FT).use { mdx(it, MdxConfig.VOC_FT, mixture, File(out, "vocals.wav"), File(out, "inst.wav"), false) } }
    t("vocft p2 threads=${half.threads}x2") { OnnxSpectrogramModel(env, vocFt, half, MdxConfig.VOC_FT).use { mdx(it, MdxConfig.VOC_FT, mixture, File(out, "v2.wav"), File(out, "i2.wav"), false, parallelism = 2) } }
    t("karaoke p1") { OnnxSpectrogramModel(env, kara, full, MdxConfig.KARAOKE_2).use { mdx(it, MdxConfig.KARAOKE_2, File(out, "vocals.wav"), File(out, "nl.wav"), File(out, "ld.wav"), false) } }
    t("karaoke p2") { OnnxSpectrogramModel(env, kara, half, MdxConfig.KARAOKE_2).use { mdx(it, MdxConfig.KARAOKE_2, File(out, "vocals.wav"), File(out, "nl2.wav"), File(out, "ld2.wav"), false, parallelism = 2) } }
    t("demucs p1") { OnnxWaveformModel(env, demucs, full, 343_980, 6).use { demucsRun(it, File(out, "inst.wav"), stems.map { s -> File(out, "d1_$s.wav") }) } }
    t("demucs p2") { OnnxWaveformModel(env, demucs, half, 343_980, 6).use { demucsRun(it, File(out, "inst.wav"), stems.map { s -> File(out, "d2_$s.wav") }, parallelism = 2) } }
    t("karaoke || demucs (half threads each)") {
        val k = Thread { OnnxSpectrogramModel(env, kara, half, MdxConfig.KARAOKE_2).use { mdx(it, MdxConfig.KARAOKE_2, File(out, "vocals.wav"), File(out, "nl3.wav"), File(out, "ld3.wav"), false) } }
        val d = Thread { OnnxWaveformModel(env, demucs, half, 343_980, 6).use { demucsRun(it, File(out, "inst.wav"), stems.map { s -> File(out, "d3_$s.wav") }) } }
        k.start(); d.start(); k.join(); d.join()
    }
}

/** Same-process A/B of execution settings (machine-to-machine variance is large on CI). */
private fun latencyBench(env: OrtEnvironment, threads: Int, vocFt: File, demucs: File) {
    val variants = listOf(
        "cpu threads=$threads ftz=off" to OrtConfig(threads, Accelerator.CPU, flushDenormals = false),
        "cpu threads=$threads ftz=on" to OrtConfig(threads, Accelerator.CPU, flushDenormals = true),
        "cpu threads=${threads / 2} ftz=on" to OrtConfig(maxOf(1, threads / 2), Accelerator.CPU, flushDenormals = true),
        "xnnpack threads=$threads" to OrtConfig(threads, Accelerator.XNNPACK),
    )
    val mdxInput = AcceleratorPicker.probeInput(MdxConfig.VOC_FT.tensorSize)
    val demucsInput = AcceleratorPicker.probeInput(2 * 343_980)
    for ((label, cfg) in variants) {
        val mdx = runCatching {
            AcceleratorPicker.timeOnce({ OnnxSpectrogramModel(env, vocFt, cfg, MdxConfig.VOC_FT) }) { it.predict(mdxInput) }.first
        }.fold({ "${it}ms" }, { "falhou: ${it.message?.take(80)}" })
        val dem = runCatching {
            AcceleratorPicker.timeOnce({ OnnxWaveformModel(env, demucs, cfg, 343_980, 6) }) { it.separate(demucsInput) }.first
        }.fold({ "${it}ms" }, { "falhou: ${it.message?.take(80)}" })
        println("BENCH latency [$label] vocft_chunk=$mdx demucs_segment=$dem")
    }
    val (best, trials) = AcceleratorPicker.pick(listOf(Accelerator.XNNPACK, Accelerator.NNAPI)) { acc ->
        AcceleratorPicker.timeOnce({ OnnxSpectrogramModel(env, vocFt, OrtConfig(threads, acc), MdxConfig.VOC_FT) }) { it.predict(mdxInput) }
    }
    println("BENCH picker best=$best trials=$trials")
}

private fun fftMicrobench() {
    for (n in listOf(5120, 7680)) {
        for ((name, fft) in listOf("auto" to ComplexFft.of(n), "bluestein" to BluesteinFft(n))) {
            val re = FloatArray(n) { (it % 17) / 17f }
            val im = FloatArray(n)
            repeat(200) { fft.forward(re, im) } // warm-up
            val t0 = System.nanoTime()
            repeat(2000) { fft.forward(re, im) }
            val us = (System.nanoTime() - t0) / 1000.0 / 2000
            println("BENCH fft n=$n impl=$name usPerTransform=${"%.1f".format(us)}")
        }
    }
}

private fun readMono(file: File): FloatArray = WavReader(file).use { r ->
    val n = r.frameCount.toInt()
    val l = FloatArray(n); val rr = FloatArray(n)
    r.read(0, l, rr, 0, n)
    for (i in 0 until n) l[i] = 0.5f * (l[i] + rr[i])
    l
}

/** Harmony quality on the reference vocals and on our separated lead: coverage and interval accuracy. */
private fun harmonyMetrics(track: File, out: File) {
    val accompaniment = File(track, "accompaniment.wav")
    val key = WavReader(accompaniment).use { KeyDetector.detect(WavStereoSource(it)).key }
    println("BENCH   key=${key.displayName}")
    for ((label, file) in listOf("reference" to File(track, "vocals.wav"), "separated_lead" to File(out, "lead.wav"))) {
        if (!file.exists()) continue
        val lead = readMono(file)
        val harmony = HarmonyGenerator.generate(lead, 44_100, key, HarmonyInterval.THIRD_ABOVE)
        WavWriter(File(out, "harmony_$label.wav"), 44_100).use { it.write(harmony, harmony, 0, harmony.size) }

        // Coverage: share of sung 20 ms frames where the harmony is audible (not cut).
        val frame = 882
        val frames = lead.size / frame
        val leadRms = FloatArray(frames) { rms(lead, it * frame, frame) }
        val harmRms = FloatArray(frames) { rms(harmony, it * frame, frame) }
        val ref = leadRms.sortedArray()[(frames * 0.95).toInt().coerceAtMost(frames - 1)]
        val active = (0 until frames).filter { leadRms[it] > ref * 0.15f }
        val covered = active.count { harmRms[it] > leadRms[it] * 0.3f }
        val f0Lead = HarmonyGenerator.analyse(lead, 44_100)
        val f0Harm = HarmonyGenerator.analyse(harmony, 44_100)
        val expected = HarmonyPlanner.ratios(f0Lead, key, HarmonyInterval.THIRD_ABOVE)
        var both = 0
        var correct = 0
        for (i in 0 until minOf(f0Lead.size, f0Harm.size)) {
            if (f0Lead[i] > 0f && f0Harm[i] > 0f && expected[i] > 0f) {
                both++
                val semis = 12f * ln(f0Harm[i] / f0Lead[i]) / ln(2f)
                val want = 12f * ln(expected[i]) / ln(2f)
                if (kotlin.math.abs(semis - want) < 0.5f) correct++
            }
        }
        val voicedLead = f0Lead.count { it > 0f }
        println(
            "BENCH   harmony source=$label activeFrames=${active.size} coverage=${pct(covered, active.size)} " +
                "leadVoiced=${pct(voicedLead, f0Lead.size)} intervalAccuracy=${pct(correct, both)} (frames=$both)",
        )
    }
}

private fun pct(a: Int, b: Int) = if (b == 0) "n/a" else "%.1f%%".format(100.0 * a / b)

private fun rms(x: FloatArray, from: Int, len: Int): Float {
    var s = 0.0
    for (i in from until minOf(x.size, from + len)) s += x[i] * x[i]
    return sqrt(s / len).toFloat()
}

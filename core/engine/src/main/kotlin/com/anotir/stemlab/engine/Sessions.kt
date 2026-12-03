package com.anotir.stemlab.engine

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.providers.NNAPIFlags
import java.io.File
import java.util.EnumSet

/** Where ONNX Runtime executes the graph. */
enum class Accelerator(val label: String) {
    /** ORT's own CPU kernels (MLAS). Always available, the reference for correctness. */
    CPU("CPU"),
    /** Google's XNNPACK CPU kernels, often faster for convolutions on ARM. */
    XNNPACK("XNNPACK"),
    /** Android NNAPI with fp16 relaxation: GPU/DSP/NPU when the phone's drivers support the ops. */
    NNAPI("GPU/NPU (NNAPI)"),
}

data class OrtConfig(
    val threads: Int,
    val accelerator: Accelerator = Accelerator.CPU,
    /** Treat denormal floats as zero: audio nets produce many tiny values that are slow on some CPUs. */
    val flushDenormals: Boolean = true,
)

object Sessions {
    fun create(env: OrtEnvironment, file: File, config: OrtConfig): OrtSession =
        OrtSession.SessionOptions().use { options ->
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setInterOpNumThreads(1)
            if (config.flushDenormals) options.addConfigEntry("session.set_denormal_as_zero", "1")
            when (config.accelerator) {
                Accelerator.CPU -> options.setIntraOpNumThreads(config.threads)
                Accelerator.XNNPACK -> {
                    // XNNPACK has its own thread pool; ORT's must stay at 1 and must not spin.
                    options.setIntraOpNumThreads(1)
                    options.addConfigEntry("session.intra_op.allow_spinning", "0")
                    options.addXnnpack(mapOf("intra_op_num_threads" to config.threads.toString()))
                }
                Accelerator.NNAPI -> {
                    options.setIntraOpNumThreads(config.threads)
                    options.addNnapi(EnumSet.of(NNAPIFlags.USE_FP16, NNAPIFlags.CPU_DISABLED))
                }
            }
            env.createSession(file.absolutePath, options)
        }
}

/**
 * Picks the fastest accelerator for one model on this device, by measurement rather than guesswork.
 * [measure] must open a session with the given accelerator, run a warm-up, time one more run on the
 * same input, close the session and return (milliseconds, output). A candidate is only eligible if its
 * output matches the CPU reference within [tolerance] (relative L2), so fp16 hardware can't silently
 * degrade the separation. Sessions are measured one at a time to keep peak memory low.
 */
object AcceleratorPicker {
    data class Trial(val accelerator: Accelerator, val millis: Long?, val error: Float?, val note: String?) {
        override fun toString() = "${accelerator.name}: " +
            (if (millis != null) "${millis}ms err=${"%.4f".format(error ?: 0f)}" else "indisponível") + (note?.let { " ($it)" } ?: "")
    }

    fun pick(
        candidates: List<Accelerator>,
        tolerance: Float = 0.02f,
        measure: (Accelerator) -> Pair<Long, FloatArray>,
    ): Pair<Accelerator, List<Trial>> {
        val trials = mutableListOf<Trial>()
        var reference: FloatArray? = null
        var best = Accelerator.CPU
        var bestMs = Long.MAX_VALUE
        for (acc in listOf(Accelerator.CPU) + candidates.filter { it != Accelerator.CPU }) {
            try {
                val (ms, out) = measure(acc)
                val err = reference?.let { relativeError(it, out) } ?: 0f
                if (reference == null) reference = out.copyOf()
                val ok = err <= tolerance
                trials += Trial(acc, ms, err, if (ok) null else "saída diferente da CPU")
                if (ok && ms < bestMs) { best = acc; bestMs = ms }
            } catch (e: Throwable) {
                if (acc == Accelerator.CPU) throw e
                trials += Trial(acc, null, null, e.message?.take(120) ?: e.javaClass.simpleName)
            }
        }
        return best to trials
    }

    fun relativeError(a: FloatArray, b: FloatArray): Float {
        var num = 0.0
        var den = 0.0
        for (i in a.indices) {
            val d = (a[i] - b[i]).toDouble()
            num += d * d
            den += a[i].toDouble() * a[i]
        }
        return if (den == 0.0) 0f else kotlin.math.sqrt(num / den).toFloat()
    }

    /** Deterministic test signal for calibration runs. */
    fun probeInput(size: Int): FloatArray = FloatArray(size) { i ->
        (kotlin.math.sin(i * 0.0137) * 0.3 + kotlin.math.sin(i * 0.00071) * 0.2).toFloat()
    }

    /** Opens, warms up, times one run and closes — the [measure] function most callers need. */
    fun <M : AutoCloseable> timeOnce(open: () -> M, run: (M) -> FloatArray): Pair<Long, FloatArray> =
        open().use { model ->
            run(model)
            val t0 = System.nanoTime()
            val out = run(model).copyOf()
            (System.nanoTime() - t0) / 1_000_000 to out
        }
}

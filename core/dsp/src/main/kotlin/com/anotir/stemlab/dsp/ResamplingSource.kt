package com.anotir.stemlab.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Streaming band-limited resampler (windowed-sinc, Blackman window, table lookup with linear
 * interpolation). Anti-aliasing cutoff follows the lower of the two Nyquist frequencies.
 */
class ResamplingSource(
    private val upstream: StereoSource,
    inputRate: Int,
    outputRate: Int,
    private val halfTaps: Int = 24,
) : StereoSource {

    private val ratio = inputRate.toDouble() / outputRate
    private val cutoff = 0.95 * minOf(1.0, outputRate.toDouble() / inputRate)
    private val tableResolution = 512
    private val kernel = FloatArray(halfTaps * tableResolution + 2) { i ->
        val x = i.toDouble() / tableResolution
        if (x >= halfTaps) 0f else {
            val sinc = if (x == 0.0) 1.0 else sin(PI * cutoff * x) / (PI * cutoff * x)
            val w = x / halfTaps // 0..1 from centre to edge
            val blackman = 0.42 + 0.5 * cos(PI * w) + 0.08 * cos(2 * PI * w)
            (cutoff * sinc * blackman).toFloat()
        }
    }

    override val length: Long =
        (upstream.length * outputRate + inputRate - 1) / inputRate

    private var bufL = FloatArray(16384)
    private var bufR = FloatArray(16384)
    private var bufStart = 0L   // input index of buf[0]
    private var bufLen = 0
    private var upstreamDone = false
    private var outPos = 0L

    override fun read(left: FloatArray, right: FloatArray, offset: Int, count: Int): Int {
        var produced = 0
        while (produced < count && outPos < length) {
            val t = outPos * ratio
            val centre = floor(t).toLong()
            val first = centre - halfTaps + 1
            val last = centre + halfTaps
            ensureBuffered(first, last)

            var sl = 0f
            var sr = 0f
            for (j in first..last) {
                val idx = (j - bufStart).toInt()
                if (idx < 0 || idx >= bufLen) continue
                val x = kernelAt(kotlin.math.abs(t - j))
                sl += bufL[idx] * x
                sr += bufR[idx] * x
            }
            left[offset + produced] = sl
            right[offset + produced] = sr
            produced++
            outPos++
        }
        return produced
    }

    private fun kernelAt(distance: Double): Float {
        val p = distance * tableResolution
        val i = p.toInt()
        if (i >= kernel.size - 1) return 0f
        val f = (p - i).toFloat()
        return kernel[i] + (kernel[i + 1] - kernel[i]) * f
    }

    /** Makes sure input indices [first, last] are in the buffer (or known to be past the end). */
    private fun ensureBuffered(first: Long, last: Long) {
        // Drop samples that will never be needed again.
        val drop = (first - bufStart).coerceIn(0L, bufLen.toLong()).toInt()
        if (drop > 0) {
            System.arraycopy(bufL, drop, bufL, 0, bufLen - drop)
            System.arraycopy(bufR, drop, bufR, 0, bufLen - drop)
            bufLen -= drop
            bufStart += drop
        }
        while (!upstreamDone && bufStart + bufLen <= last) {
            if (bufLen == bufL.size) {
                bufL = bufL.copyOf(bufL.size * 2)
                bufR = bufR.copyOf(bufR.size * 2)
            }
            val r = upstream.read(bufL, bufR, bufLen, bufL.size - bufLen)
            if (r <= 0) upstreamDone = true else bufLen += r
        }
    }
}

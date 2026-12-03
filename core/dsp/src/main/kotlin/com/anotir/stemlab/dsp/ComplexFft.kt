package com.anotir.stemlab.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Complex FFT of any length. Radix-2 sizes use [Fft], sizes made of factors 2/3/4/5 (like MDX-Net's
 * 5120 and 7680) use [MixedRadixFft], anything else falls back to Bluestein's chirp-z.
 */
interface ComplexFft {
    val size: Int

    /** In place: X[k] = Σ x[n] e^{-2πikn/N}. */
    fun forward(re: FloatArray, im: FloatArray)

    /** In place, including the 1/N normalisation. */
    fun inverse(re: FloatArray, im: FloatArray)

    companion object {
        fun of(n: Int): ComplexFft = when {
            n and (n - 1) == 0 -> Radix2(Fft(n))
            MixedRadixFft.supports(n) -> MixedRadixFft(n)
            else -> BluesteinFft(n)
        }
    }

    private class Radix2(private val fft: Fft) : ComplexFft {
        override val size get() = fft.size
        override fun forward(re: FloatArray, im: FloatArray) = fft.forward(re, im)
        override fun inverse(re: FloatArray, im: FloatArray) = fft.inverse(re, im)
    }
}

/**
 * Bluestein's algorithm: an N-point DFT as a convolution evaluated with power-of-two FFTs.
 * Needed for MDX-Net's n_fft of 5120 and 7680. Not thread-safe (scratch buffers).
 */
class BluesteinFft(override val size: Int) : ComplexFft {
    private val m: Int = Integer.highestOneBit(2 * size - 1).let { if (it < 2 * size - 1) it * 2 else it }
    private val fft = Fft(m)
    private val chirpRe = FloatArray(size)
    private val chirpIm = FloatArray(size)
    private val kernelRe = FloatArray(m)
    private val kernelIm = FloatArray(m)
    private val aRe = FloatArray(m)
    private val aIm = FloatArray(m)

    init {
        for (n in 0 until size) {
            // n² mod 2N keeps the angle exact for large n.
            val k = (n.toLong() * n) % (2L * size)
            val angle = PI * k / size
            chirpRe[n] = cos(angle).toFloat()
            chirpIm[n] = -sin(angle).toFloat()   // w[n] = e^{-iπn²/N}
        }
        // Kernel b[n] = conj(w[n]) for n in (−N, N), wrapped into length m.
        kernelRe[0] = chirpRe[0]; kernelIm[0] = -chirpIm[0]
        for (n in 1 until size) {
            kernelRe[n] = chirpRe[n]; kernelIm[n] = -chirpIm[n]
            kernelRe[m - n] = chirpRe[n]; kernelIm[m - n] = -chirpIm[n]
        }
        fft.forward(kernelRe, kernelIm)
    }

    override fun forward(re: FloatArray, im: FloatArray) {
        aRe.fill(0f); aIm.fill(0f)
        for (n in 0 until size) {
            val xr = re[n]; val xi = im[n]
            val wr = chirpRe[n]; val wi = chirpIm[n]
            aRe[n] = xr * wr - xi * wi
            aIm[n] = xr * wi + xi * wr
        }
        fft.forward(aRe, aIm)
        for (k in 0 until m) {
            val ar = aRe[k]; val ai = aIm[k]
            val br = kernelRe[k]; val bi = kernelIm[k]
            aRe[k] = ar * br - ai * bi
            aIm[k] = ar * bi + ai * br
        }
        fft.inverse(aRe, aIm)
        for (k in 0 until size) {
            val cr = aRe[k]; val ci = aIm[k]
            val wr = chirpRe[k]; val wi = chirpIm[k]
            re[k] = cr * wr - ci * wi
            im[k] = cr * wi + ci * wr
        }
    }

    override fun inverse(re: FloatArray, im: FloatArray) {
        // ifft(x) = conj(fft(conj(x))) / N
        for (i in 0 until size) im[i] = -im[i]
        forward(re, im)
        val s = 1f / size
        for (i in 0 until size) {
            re[i] *= s
            im[i] = -im[i] * s
        }
    }
}

/**
 * Recursive decimation-in-time FFT for sizes whose prime factors are 2, 3 and 5.
 * About 8× less work than Bluestein for n = 7680 (one 7680-point pass instead of three 16384-point ones).
 * Not thread-safe (scratch buffers).
 */
class MixedRadixFft(override val size: Int) : ComplexFft {
    private val factors: IntArray = factorize(size) ?: throw IllegalArgumentException("Unsupported size $size")
    private val cosT = FloatArray(size) { cos(2.0 * PI * it / size).toFloat() }
    private val sinT = FloatArray(size) { -sin(2.0 * PI * it / size).toFloat() } // e^{-2πik/N}
    private val srcRe = FloatArray(size)
    private val srcIm = FloatArray(size)
    private val maxRadix = factors.max()
    private val tRe = FloatArray(maxRadix)
    private val tIm = FloatArray(maxRadix)

    override fun forward(re: FloatArray, im: FloatArray) {
        System.arraycopy(re, 0, srcRe, 0, size)
        System.arraycopy(im, 0, srcIm, 0, size)
        step(0, 1, re, im, 0, size, 0)
    }

    override fun inverse(re: FloatArray, im: FloatArray) {
        for (i in 0 until size) im[i] = -im[i]
        forward(re, im)
        val s = 1f / size
        for (i in 0 until size) {
            re[i] *= s
            im[i] = -im[i] * s
        }
    }

    /**
     * FFT of the length-[n] subsequence srcRe/srcIm[inOff + k·stride] into out[outOff until outOff + n].
     */
    private fun step(inOff: Int, stride: Int, outRe: FloatArray, outIm: FloatArray, outOff: Int, n: Int, level: Int) {
        if (n == 1) {
            outRe[outOff] = srcRe[inOff]
            outIm[outOff] = srcIm[inOff]
            return
        }
        val p = factors[level]
        val m = n / p
        for (j in 0 until p) step(inOff + j * stride, stride * p, outRe, outIm, outOff + j * m, m, level + 1)

        val twStep = size / n           // W_n^t = W_N^{t·size/n}
        val pStep = size / p            // W_p^u = W_N^{u·size/p}
        for (k in 0 until m) {
            // Twiddle each sub-transform's k-th output by W_n^{j·k}.
            for (j in 0 until p) {
                val idx = outOff + j * m + k
                val xr = outRe[idx]; val xi = outIm[idx]
                val t = (j * k * twStep) % size
                val wr = cosT[t]; val wi = sinT[t]
                tRe[j] = xr * wr - xi * wi
                tIm[j] = xr * wi + xi * wr
            }
            // Size-p DFT across j.
            for (q in 0 until p) {
                var sr = 0f; var si = 0f
                for (j in 0 until p) {
                    val t = (j * q * pStep) % size
                    val wr = cosT[t]; val wi = sinT[t]
                    sr += tRe[j] * wr - tIm[j] * wi
                    si += tRe[j] * wi + tIm[j] * wr
                }
                val o = outOff + q * m + k
                outRe[o] = sr
                outIm[o] = si
            }
        }
    }

    companion object {
        fun supports(n: Int) = n > 1 && factorize(n) != null

        /** Factors in 4, 2, 3, 5 (largest power-of-four first), or null if another prime divides n. */
        private fun factorize(n: Int): IntArray? {
            var r = n
            val out = ArrayList<Int>()
            while (r % 4 == 0) { out += 4; r /= 4 }
            for (p in intArrayOf(2, 3, 5)) while (r % p == 0) { out += p; r /= p }
            return if (r == 1) out.toIntArray() else null
        }
    }
}

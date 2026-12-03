package com.anotir.stemlab.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Complex FFT of any length. Radix-2 sizes use [Fft]; other sizes use Bluestein's chirp-z. */
interface ComplexFft {
    val size: Int

    /** In place: X[k] = Σ x[n] e^{-2πikn/N}. */
    fun forward(re: FloatArray, im: FloatArray)

    /** In place, including the 1/N normalisation. */
    fun inverse(re: FloatArray, im: FloatArray)

    companion object {
        fun of(n: Int): ComplexFft =
            if (n and (n - 1) == 0) Radix2(Fft(n)) else BluesteinFft(n)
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

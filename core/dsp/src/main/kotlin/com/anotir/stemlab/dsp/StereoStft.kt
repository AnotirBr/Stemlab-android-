package com.anotir.stemlab.dsp

import kotlin.math.PI
import kotlin.math.cos

/**
 * Stereo short-time Fourier transform that processes both channels with a single complex FFT
 * (z = left + i·right) and splits the Hermitian halves afterwards. This halves the FFT cost
 * compared to transforming the channels separately.
 *
 * Not thread-safe: holds scratch buffers. Create one per worker thread.
 */
class StereoStft(val frameSize: Int) {
    val bins = frameSize / 2 + 1
    private val fft = Fft(frameSize)
    private val re = FloatArray(frameSize)
    private val im = FloatArray(frameSize)

    /** Periodic Hann window (NOT the symmetric variant): w[n] = 0.5 − 0.5·cos(2πn/N). */
    val window = FloatArray(frameSize) { (0.5 - 0.5 * cos(2.0 * PI * it / frameSize)).toFloat() }

    /**
     * Windows and transforms one stereo frame.
     *
     * @param left/right source signal; samples are read from [offset] until [offset] + frameSize.
     * @param outL/outR interleaved complex output (re, im) of length 2·[bins], written at [outOffset].
     */
    fun forward(
        left: FloatArray, right: FloatArray, offset: Int,
        outL: FloatArray, outR: FloatArray, outOffset: Int,
    ) {
        for (n in 0 until frameSize) {
            val w = window[n]
            re[n] = left[offset + n] * w
            im[n] = right[offset + n] * w
        }
        fft.forward(re, im)
        for (k in 0 until bins) {
            val nk = (frameSize - k) and (frameSize - 1)
            val a = re[k]; val b = im[k]
            val c = re[nk]; val d = im[nk]
            val o = outOffset + 2 * k
            outL[o] = 0.5f * (a + c)
            outL[o + 1] = 0.5f * (b - d)
            outR[o] = 0.5f * (b + d)
            outR[o + 1] = 0.5f * (c - a)
        }
    }

    /**
     * Inverse-transforms one stereo frame from half spectra, applies the synthesis window and
     * overlap-adds into [accL]/[accR] at [accOffset].
     */
    fun inverseAdd(
        specL: FloatArray, specR: FloatArray, specOffset: Int,
        accL: FloatArray, accR: FloatArray, accOffset: Int,
    ) {
        // Z[k] = L[k] + i·R[k]; for k > N/2 use Hermitian symmetry of each real channel.
        for (k in 0 until bins) {
            val o = specOffset + 2 * k
            re[k] = specL[o] - specR[o + 1]
            im[k] = specL[o + 1] + specR[o]
        }
        for (k in bins until frameSize) {
            val o = specOffset + 2 * (frameSize - k)
            // conj(L) + i·conj(R) = (Lr − i·Li) + i·(Rr − i·Ri) = (Lr + Ri) + i·(Rr − Li)
            re[k] = specL[o] + specR[o + 1]
            im[k] = specR[o] - specL[o + 1]
        }
        fft.inverse(re, im)
        for (n in 0 until frameSize) {
            val w = window[n]
            accL[accOffset + n] += re[n] * w
            accR[accOffset + n] += im[n] * w
        }
    }

    /** Sum of squared windows for each hop phase; used to normalise weighted overlap-add. */
    fun windowSumSquare(hop: Int): FloatArray {
        require(frameSize % hop == 0) { "frameSize must be a multiple of hop" }
        return FloatArray(hop) { r ->
            var s = 0f
            var k = r
            while (k < frameSize) {
                s += window[k] * window[k]
                k += hop
            }
            s
        }
    }
}

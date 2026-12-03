package com.anotir.stemlab.dsp

import kotlin.math.PI
import kotlin.math.cos

/**
 * Spectrogram geometry of an MDX-Net (UVR) model.
 * Input/output tensor: `[1, 4, dimF, dimT]` with channels (L.re, L.im, R.re, R.im).
 */
data class MdxConfig(
    val nFft: Int,
    val dimF: Int,
    val dimT: Int,
    val hop: Int = 1024,
    /** UVR's per-model output gain correction. */
    val compensate: Float = 1f,
) {
    val bins: Int get() = nFft / 2 + 1
    val chunkSize: Int get() = hop * (dimT - 1)
    val trim: Int get() = nFft / 2
    val genSize: Int get() = chunkSize - 2 * trim
    val tensorSize: Int get() = 4 * dimF * dimT

    init {
        require(dimF <= bins) { "dimF $dimF > bins $bins" }
        require(genSize > 0) { "Chunk too small for n_fft" }
    }

    companion object {
        /** UVR-MDX-NET-Voc_FT: primary = vocals. */
        val VOC_FT = MdxConfig(nFft = 7680, dimF = 3072, dimT = 256, compensate = 1.021f)
        /** UVR_MDXNET_KARA_2: primary = everything except the lead vocal. */
        val KARAOKE_2 = MdxConfig(nFft = 5120, dimF = 2048, dimT = 256, compensate = 1.035f)
    }
}

/** An MDX-Net network: spectrogram tensor in, estimated primary-stem spectrogram out (same layout). */
fun interface SpectrogramModel {
    fun predict(input: FloatArray): FloatArray
}

/**
 * Runs an MDX-Net model exactly like UVR's `demix`: chunks of `hop·(dimT−1)` samples whose
 * `n_fft/2` edges are discarded (so neighbouring chunks never show seams), torch-style centred STFT
 * with reflect padding, optional "denoise" (average of f(x) and −f(−x), which cancels model noise),
 * and the model's compensation gain.
 *
 * Writes the primary stem and, optionally, the secondary stem (= input − primary).
 */
class MdxSeparator(private val config: MdxConfig) {
    private val n = config.nFft
    private val hop = config.hop
    private val dimF = config.dimF
    private val dimT = config.dimT
    private val fft = ComplexFft.of(n)
    private val window = FloatArray(n) { (0.5 - 0.5 * cos(2.0 * PI * it / n)).toFloat() }
    private val re = FloatArray(n)
    private val im = FloatArray(n)

    fun chunkCount(length: Long): Int =
        if (length <= 0) 0 else ((length + config.genSize - 1) / config.genSize).toInt()

    fun run(
        source: StereoSource,
        model: SpectrogramModel,
        primary: StereoSink,
        secondary: StereoSink? = null,
        denoise: Boolean = false,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ) {
        val length = source.length
        val total = chunkCount(length)
        if (total == 0) return
        val chunk = config.chunkSize
        val trim = config.trim
        val gen = config.genSize
        val keep = chunk - gen // == 2·trim

        val winL = FloatArray(chunk)
        val winR = FloatArray(chunk)
        val padded = n / 2
        val padL = FloatArray(chunk + 2 * padded)
        val padR = FloatArray(chunk + 2 * padded)
        val tensor = FloatArray(config.tensorSize)
        val negated = if (denoise) FloatArray(config.tensorSize) else null
        val estimate = FloatArray(config.tensorSize)
        val olaL = FloatArray(chunk + n)
        val olaR = FloatArray(chunk + n)
        val envelope = FloatArray(chunk + n)
        val outL = FloatArray(gen)
        val outR = FloatArray(gen)
        val secL = FloatArray(gen)
        val secR = FloatArray(gen)

        // Window 0 covers [−trim, chunk − trim) of the song.
        winL.fill(0f, 0, trim); winR.fill(0f, 0, trim)
        fill(source, winL, winR, trim, chunk - trim)

        var emitted = 0L
        for (c in 0 until total) {
            if (isCancelled()) throw SeparationCancelledException()

            // --- STFT (torch.stft center=True, reflect padding) ---
            System.arraycopy(winL, 0, padL, padded, chunk)
            System.arraycopy(winR, 0, padR, padded, chunk)
            for (j in 1..padded) {
                padL[padded - j] = winL[j.coerceAtMost(chunk - 1)]
                padR[padded - j] = winR[j.coerceAtMost(chunk - 1)]
                padL[padded + chunk - 1 + j] = winL[(chunk - 1 - j).coerceAtLeast(0)]
                padR[padded + chunk - 1 + j] = winR[(chunk - 1 - j).coerceAtLeast(0)]
            }
            val plane = dimF * dimT
            for (t in 0 until dimT) {
                val off = t * hop
                for (i in 0 until n) {
                    val w = window[i]
                    re[i] = padL[off + i] * w
                    im[i] = padR[off + i] * w
                }
                fft.forward(re, im)
                for (k in 0 until dimF) {
                    val idx0 = k * dimT + t
                    if (k < zeroedBins) {
                        // UVR zeroes the lowest bins before inference (DC/sub-bass rumble confuses the nets).
                        tensor[idx0] = 0f; tensor[plane + idx0] = 0f; tensor[2 * plane + idx0] = 0f; tensor[3 * plane + idx0] = 0f
                        continue
                    }
                    val nk = if (k == 0) 0 else n - k
                    val a = re[k]; val b = im[k]; val cc = re[nk]; val d = im[nk]
                    val idx = k * dimT + t
                    tensor[idx] = 0.5f * (a + cc)               // L.re
                    tensor[plane + idx] = 0.5f * (b - d)        // L.im
                    tensor[2 * plane + idx] = 0.5f * (b + d)    // R.re
                    tensor[3 * plane + idx] = 0.5f * (cc - a)   // R.im
                }
            }

            // --- Model (optionally denoised) ---
            System.arraycopy(model.predict(tensor), 0, estimate, 0, config.tensorSize)
            if (negated != null) {
                for (i in tensor.indices) negated[i] = -tensor[i]
                val neg = model.predict(negated)
                for (i in estimate.indices) estimate[i] = 0.5f * (estimate[i] - neg[i])
            }

            // --- iSTFT (centre, window² envelope) ---
            olaL.fill(0f); olaR.fill(0f); envelope.fill(0f)
            for (t in 0 until dimT) {
                for (k in 0 until n) { re[k] = 0f; im[k] = 0f }
                for (k in 0 until dimF) {
                    val idx = k * dimT + t
                    val lr = estimate[idx]; val li = estimate[plane + idx]
                    val rr = estimate[2 * plane + idx]; val ri = estimate[3 * plane + idx]
                    // Z[k] = L + iR ; Z[N−k] = conj(L) + i·conj(R)
                    re[k] = lr - ri
                    im[k] = li + rr
                    if (k != 0) {
                        re[n - k] = lr + ri
                        im[n - k] = rr - li
                    }
                }
                fft.inverse(re, im)
                val off = t * hop
                for (i in 0 until n) {
                    val w = window[i]
                    olaL[off + i] += re[i] * w
                    olaR[off + i] += im[i] * w
                    envelope[off + i] += w * w
                }
            }

            // Centre of the chunk: samples [trim, trim + gen) of the window ↔ padded index + n/2.
            val count = minOf(gen.toLong(), length - emitted).toInt()
            val g = config.compensate
            for (i in 0 until count) {
                val p = padded + trim + i
                val e = envelope[p].let { if (it > 1e-8f) 1f / it else 0f }
                outL[i] = olaL[p] * e * g
                outR[i] = olaR[p] * e * g
                secL[i] = winL[trim + i] - outL[i]
                secR[i] = winR[trim + i] - outR[i]
            }
            primary.write(outL, outR, 0, count)
            secondary?.write(secL, secR, 0, count)
            emitted += count

            // Slide the input window by gen samples.
            System.arraycopy(winL, gen, winL, 0, keep)
            System.arraycopy(winR, gen, winR, 0, keep)
            fill(source, winL, winR, keep, gen)
            onProgress(c + 1, total)
        }
        check(emitted == length) { "Emitted $emitted samples, expected $length" }
    }

    var zeroLowBins = true
    private val zeroedBins get() = if (zeroLowBins) 3 else 0

    private fun fill(source: StereoSource, l: FloatArray, r: FloatArray, at: Int, count: Int) {
        var got = 0
        while (got < count) {
            val k = source.read(l, r, at + got, count - got)
            if (k <= 0) break
            got += k
        }
        if (got < count) {
            l.fill(0f, at + got, at + count)
            r.fill(0f, at + got, at + count)
        }
    }
}

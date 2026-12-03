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
        /** Chunks inferred concurrently (the model must be thread-safe when > 1). */
        parallelism: Int = 1,
    ) {
        val length = source.length
        val total = chunkCount(length)
        if (total == 0) return
        val chunk = config.chunkSize
        val trim = config.trim
        val gen = config.genSize
        val keep = chunk - gen // == 2·trim
        val slots = List(parallelism.coerceIn(1, total)) { Slot(chunk, config.tensorSize) }

        val winL = FloatArray(chunk)
        val winR = FloatArray(chunk)
        val padded = n / 2
        val padL = FloatArray(chunk + 2 * padded)
        val padR = FloatArray(chunk + 2 * padded)
        val olaL = FloatArray(chunk + n)
        val olaR = FloatArray(chunk + n)
        val envelope = FloatArray(chunk + n)
        val outL = FloatArray(gen)
        val outR = FloatArray(gen)
        val secL = FloatArray(gen)
        val secR = FloatArray(gen)
        val plane = dimF * dimT

        // Window 0 covers [−trim, chunk − trim) of the song.
        winL.fill(0f, 0, trim); winR.fill(0f, 0, trim)
        fill(source, winL, winR, trim, chunk - trim)

        var emitted = 0L
        var c = 0
        InferencePool(slots.size).use { pool ->
            while (c < total) {
                if (isCancelled()) throw SeparationCancelledException()
                val batch = minOf(slots.size, total - c)

                // 1) STFT of the next `batch` windows (sequential: shares FFT scratch), sliding as we go.
                for (b in 0 until batch) {
                    val slot = slots[b]
                    System.arraycopy(winL, 0, slot.winL, 0, chunk)
                    System.arraycopy(winR, 0, slot.winR, 0, chunk)
                    slot.silent = skipSilence && isSilent(winL, winR)
                    if (!slot.silent) stft(slot.winL, slot.winR, padL, padR, slot.tensor)
                    System.arraycopy(winL, gen, winL, 0, keep)
                    System.arraycopy(winR, gen, winR, 0, keep)
                    fill(source, winL, winR, keep, gen)
                }

                // 2) Inference, concurrently across slots.
                pool.runAll(
                    (0 until batch).map { b ->
                        {
                            val slot = slots[b]
                            if (slot.silent) {
                                slot.estimate.fill(0f)
                            } else {
                                System.arraycopy(model.predict(slot.tensor), 0, slot.estimate, 0, config.tensorSize)
                                if (denoise) {
                                    for (i in slot.tensor.indices) slot.tensor[i] = -slot.tensor[i]
                                    val neg = model.predict(slot.tensor)
                                    for (i in slot.estimate.indices) slot.estimate[i] = 0.5f * (slot.estimate[i] - neg[i])
                                }
                            }
                        }
                    },
                )

                // 3) iSTFT and output, in order.
                for (b in 0 until batch) {
                    val slot = slots[b]
                    val count = minOf(gen.toLong(), length - emitted).toInt()
                    if (slot.silent) {
                        outL.fill(0f, 0, count); outR.fill(0f, 0, count)
                    } else {
                        istft(slot.estimate, plane, olaL, olaR, envelope)
                        val g = config.compensate
                        for (i in 0 until count) {
                            val p = padded + trim + i
                            val e = envelope[p].let { if (it > 1e-8f) 1f / it else 0f }
                            outL[i] = olaL[p] * e * g
                            outR[i] = olaR[p] * e * g
                        }
                    }
                    for (i in 0 until count) {
                        secL[i] = slot.winL[trim + i] - outL[i]
                        secR[i] = slot.winR[trim + i] - outR[i]
                    }
                    primary.write(outL, outR, 0, count)
                    secondary?.write(secL, secR, 0, count)
                    emitted += count
                }
                c += batch
                onProgress(c, total)
            }
        }
        check(emitted == length) { "Emitted $emitted samples, expected $length" }
    }

    private class Slot(chunk: Int, tensorSize: Int) {
        val winL = FloatArray(chunk)
        val winR = FloatArray(chunk)
        val tensor = FloatArray(tensorSize)
        val estimate = FloatArray(tensorSize)
        var silent = false
    }

    /** Chunks whose peak stays below [silenceThreshold] (e.g. instrumental passages in a vocal stem) skip inference. */
    var skipSilence = true

    /** Peak level treated as silence; 1e-4 ≈ −80 dBFS. Raise it for inputs that are already a separated stem. */
    var silenceThreshold = 1e-4f

    private fun isSilent(l: FloatArray, r: FloatArray): Boolean {
        val t = silenceThreshold
        for (i in l.indices) if (l[i] > t || l[i] < -t || r[i] > t || r[i] < -t) return false
        return true
    }

    /** torch.stft(center=True, reflect padding), bins [0, dimF) packed as (L.re, L.im, R.re, R.im). */
    private fun stft(winL: FloatArray, winR: FloatArray, padL: FloatArray, padR: FloatArray, tensor: FloatArray) {
        val chunk = winL.size
        val padded = n / 2
        val plane = dimF * dimT
        System.arraycopy(winL, 0, padL, padded, chunk)
        System.arraycopy(winR, 0, padR, padded, chunk)
        for (j in 1..padded) {
            padL[padded - j] = winL[j.coerceAtMost(chunk - 1)]
            padR[padded - j] = winR[j.coerceAtMost(chunk - 1)]
            padL[padded + chunk - 1 + j] = winL[(chunk - 1 - j).coerceAtLeast(0)]
            padR[padded + chunk - 1 + j] = winR[(chunk - 1 - j).coerceAtLeast(0)]
        }
        for (t in 0 until dimT) {
            val off = t * hop
            for (i in 0 until n) {
                val w = window[i]
                re[i] = padL[off + i] * w
                im[i] = padR[off + i] * w
            }
            fft.forward(re, im)
            for (k in 0 until dimF) {
                val idx = k * dimT + t
                if (k < zeroedBins) {
                    // UVR zeroes the lowest bins before inference (DC/sub-bass rumble confuses the nets).
                    tensor[idx] = 0f; tensor[plane + idx] = 0f; tensor[2 * plane + idx] = 0f; tensor[3 * plane + idx] = 0f
                    continue
                }
                val nk = if (k == 0) 0 else n - k
                val a = re[k]; val b = im[k]; val cc = re[nk]; val d = im[nk]
                tensor[idx] = 0.5f * (a + cc)               // L.re
                tensor[plane + idx] = 0.5f * (b - d)        // L.im
                tensor[2 * plane + idx] = 0.5f * (b + d)    // R.re
                tensor[3 * plane + idx] = 0.5f * (cc - a)   // R.im
            }
        }
    }

    /** Inverse of [stft] with overlap-add; fills [olaL]/[olaR] and the window² [envelope]. */
    private fun istft(estimate: FloatArray, plane: Int, olaL: FloatArray, olaR: FloatArray, envelope: FloatArray) {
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

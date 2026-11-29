package com.anotir.stemlab.dsp

/**
 * Geometry of the spectrogram the separation network expects.
 * Defaults match Deezer Spleeter (44.1 kHz, 4096/1024 STFT, 512 frames × 1024 bins per split).
 */
data class SeparationConfig(
    val frameSize: Int = 4096,
    val hop: Int = 1024,
    val framesPerBlock: Int = 512,
    val modelBins: Int = 1024,
) {
    init {
        require(frameSize % hop == 0)
        require(modelBins <= frameSize / 2 + 1)
    }

    /** Leading zero padding so the first real sample gets full overlap-add coverage. */
    val padding: Int get() = frameSize - hop
    val samplesPerBlock: Int get() = framesPerBlock * hop
    val modelInputSize: Int get() = 2 * framesPerBlock * modelBins

    fun blockCount(length: Long): Int {
        if (length <= 0) return 0
        val frames = (length - 1 + padding) / hop + 1
        return ((frames + framesPerBlock - 1) / framesPerBlock).toInt()
    }

    companion object {
        val SPLEETER = SeparationConfig()
    }
}

/**
 * Estimates the magnitude spectrogram of one stem.
 *
 * Input and output layout is `[channel=2][frame=framesPerBlock][bin=modelBins]`, row-major,
 * i.e. exactly the `[2, 1, 512, 1024]` tensor the Spleeter ONNX graphs consume.
 */
fun interface StemEstimator {
    fun estimate(magnitude: FloatArray): FloatArray
}

/** Thrown when [SeparationEngine.run] is cancelled through its `isCancelled` hook. */
class SeparationCancelledException : RuntimeException("Separation cancelled")

/**
 * Streaming source-separation engine.
 *
 * Reads the mixture block by block (never holding the full song in memory), estimates every stem
 * with its [StemEstimator], builds soft ratio (Wiener-like) masks that sum to one across stems,
 * applies them to the complex mixture STFT (keeping the original phase) and resynthesises each stem
 * with weighted overlap-add. Because masks sum to one, the stems add back up to the original mix.
 */
class SeparationEngine(
    private val config: SeparationConfig = SeparationConfig.SPLEETER,
) {
    private val stft = StereoStft(config.frameSize)
    private val windowSum = stft.windowSumSquare(config.hop)

    /**
     * @param onProgress called after each block with (completedBlocks, totalBlocks)
     * @param isCancelled polled between blocks/stems; throws [SeparationCancelledException]
     */
    fun run(
        source: StereoSource,
        estimators: List<StemEstimator>,
        sinks: List<StereoSink>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ) {
        require(estimators.isNotEmpty() && estimators.size == sinks.size)
        val length = source.length
        val totalBlocks = config.blockCount(length)
        if (totalBlocks == 0) return

        val n = config.frameSize
        val hop = config.hop
        val frames = config.framesPerBlock
        val modelBins = config.modelBins
        val bins = stft.bins
        val pad = config.padding
        val span = config.samplesPerBlock + pad
        val stems = estimators.size
        val specStride = 2 * bins

        val inL = FloatArray(span)
        val inR = FloatArray(span)
        val specL = FloatArray(frames * specStride)
        val specR = FloatArray(frames * specStride)
        val magnitude = FloatArray(config.modelInputSize)
        val estimates = arrayOfNulls<FloatArray>(stems)
        val masks = Array(stems) { FloatArray(config.modelInputSize) }
        val highMask = Array(stems) { FloatArray(2 * frames) }
        val maskedL = FloatArray(specStride)
        val maskedR = FloatArray(specStride)
        val accL = Array(stems) { FloatArray(span) }
        val accR = Array(stems) { FloatArray(span) }
        val outL = FloatArray(config.samplesPerBlock)
        val outR = FloatArray(config.samplesPerBlock)

        var emitted = 0L      // original samples already written to sinks
        var paddedPos = 0L    // padded-signal index of inL[0]

        for (block in 0 until totalBlocks) {
            if (isCancelled()) throw SeparationCancelledException()

            // 1) Slide the input window: keep the last `pad` samples, read samplesPerBlock new ones.
            if (block == 0) {
                inL.fill(0f, 0, pad); inR.fill(0f, 0, pad)
            } else {
                System.arraycopy(inL, config.samplesPerBlock, inL, 0, pad)
                System.arraycopy(inR, config.samplesPerBlock, inR, 0, pad)
            }
            var filled = 0
            while (filled < config.samplesPerBlock) {
                val r = source.read(inL, inR, pad + filled, config.samplesPerBlock - filled)
                if (r <= 0) break
                filled += r
            }
            if (filled < config.samplesPerBlock) {
                inL.fill(0f, pad + filled, span); inR.fill(0f, pad + filled, span)
            }

            // 2) Analysis STFT + model input magnitudes.
            for (f in 0 until frames) {
                stft.forward(inL, inR, f * hop, specL, specR, f * specStride)
                val baseL = f * modelBins
                val baseR = (frames + f) * modelBins
                val so = f * specStride
                for (k in 0 until modelBins) {
                    val o = so + 2 * k
                    magnitude[baseL + k] = hypot(specL[o], specL[o + 1])
                    magnitude[baseR + k] = hypot(specR[o], specR[o + 1])
                }
            }

            // 3) Run every stem estimator.
            for (s in 0 until stems) {
                if (isCancelled()) throw SeparationCancelledException()
                val est = estimators[s].estimate(magnitude)
                require(est.size >= config.modelInputSize) { "Estimator $s returned ${est.size} values" }
                estimates[s] = est
            }

            // 4) Soft ratio masks: (e_s² + ε/S) / (Σ e² + ε). High bins use the per-frame mean mask.
            val eps = 1e-10f
            val epsPerStem = eps / stems
            for (row in 0 until 2 * frames) {
                val base = row * modelBins
                for (s in 0 until stems) highMask[s][row] = 0f
                for (k in 0 until modelBins) {
                    val i = base + k
                    var denom = eps
                    for (s in 0 until stems) {
                        val e = estimates[s]!![i]
                        denom += e * e
                    }
                    for (s in 0 until stems) {
                        val e = estimates[s]!![i]
                        val m = (e * e + epsPerStem) / denom
                        masks[s][i] = m
                        highMask[s][row] += m
                    }
                }
                for (s in 0 until stems) highMask[s][row] /= modelBins
            }

            // 5) Mask the complex mixture and overlap-add each stem.
            for (s in 0 until stems) {
                val aL = accL[s]; val aR = accR[s]
                if (block == 0) {
                    aL.fill(0f); aR.fill(0f)
                } else {
                    System.arraycopy(aL, config.samplesPerBlock, aL, 0, pad)
                    System.arraycopy(aR, config.samplesPerBlock, aR, 0, pad)
                    aL.fill(0f, pad, span); aR.fill(0f, pad, span)
                }
                val mask = masks[s]
                for (f in 0 until frames) {
                    val so = f * specStride
                    val rowL = f * modelBins
                    val rowR = (frames + f) * modelBins
                    val hiL = highMask[s][f]
                    val hiR = highMask[s][frames + f]
                    for (k in 0 until bins) {
                        val mL: Float
                        val mR: Float
                        if (k < modelBins) {
                            mL = mask[rowL + k]; mR = mask[rowR + k]
                        } else {
                            mL = hiL; mR = hiR
                        }
                        val o = 2 * k
                        maskedL[o] = specL[so + o] * mL
                        maskedL[o + 1] = specL[so + o + 1] * mL
                        maskedR[o] = specR[so + o] * mR
                        maskedR[o + 1] = specR[so + o + 1] * mR
                    }
                    stft.inverseAdd(maskedL, maskedR, 0, aL, aR, f * hop)
                }

                // 6) Samples [0, samplesPerBlock) of the accumulator are final; emit the real ones.
                val blockStart = paddedPos
                val firstValid = maxOf(0L, pad - blockStart).toInt()
                val lastExclusive = minOf(
                    config.samplesPerBlock.toLong(),
                    length + pad - blockStart,
                ).toInt()
                val count = lastExclusive - firstValid
                if (count > 0) {
                    for (i in 0 until count) {
                        val idx = firstValid + i
                        val g = 1f / windowSum[((blockStart + idx) % hop).toInt()]
                        outL[i] = aL[idx] * g
                        outR[i] = aR[idx] * g
                    }
                    sinks[s].write(outL, outR, 0, count)
                    if (s == stems - 1) emitted += count
                }
            }

            paddedPos += config.samplesPerBlock
            onProgress(block + 1, totalBlocks)
        }
        check(emitted == length) { "Emitted $emitted samples, expected $length" }
    }

    private fun hypot(a: Float, b: Float): Float = kotlin.math.sqrt(a * a + b * b)
}

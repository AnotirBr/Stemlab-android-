package com.anotir.stemlab.dsp

/**
 * A waveform-domain separation network such as HT-Demucs.
 *
 * Input layout `[channel=2][segment]`; output layout `[stem][channel=2][segment]`, both row-major.
 * The returned array may be reused by the implementation between calls.
 */
fun interface WaveformModel {
    fun separate(input: FloatArray): FloatArray
}

/**
 * Streams a song through a fixed-length waveform model, exactly like Demucs' `apply_model(split=True)`:
 * overlapping segments (25 % by default) are cross-faded with a triangular transition window and
 * normalised by the summed weights, which removes seams at segment boundaries.
 *
 * Memory use is O(segment × stems) regardless of song length.
 */
class ChunkedWaveformSeparator(
    private val segment: Int,
    private val stems: Int,
    overlap: Float = 0.25f,
) {
    val stride: Int = ((1f - overlap) * segment).toInt().coerceIn(1, segment)

    /** Demucs transition weights: 1..S/2 then S−S/2..1, scaled to a maximum of 1. */
    private val weight: FloatArray = run {
        val half = segment / 2
        val w = FloatArray(segment) { i -> if (i < half) (i + 1).toFloat() else (segment - i).toFloat() }
        val max = w.max()
        for (i in w.indices) w[i] /= max
        w
    }

    fun chunkCount(length: Long): Int = if (length <= 0) 0 else ((length + stride - 1) / stride).toInt()

    fun run(
        source: StereoSource,
        model: WaveformModel,
        sinks: List<StereoSink>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
        /** Segments inferred concurrently (the model must be thread-safe when > 1). */
        parallelism: Int = 1,
    ) {
        require(sinks.size == stems) { "Expected $stems sinks, got ${sinks.size}" }
        val length = source.length
        val total = chunkCount(length)
        if (total == 0) return

        val keep = segment - stride
        val inL = FloatArray(segment)
        val inR = FloatArray(segment)
        val slots = List(parallelism.coerceIn(1, total)) { Slot() }
        val acc = Array(stems) { FloatArray(2 * segment) }
        val weightSum = FloatArray(segment)
        val outL = FloatArray(stride)
        val outR = FloatArray(stride)

        fill(source, inL, inR, 0, segment)
        var offset = 0L
        var chunk = 0
        var emitted = 0L
        InferencePool(slots.size).use { pool ->
            while (offset < length) {
                if (isCancelled()) throw SeparationCancelledException()
                // Gather up to `parallelism` consecutive segments (each one stride further).
                var batch = 0
                while (batch < slots.size && offset + batch.toLong() * stride < length) {
                    val slot = slots[batch]
                    System.arraycopy(inL, 0, slot.input, 0, segment)
                    System.arraycopy(inR, 0, slot.input, segment, segment)
                    System.arraycopy(inL, stride, inL, 0, keep)
                    System.arraycopy(inR, stride, inR, 0, keep)
                    fill(source, inL, inR, keep, stride)
                    batch++
                }

                pool.runAll(
                    (0 until batch).map { b ->
                        {
                            val slot = slots[b]
                            val out = model.separate(slot.input)
                            require(out.size >= stems * 2 * segment) { "Model returned ${out.size} values" }
                            System.arraycopy(out, 0, slot.output, 0, stems * 2 * segment)
                        }
                    },
                )

                for (b in 0 until batch) {
                    val out = slots[b].output
                    for (s in 0 until stems) {
                        val a = acc[s]
                        val baseL = (s * 2) * segment
                        val baseR = (s * 2 + 1) * segment
                        for (i in 0 until segment) {
                            val w = weight[i]
                            a[i] += out[baseL + i] * w
                            a[segment + i] += out[baseR + i] * w
                        }
                    }
                    for (i in 0 until segment) weightSum[i] += weight[i]

                    // Everything before the next segment's start is final.
                    val n = minOf(stride.toLong(), length - offset).toInt()
                    for (s in 0 until stems) {
                        val a = acc[s]
                        for (i in 0 until n) {
                            val g = 1f / weightSum[i]
                            outL[i] = a[i] * g
                            outR[i] = a[segment + i] * g
                        }
                        sinks[s].write(outL, outR, 0, n)
                    }
                    emitted += n

                    // Slide the accumulators forward by one stride.
                    for (s in 0 until stems) {
                        val a = acc[s]
                        System.arraycopy(a, stride, a, 0, keep)
                        a.fill(0f, keep, segment)
                        System.arraycopy(a, segment + stride, a, segment, keep)
                        a.fill(0f, segment + keep, 2 * segment)
                    }
                    System.arraycopy(weightSum, stride, weightSum, 0, keep)
                    weightSum.fill(0f, keep, segment)

                    offset += stride
                    chunk++
                    onProgress(chunk, total)
                }
            }
        }
        check(emitted == length) { "Emitted $emitted samples, expected $length" }
    }

    private inner class Slot {
        val input = FloatArray(2 * segment)
        val output = FloatArray(stems * 2 * segment)
    }

    /** Reads [count] frames at [at], zero-filling whatever the source cannot supply. */
    private fun fill(source: StereoSource, l: FloatArray, r: FloatArray, at: Int, count: Int) {
        var got = 0
        while (got < count) {
            val n = source.read(l, r, at + got, count - got)
            if (n <= 0) break
            got += n
        }
        if (got < count) {
            l.fill(0f, at + got, at + count)
            r.fill(0f, at + got, at + count)
        }
    }
}

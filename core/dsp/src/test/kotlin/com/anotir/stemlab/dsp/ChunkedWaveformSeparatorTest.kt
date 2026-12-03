package com.anotir.stemlab.dsp

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class ChunkedWaveformSeparatorTest {

    /** Fake model: stem s = coefficient[s] × input, so the expected output is known exactly. */
    private fun scalingModel(segment: Int, coefficients: FloatArray) = WaveformModel { input ->
        val out = FloatArray(coefficients.size * 2 * segment)
        for (s in coefficients.indices) for (c in 0 until 2) for (i in 0 until segment) {
            out[(s * 2 + c) * segment + i] = input[c * segment + i] * coefficients[s]
        }
        out
    }

    @Test
    fun reconstructsEveryStemAcrossSegmentBoundaries() {
        val segment = 100
        val coefficients = floatArrayOf(0.1f, 0.2f, 0.3f, 0.15f, 0.15f, 0.1f)
        for (len in listOf(1, 50, 75, 100, 101, 999, 1234)) {
            val rnd = Random(len)
            val l = FloatArray(len) { rnd.nextFloat() - 0.5f }
            val r = FloatArray(len) { rnd.nextFloat() - 0.5f }
            val sinks = List(coefficients.size) { ArrayStereoSink() }
            val sep = ChunkedWaveformSeparator(segment, coefficients.size)
            var progress = 0 to 0
            sep.run(ArrayStereoSource(l, r), scalingModel(segment, coefficients), sinks, onProgress = { d, t -> progress = d to t })
            assertEquals(sep.chunkCount(len.toLong()), progress.second)
            assertEquals(progress.second, progress.first)
            for ((s, sink) in sinks.withIndex()) {
                assertEquals(len, sink.size)
                for (i in 0 until len) {
                    assertEquals("stem $s L[$i] len=$len", l[i] * coefficients[s], sink.left[i], 1e-5f)
                    assertEquals("stem $s R[$i] len=$len", r[i] * coefficients[s], sink.right[i], 1e-5f)
                }
            }
        }
    }

    @Test
    fun parallelSegmentsGiveIdenticalOutput() {
        val segment = 100
        val coefficients = floatArrayOf(0.25f, 0.75f)
        val len = 2345
        val rnd = Random(3)
        val l = FloatArray(len) { rnd.nextFloat() - 0.5f }
        val r = FloatArray(len) { rnd.nextFloat() - 0.5f }
        val sequential = List(2) { ArrayStereoSink() }
        val parallel = List(2) { ArrayStereoSink() }
        ChunkedWaveformSeparator(segment, 2).run(ArrayStereoSource(l, r), scalingModel(segment, coefficients), sequential)
        ChunkedWaveformSeparator(segment, 2).run(ArrayStereoSource(l, r), scalingModel(segment, coefficients), parallel, parallelism = 3)
        for (s in 0 until 2) {
            assertEquals(len, parallel[s].size)
            for (i in 0 until len) assertEquals(sequential[s].left[i], parallel[s].left[i], 0f)
        }
    }

    @Test
    fun crossFadesBetweenDisagreeingSegments() {
        // A model whose output depends on the chunk (here: a constant that changes per call)
        // must produce a smooth blend, never a hard step, inside the overlap region.
        val segment = 400
        var call = 0
        val model = WaveformModel { _ -> call++; FloatArray(2 * segment) { call.toFloat() } }
        val sink = ArrayStereoSink()
        val len = 2000
        ChunkedWaveformSeparator(segment, 1).run(ArrayStereoSource(FloatArray(len), FloatArray(len)), model, listOf(sink))
        var maxJump = 0f
        for (i in 1 until len) maxJump = maxOf(maxJump, kotlin.math.abs(sink.left[i] - sink.left[i - 1]))
        assert(maxJump < 0.05f) { "discontinuity $maxJump" }
    }
}

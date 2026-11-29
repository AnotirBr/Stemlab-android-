package com.anotir.stemlab.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class FftTest {
    @Test
    fun forwardMatchesNaiveDft() {
        val n = 64
        val rnd = Random(1)
        val re = FloatArray(n) { rnd.nextFloat() - 0.5f }
        val im = FloatArray(n) { rnd.nextFloat() - 0.5f }
        val expRe = FloatArray(n)
        val expIm = FloatArray(n)
        for (k in 0 until n) {
            var sr = 0.0
            var si = 0.0
            for (t in 0 until n) {
                val a = -2 * PI * k * t / n
                sr += re[t] * cos(a) - im[t] * sin(a)
                si += re[t] * sin(a) + im[t] * cos(a)
            }
            expRe[k] = sr.toFloat(); expIm[k] = si.toFloat()
        }
        Fft(n).forward(re, im)
        for (k in 0 until n) {
            assertEquals(expRe[k], re[k], 1e-4f)
            assertEquals(expIm[k], im[k], 1e-4f)
        }
    }

    @Test
    fun inverseRestoresSignal() {
        val n = 4096
        val rnd = Random(2)
        val re = FloatArray(n) { rnd.nextFloat() }
        val im = FloatArray(n) { rnd.nextFloat() }
        val r0 = re.copyOf(); val i0 = im.copyOf()
        val fft = Fft(n)
        fft.forward(re, im); fft.inverse(re, im)
        for (i in 0 until n) {
            assertEquals(r0[i], re[i], 1e-4f)
            assertEquals(i0[i], im[i], 1e-4f)
        }
    }
}

class StereoStftTest {
    @Test
    fun packedTransformMatchesSeparateTransforms() {
        val n = 256
        val rnd = Random(3)
        val l = FloatArray(n) { rnd.nextFloat() - 0.5f }
        val r = FloatArray(n) { rnd.nextFloat() - 0.5f }
        val stft = StereoStft(n)
        val outL = FloatArray(2 * stft.bins)
        val outR = FloatArray(2 * stft.bins)
        stft.forward(l, r, 0, outL, outR, 0)

        val fft = Fft(n)
        for ((src, out) in listOf(l to outL, r to outR)) {
            val re = FloatArray(n) { src[it] * stft.window[it] }
            val im = FloatArray(n)
            fft.forward(re, im)
            for (k in 0 until stft.bins) {
                assertEquals(re[k], out[2 * k], 1e-4f)
                assertEquals(im[k], out[2 * k + 1], 1e-4f)
            }
        }
    }

    @Test
    fun periodicHannHasConstantOverlapAtQuarterHop() {
        val sums = StereoStft(4096).windowSumSquare(1024)
        sums.forEach { assertEquals(1.5f, it, 1e-4f) }
    }
}

class SeparationEngineTest {
    private val small = SeparationConfig(frameSize = 256, hop = 64, framesPerBlock = 32, modelBins = 64)

    private fun randomStereo(len: Int, seed: Int): Pair<FloatArray, FloatArray> {
        val rnd = Random(seed)
        return FloatArray(len) { rnd.nextFloat() - 0.5f } to FloatArray(len) { rnd.nextFloat() - 0.5f }
    }

    @Test
    fun singleStemReconstructsInputExactly() {
        for (len in listOf(1, 100, 2048, 5000, 12_345)) {
            val (l, r) = randomStereo(len, len)
            val sink = ArrayStereoSink()
            SeparationEngine(small).run(ArrayStereoSource(l, r), listOf(StemEstimator { it.copyOf() }), listOf(sink))
            assertEquals(len, sink.size)
            for (i in 0 until len) {
                assertEquals("L[$i] len=$len", l[i], sink.left[i], 1e-4f)
                assertEquals("R[$i] len=$len", r[i], sink.right[i], 1e-4f)
            }
        }
    }

    @Test
    fun stemsSumToMixture() {
        val len = 9_999
        val (l, r) = randomStereo(len, 7)
        val rnd = Random(11)
        val estimators = List(4) { s -> StemEstimator { m -> FloatArray(m.size) { m[it] * (s + 1) * rnd.nextFloat() } } }
        val sinks = List(4) { ArrayStereoSink() }
        var lastProgress = 0 to 0
        SeparationEngine(small).run(ArrayStereoSource(l, r), estimators, sinks, onProgress = { d, t -> lastProgress = d to t })
        assertEquals(small.blockCount(len.toLong()), lastProgress.second)
        assertEquals(lastProgress.second, lastProgress.first)
        for (i in 0 until len) {
            val sumL = sinks.sumOf { it.left[i].toDouble() }
            val sumR = sinks.sumOf { it.right[i].toDouble() }
            assertEquals(l[i].toDouble(), sumL, 1e-3)
            assertEquals(r[i].toDouble(), sumR, 1e-3)
        }
    }

    @Test
    fun spleeterGeometryRoundTrip() {
        val len = 44_100 * 3
        val l = FloatArray(len) { (0.5 * sin(2 * PI * 440 * it / 44_100.0)).toFloat() }
        val r = FloatArray(len) { (0.3 * sin(2 * PI * 220 * it / 44_100.0)).toFloat() }
        val sink = ArrayStereoSink()
        SeparationEngine().run(ArrayStereoSource(l, r), listOf(StemEstimator { it }), listOf(sink))
        assertEquals(len, sink.size)
        var err = 0.0
        for (i in 0 until len) err = maxOf(err, abs(l[i] - sink.left[i]).toDouble(), abs(r[i] - sink.right[i]).toDouble())
        assertTrue("max error $err", err < 1e-3)
    }
}

class ResamplerTest {
    @Test
    fun resamples48kTo44k1PreservingTone() {
        val inRate = 48_000; val outRate = 44_100
        val len = inRate
        val tone = 1000.0
        val l = FloatArray(len) { (0.5 * sin(2 * PI * tone * it / inRate)).toFloat() }
        val src = ResamplingSource(ArrayStereoSource(l, l.copyOf()), inRate, outRate)
        val outL = FloatArray(src.length.toInt()); val outR = FloatArray(src.length.toInt())
        var got = 0
        while (got < outL.size) {
            val n = src.read(outL, outR, got, minOf(4096, outL.size - got))
            if (n == 0) break
            got += n
        }
        assertEquals(44_100, got)
        var sq = 0.0
        val from = 200; val to = got - 200
        for (i in from until to) {
            val e = outL[i] - 0.5 * sin(2 * PI * tone * i / outRate)
            sq += e * e
        }
        val rms = sqrt(sq / (to - from))
        assertTrue("rms error $rms", rms < 5e-3)
    }
}

class WavTest {
    @Test
    fun writeThenReadRoundTrip() {
        val file = File.createTempFile("stemlab", ".wav")
        val l = FloatArray(1000) { (it - 500) / 600f }
        val r = FloatArray(1000) { -(it - 500) / 600f }
        WavWriter(file, 44_100).use { it.write(l, r, 0, l.size) }
        WavReader(file).use { reader ->
            assertEquals(1000L, reader.frameCount)
            assertEquals(44_100, reader.sampleRate)
            val outL = FloatArray(1000); val outR = FloatArray(1000)
            assertEquals(1000, reader.read(0, outL, outR, 0, 1000))
            for (i in 0 until 1000) {
                assertEquals(l[i], outL[i], 1e-4f)
                assertEquals(r[i], outR[i], 1e-4f)
            }
            assertEquals(10, reader.peaks(10).size)
        }
        file.delete()
    }
}

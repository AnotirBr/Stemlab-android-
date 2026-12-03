package com.anotir.stemlab.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

class BluesteinTest {
    @Test
    fun matchesNaiveDftForNonPowerOfTwo() {
        for (n in listOf(60, 75, 97, 120)) {
            val rnd = Random(n)
            val re = FloatArray(n) { rnd.nextFloat() - 0.5f }
            val im = FloatArray(n) { rnd.nextFloat() - 0.5f }
            val expRe = FloatArray(n); val expIm = FloatArray(n)
            for (k in 0 until n) {
                var sr = 0.0; var si = 0.0
                for (t in 0 until n) {
                    val a = -2 * PI * k * t / n
                    sr += re[t] * cos(a) - im[t] * sin(a)
                    si += re[t] * sin(a) + im[t] * cos(a)
                }
                expRe[k] = sr.toFloat(); expIm[k] = si.toFloat()
            }
            val fft = ComplexFft.of(n)
            fft.forward(re, im)
            for (k in 0 until n) {
                assertEquals("n=$n re[$k]", expRe[k], re[k], 2e-3f)
                assertEquals("n=$n im[$k]", expIm[k], im[k], 2e-3f)
            }
        }
    }

    @Test
    fun roundTripAtMdxSizes() {
        for (n in listOf(5120, 7680)) {
            val rnd = Random(n)
            val re = FloatArray(n) { rnd.nextFloat() - 0.5f }
            val im = FloatArray(n) { rnd.nextFloat() - 0.5f }
            val r0 = re.copyOf(); val i0 = im.copyOf()
            val fft = ComplexFft.of(n)
            fft.forward(re, im); fft.inverse(re, im)
            for (i in 0 until n) {
                assertEquals(r0[i], re[i], 2e-3f)
                assertEquals(i0[i], im[i], 2e-3f)
            }
        }
    }
}

class MdxSeparatorTest {
    private val config = MdxConfig(nFft = 60, dimF = 31, dimT = 16, hop = 16, compensate = 1f)

    private fun random(len: Int, seed: Int): Pair<FloatArray, FloatArray> {
        val rnd = Random(seed)
        return FloatArray(len) { rnd.nextFloat() - 0.5f } to FloatArray(len) { rnd.nextFloat() - 0.5f }
    }

    @Test
    fun identityModelReconstructsInputAndSecondaryIsSilent() {
        for (len in listOf(1, 179, 180, 181, 1000)) {
            val (l, r) = random(len, len)
            val primary = ArrayStereoSink()
            val secondary = ArrayStereoSink()
            MdxSeparator(config).apply { zeroLowBins = false }.run(ArrayStereoSource(l, r), SpectrogramModel { it.copyOf() }, primary, secondary, denoise = true)
            assertEquals(len, primary.size)
            assertEquals(len, secondary.size)
            for (i in 0 until len) {
                assertEquals("L[$i] len=$len", l[i], primary.left[i], 2e-3f)
                assertEquals("R[$i] len=$len", r[i], primary.right[i], 2e-3f)
                assertEquals(0f, secondary.left[i], 2e-3f)
            }
        }
    }

    @Test
    fun parallelChunksGiveIdenticalOutput() {
        val (l, r) = random(2000, 9)
        val a = ArrayStereoSink(); val b = ArrayStereoSink()
        val model = SpectrogramModel { x -> FloatArray(x.size) { x[it] * 0.5f } }
        MdxSeparator(config).run(ArrayStereoSource(l, r), model, a)
        MdxSeparator(config).run(ArrayStereoSource(l, r), model, b, parallelism = 3)
        assertEquals(2000, b.size)
        for (i in 0 until 2000) {
            assertEquals(a.left[i], b.left[i], 0f)
            assertEquals(a.right[i], b.right[i], 0f)
        }
    }

    @Test
    fun silentChunksSkipTheModel() {
        val len = 1000
        val l = FloatArray(len); val r = FloatArray(len)
        var calls = 0
        val out = ArrayStereoSink()
        MdxSeparator(config).run(ArrayStereoSource(l, r), SpectrogramModel { calls++; it.copyOf() }, out)
        assertEquals(0, calls)
        assertEquals(len, out.size)
    }

    @Test
    fun zeroModelSendsEverythingToSecondary() {
        val (l, r) = random(777, 5)
        val primary = ArrayStereoSink()
        val secondary = ArrayStereoSink()
        MdxSeparator(config).apply { zeroLowBins = false }.run(ArrayStereoSource(l, r), SpectrogramModel { FloatArray(it.size) }, primary, secondary)
        for (i in 0 until 777) {
            assertEquals(0f, primary.left[i], 1e-6f)
            assertEquals(l[i], secondary.left[i], 1e-6f)
            assertEquals(r[i], secondary.right[i], 1e-6f)
        }
    }

    @Test
    fun realGeometryReconstructsLowBand() {
        // With the real Voc_FT geometry, bins above dimF are dropped: a 440 Hz tone must survive intact.
        val cfg = MdxConfig.VOC_FT.copy(compensate = 1f)
        val len = cfg.genSize + 5000
        val l = FloatArray(len) { (0.5 * sin(2 * PI * 440 * it / 44_100.0)).toFloat() }
        val out = ArrayStereoSink()
        MdxSeparator(cfg).apply { zeroLowBins = false }.run(ArrayStereoSource(l, l.copyOf()), SpectrogramModel { it.copyOf() }, out)
        assertEquals(len, out.size)
        // Skip the abrupt cut at the very end: the model only keeps bins < 17.6 kHz, so a hard edge rings.
        var maxErr = 0f
        for (i in 0 until len - 8192) maxErr = maxOf(maxErr, kotlin.math.abs(out.left[i] - l[i]))
        assertTrue("max error $maxErr", maxErr < 5e-3f)
    }
}

class KeyAndHarmonyTest {
    private val sr = 44_100

    private fun tone(freq: Double, seconds: Double): FloatArray {
        val n = (seconds * sr).toInt()
        return FloatArray(n) { i ->
            var s = 0.0
            for (h in 1..6) s += (0.4 / h) * sin(2 * PI * freq * h * i / sr)
            s.toFloat()
        }
    }

    private fun midiHz(m: Int) = 440.0 * 2.0.pow((m - 69) / 12.0)

    private fun chords(vararg chords: IntArray): FloatArray {
        val parts = chords.map { notes ->
            val c = FloatArray(sr)
            for (n in notes) { val t = tone(midiHz(n), 1.0); for (i in c.indices) c[i] += t[i] }
            c
        }
        return parts.fold(FloatArray(0)) { acc, p -> acc + p }
    }

    @Test
    fun detectsKeysOfSimpleProgressions() {
        val c = intArrayOf(60, 64, 67); val f = intArrayOf(65, 69, 72); val g = intArrayOf(67, 71, 74)
        val am = intArrayOf(57, 60, 64); val dm = intArrayOf(62, 65, 69); val e = intArrayOf(64, 68, 71)
        val gMaj = intArrayOf(55, 59, 62); val d = intArrayOf(62, 66, 69); val em = intArrayOf(64, 67, 71)
        fun detect(x: FloatArray) = KeyDetector.detect(ArrayStereoSource(x, x.copyOf())).key
        assertEquals(MusicalKey(0, false), detect(chords(c, f, g, c, f, g, c)))
        assertEquals(MusicalKey(9, true), detect(chords(am, dm, e, am, dm, e, am)))
        assertEquals(MusicalKey(7, false), detect(chords(gMaj, d, em, c, gMaj, d, gMaj)))
    }

    @Test
    fun diatonicHarmonyNotes() {
        val cMajor = MusicalKey(0, false)
        assertEquals(64, HarmonyPlanner.harmonyNote(60, cMajor, 2))   // C → E
        assertEquals(65, HarmonyPlanner.harmonyNote(62, cMajor, 2))   // D → F (minor third)
        assertEquals(57, HarmonyPlanner.harmonyNote(60, cMajor, -2))  // C → A below
        assertEquals(67, HarmonyPlanner.harmonyNote(60, cMajor, 4))   // C → G
        assertEquals(62, HarmonyPlanner.harmonyNote(71, cMajor, -5))  // B → D below (sixth)
        assertEquals(61, HarmonyPlanner.snapToScale(61, MusicalKey(2, false)))  // C# is in D major
        assertEquals(60, HarmonyPlanner.snapToScale(61, cMajor))                // C# snaps to C in C major
        assertEquals("Lá menor", MusicalKey(9, true).displayName)
    }

    @Test
    fun yinTracksSungPitch() {
        val x = tone(220.0, 1.0)
        val low = ResamplingSource(ArrayStereoSource(x, x), sr, HarmonyGenerator.ANALYSIS_RATE)
        val ds = FloatArray(low.length.toInt()); low.read(ds, FloatArray(ds.size), 0, ds.size)
        val f0 = YinPitchTracker(HarmonyGenerator.ANALYSIS_RATE).track(ds).filter { it > 0f }.sorted()
        assertTrue(f0.size > 50)
        assertEquals(220f, f0[f0.size / 2], 2f)
    }

    @Test
    fun generatesThirdAboveInKey() {
        // A3 (220 Hz) in C major: a diatonic third above is C4 (261.6 Hz).
        val lead = tone(220.0, 1.5)
        val harmony = HarmonyGenerator.generate(lead, sr, MusicalKey(0, false), HarmonyInterval.THIRD_ABOVE)
        assertEquals(lead.size, harmony.size)
        val mid = harmony.copyOfRange(sr / 4, sr + sr / 4)
        val low = ResamplingSource(ArrayStereoSource(mid, mid), sr, HarmonyGenerator.ANALYSIS_RATE)
        val ds = FloatArray(low.length.toInt()); low.read(ds, FloatArray(ds.size), 0, ds.size)
        val f0 = YinPitchTracker(HarmonyGenerator.ANALYSIS_RATE).track(ds).filter { it > 0f }.sorted()
        assertTrue("no pitch in harmony", f0.size > 30)
        assertEquals(261.63f, f0[f0.size / 2], 4f)
        // Loudness stays in the same ballpark as the lead.
        val rmsLead = kotlin.math.sqrt(lead.map { it * it }.average())
        val rmsHarm = kotlin.math.sqrt(mid.map { it * it }.average())
        assertTrue("rms lead=$rmsLead harmony=$rmsHarm", rmsHarm in rmsLead * 0.5..rmsLead * 1.6)
    }
}

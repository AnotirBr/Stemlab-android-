package com.anotir.stemlab.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * YIN fundamental-frequency tracker (de Cheveigné & Kawahara, 2002) with parabolic refinement and
 * an energy gate. Designed for a separated, monophonic lead vocal.
 */
class YinPitchTracker(
    private val sampleRate: Int,
    private val window: Int = 512,
    val hop: Int = 128,
    private val fMin: Float = 70f,
    private val fMax: Float = 1000f,
    private val threshold: Float = 0.15f,
    /** Frames quieter than this fraction of the loudest frame's RMS are unvoiced. */
    private val gate: Float = 0.03f,
) {
    /** Returns f0 in Hz per hop (0 = unvoiced). */
    fun track(x: FloatArray): FloatArray {
        val tauMin = (sampleRate / fMax).toInt().coerceAtLeast(2)
        val tauMax = (sampleRate / fMin).toInt()
        val frames = ((x.size - window - tauMax) / hop + 1).coerceAtLeast(0)
        val f0 = FloatArray(frames)
        if (frames == 0) return f0

        val rms = FloatArray(frames) { i ->
            var s = 0f
            val o = i * hop
            for (j in 0 until window) s += x[o + j] * x[o + j]
            sqrt(s / window)
        }
        val loud = rms.maxOrNull() ?: 0f
        val diff = FloatArray(tauMax + 2)
        for (i in 0 until frames) {
            if (rms[i] < loud * gate || loud == 0f) continue
            val o = i * hop
            diff[0] = 0f
            for (tau in 1..tauMax + 1) {
                var s = 0f
                val ot = o + tau
                for (j in 0 until window) {
                    val d = x[o + j] - x[ot + j]
                    s += d * d
                }
                diff[tau] = s
            }
            // Cumulative mean normalised difference, in place.
            var running = 0f
            for (tau in 1..tauMax + 1) {
                running += diff[tau]
                diff[tau] = if (running > 0f) diff[tau] * tau / running else 1f
            }
            var tau = tauMin
            var found = -1
            while (tau < tauMax) {
                if (diff[tau] < threshold) {
                    while (tau + 1 < tauMax && diff[tau + 1] < diff[tau]) tau++
                    found = tau
                    break
                }
                tau++
            }
            if (found < 0) continue
            val a = diff[found - 1]; val b = diff[found]; val c = diff[found + 1]
            val den = a - 2 * b + c
            val shift = if (abs(den) > 1e-9f) 0.5f * (a - c) / den else 0f
            f0[i] = sampleRate / (found + shift)
        }
        return smooth(f0)
    }

    /** 5-tap median filter on voiced frames + removal of isolated voiced blips. */
    private fun smooth(f0: FloatArray): FloatArray {
        val out = f0.copyOf()
        val buf = FloatArray(5)
        for (i in f0.indices) {
            if (f0[i] <= 0f) continue
            var n = 0
            for (j in i - 2..i + 2) if (j in f0.indices && f0[j] > 0f) buf[n++] = f0[j]
            if (n < 3) { out[i] = 0f; continue }
            java.util.Arrays.sort(buf, 0, n)
            out[i] = buf[n / 2]
        }
        return out
    }
}

/** Diatonic intervals for the generated second voice. */
enum class HarmonyInterval(val scaleSteps: Int, val label: String) {
    THIRD_ABOVE(2, "Terça acima"),
    THIRD_BELOW(-2, "Terça abaixo"),
    FIFTH_ABOVE(4, "Quinta acima"),
    SIXTH_BELOW(-5, "Sexta abaixo"),
}

/**
 * Turns a lead-vocal pitch track into per-frame pitch-shift ratios for a diatonic harmony in [key].
 * Note boundaries use hysteresis so vibrato near a semitone boundary doesn't flip the harmony note,
 * and the singer's own expression (vibrato, slides) is preserved because only the note offset changes.
 */
object HarmonyPlanner {
    fun ratios(f0: FloatArray, key: MusicalKey, interval: HarmonyInterval): FloatArray {
        val out = FloatArray(f0.size)
        var current = Int.MIN_VALUE
        var shift = 0
        for (i in f0.indices) {
            val f = f0[i]
            if (f <= 0f) { current = Int.MIN_VALUE; continue }
            val midi = 69f + 12f * (ln(f / 440f) / ln(2f))
            if (current == Int.MIN_VALUE || abs(midi - current) > 0.75f) {
                current = snapToScale(midi.roundToInt(), key)
                shift = harmonyNote(current, key, interval.scaleSteps) - current
            }
            out[i] = 2f.pow(shift / 12f)
        }
        return out
    }

    /** Nearest note (MIDI) that belongs to the key's scale. */
    fun snapToScale(note: Int, key: MusicalKey): Int {
        for (d in intArrayOf(0, -1, 1, -2, 2)) {
            val n = note + d
            if (Math.floorMod(n - key.root, 12) in key.scale) return n
        }
        return note
    }

    /** Moves an in-scale [note] by [steps] scale degrees. */
    fun harmonyNote(note: Int, key: MusicalKey, steps: Int): Int {
        val scale = key.scale
        val rel = note - key.root
        val octave = Math.floorDiv(rel, 12)
        val degree = scale.indexOf(Math.floorMod(rel, 12)).coerceAtLeast(0)
        val target = degree + steps
        val targetOctave = octave + Math.floorDiv(target, 7)
        return key.root + 12 * targetOctave + scale[Math.floorMod(target, 7)]
    }
}

/**
 * Time-domain pitch-synchronous overlap-add with a time-varying ratio. PSOLA keeps the singer's
 * formants (no "chipmunk" effect), which is what makes a generated harmony sound like a voice.
 * Unvoiced frames (consonants, breaths, silence) are left out of the harmony.
 */
object Psola {
    fun shift(x: FloatArray, f0: FloatArray, f0Hop: Int, ratios: FloatArray, sampleRate: Int): FloatArray {
        val out = FloatArray(x.size)
        if (f0.isEmpty()) return out
        fun frameAt(t: Double) = (t / f0Hop).toInt().coerceIn(0, f0.size - 1)

        // Analysis marks, one per period inside voiced regions, nudged to local peaks.
        val marks = ArrayList<Int>()
        val periods = ArrayList<Int>()
        var t = 0.0
        while (t < x.size) {
            val f = f0[frameAt(t)]
            if (f > 0f) {
                val p = sampleRate / f
                var m = t.toInt()
                val r = (p / 8).toInt()
                var best = m
                for (j in maxOf(0, m - r)..minOf(x.size - 1, m + r)) if (abs(x[j]) > abs(x[best])) best = j
                m = best
                marks += m
                periods += p.roundToInt()
                t = m + p.toDouble()
            } else {
                t += f0Hop
            }
        }
        if (marks.isEmpty()) return out

        var ts = marks[0].toDouble()
        var k = 0
        while (ts < x.size) {
            while (k + 1 < marks.size && abs(marks[k + 1] - ts) <= abs(marks[k] - ts)) k++
            val frame = frameAt(ts)
            val ratio = ratios[frame]
            val p = periods[k]
            val voiced = f0[frame] > 0f && ratio > 0f && abs(marks[k] - ts) < 2 * p
            if (voiced) {
                val a = marks[k]
                val s = ts.roundToInt()
                val gain = 1f / ratio
                for (j in -p until p) {
                    val src = a + j
                    val dst = s + j
                    if (src < 0 || src >= x.size || dst < 0 || dst >= out.size) continue
                    val w = 0.5f - 0.5f * cos(PI * (j + p) / p).toFloat()
                    out[dst] += x[src] * w * gain
                }
                ts += p / ratio
            } else {
                ts += f0Hop
            }
        }
        return out
    }
}

/** End-to-end: lead vocal (mono) → harmony vocal (mono) for [key] and [interval]. */
object HarmonyGenerator {
    const val ANALYSIS_RATE = 11_025

    fun generate(
        leadMono: FloatArray,
        sampleRate: Int,
        key: MusicalKey,
        interval: HarmonyInterval,
    ): FloatArray {
        val factor = sampleRate / ANALYSIS_RATE
        // Band-limited decimation for the pitch tracker (4× at 44.1 kHz).
        val low = ResamplingSource(ArrayStereoSource(leadMono, leadMono), sampleRate, ANALYSIS_RATE)
        val ds = FloatArray(low.length.toInt())
        val tmp = FloatArray(ds.size)
        var got = 0
        while (got < ds.size) {
            val n = low.read(ds, tmp, got, ds.size - got)
            if (n <= 0) break
            got += n
        }
        val tracker = YinPitchTracker(ANALYSIS_RATE)
        val f0 = tracker.track(ds)
        val ratios = HarmonyPlanner.ratios(f0, key, interval)
        return Psola.shift(leadMono, f0, tracker.hop * factor, ratios, sampleRate)
    }

    /** Semitone offset of [interval] for a given in-scale note (for UI previews). */
    fun semitones(note: Int, key: MusicalKey, interval: HarmonyInterval): Int =
        HarmonyPlanner.harmonyNote(HarmonyPlanner.snapToScale(note, key), key, interval.scaleSteps) - note
}

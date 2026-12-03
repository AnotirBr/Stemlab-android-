package com.anotir.stemlab.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * YIN fundamental-frequency tracker (de Cheveigné & Kawahara, 2002) tuned for separated vocals,
 * which are noisier than studio solo tracks:
 *  - if no dip crosses the threshold, the global minimum is accepted when it is still clearly periodic;
 *  - the loudness gate is relative to a high percentile, not the single loudest frame;
 *  - octave jumps are corrected, short gaps (consonants) are bridged and tiny voiced islands removed,
 *    so the melody line is continuous like a singer's.
 */
class YinPitchTracker(
    private val sampleRate: Int,
    private val window: Int = 512,
    val hop: Int = 128,
    private val fMin: Float = 70f,
    private val fMax: Float = 1000f,
    private val threshold: Float = 0.2f,
    private val fallbackThreshold: Float = 0.35f,
    /** Frames quieter than this fraction of the 95th-percentile RMS are unvoiced. */
    private val gate: Float = 0.05f,
    /** Longest unvoiced gap (seconds) bridged inside a sung phrase. */
    private val maxGapSeconds: Float = 0.15f,
    /** Shortest voiced run (seconds) kept. */
    private val minRunSeconds: Float = 0.05f,
) {
    /** Returns f0 in Hz per hop (0 = unvoiced). */
    fun track(x: FloatArray): FloatArray {
        val tauMin = (sampleRate / fMax).toInt().coerceAtLeast(2)
        val tauMax = (sampleRate / fMin).toInt()
        val frames = ((x.size - window - tauMax - 2) / hop + 1).coerceAtLeast(0)
        val f0 = FloatArray(frames)
        if (frames == 0) return f0

        val rms = FloatArray(frames) { i ->
            var s = 0f
            val o = i * hop
            for (j in 0 until window) s += x[o + j] * x[o + j]
            sqrt(s / window)
        }
        val reference = rms.sortedArray()[(frames * 0.95f).toInt().coerceAtMost(frames - 1)]
        if (reference <= 0f) return f0
        val diff = FloatArray(tauMax + 2)
        for (i in 0 until frames) {
            if (rms[i] < reference * gate) continue
            val o = i * hop
            for (tau in 1..tauMax + 1) {
                var s = 0f
                val ot = o + tau
                for (j in 0 until window) {
                    val d = x[o + j] - x[ot + j]
                    s += d * d
                }
                diff[tau] = s
            }
            var running = 0f
            diff[0] = 1f
            for (tau in 1..tauMax + 1) {
                running += diff[tau]
                diff[tau] = if (running > 0f) diff[tau] * tau / running else 1f
            }
            var found = -1
            var tau = tauMin
            while (tau < tauMax) {
                if (diff[tau] < threshold) {
                    while (tau + 1 < tauMax && diff[tau + 1] < diff[tau]) tau++
                    found = tau
                    break
                }
                tau++
            }
            if (found < 0) {
                var best = tauMin
                for (t in tauMin until tauMax) if (diff[t] < diff[best]) best = t
                if (diff[best] < fallbackThreshold) found = best
            }
            if (found <= 0) continue
            val a = diff[found - 1]; val b = diff[found]; val c = diff[found + 1]
            val den = a - 2 * b + c
            val shift = if (abs(den) > 1e-9f) (0.5f * (a - c) / den).coerceIn(-1f, 1f) else 0f
            f0[i] = sampleRate / (found + shift)
        }
        return clean(f0)
    }

    private fun clean(raw: FloatArray): FloatArray {
        val n = raw.size
        val f0 = raw.copyOf()

        // 1) Octave errors: move a frame onto the octave closest to its local median.
        val buf = FloatArray(9)
        for (i in 0 until n) {
            if (f0[i] <= 0f) continue
            var k = 0
            for (j in i - 4..i + 4) if (j in 0 until n && raw[j] > 0f) buf[k++] = raw[j]
            if (k < 3) continue
            java.util.Arrays.sort(buf, 0, k)
            val median = buf[k / 2]
            var f = f0[i]
            while (f > median * 1.5f) f /= 2f
            while (f < median / 1.5f) f *= 2f
            f0[i] = f
        }

        // 2) 3-tap median on voiced frames (removes single-frame jitter).
        val smooth = f0.copyOf()
        for (i in 1 until n - 1) {
            if (f0[i - 1] > 0f && f0[i] > 0f && f0[i + 1] > 0f) {
                val a = f0[i - 1]; val b = f0[i]; val c = f0[i + 1]
                smooth[i] = maxOf(minOf(a, b), minOf(maxOf(a, b), c))
            }
        }

        // 3) Remove voiced islands shorter than minRun.
        val minRun = (minRunSeconds * sampleRate / hop).toInt().coerceAtLeast(1)
        var i = 0
        while (i < n) {
            if (smooth[i] <= 0f) { i++; continue }
            var j = i
            while (j < n && smooth[j] > 0f) j++
            if (j - i < minRun) for (k in i until j) smooth[k] = 0f
            i = j
        }

        // 4) Bridge short gaps with a log-frequency glide (keeps the harmony singing through consonants).
        val maxGap = (maxGapSeconds * sampleRate / hop).toInt()
        i = 0
        while (i < n) {
            if (smooth[i] > 0f) { i++; continue }
            var j = i
            while (j < n && smooth[j] <= 0f) j++
            if (i > 0 && j < n && j - i <= maxGap) {
                val a = ln(smooth[i - 1]); val b = ln(smooth[j])
                for (k in i until j) {
                    val t = (k - i + 1f) / (j - i + 1f)
                    smooth[k] = exp(a + (b - a) * t)
                }
            }
            i = j
        }
        return smooth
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
 * the singer's expression (vibrato, slides) is preserved because only the note offset changes, and
 * note changes glide over a few frames like a real singer instead of jumping.
 */
object HarmonyPlanner {
    fun ratios(f0: FloatArray, key: MusicalKey, interval: HarmonyInterval, glideFrames: Int = 3): FloatArray {
        val semis = FloatArray(f0.size)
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
            semis[i] = shift.toFloat()
        }
        // Glide: moving average of the semitone offset inside each voiced run.
        val out = FloatArray(f0.size)
        for (i in f0.indices) {
            if (f0[i] <= 0f) continue
            var s = 0f
            var k = 0
            for (j in i - glideFrames..i + glideFrames) {
                if (j in f0.indices && f0[j] > 0f) { s += semis[j]; k++ }
            }
            out[i] = 2f.pow((s / k) / 12f)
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
 *
 * - Analysis marks follow the pitch period continuously through each voiced run, aligned to peaks.
 * - Output is normalised by the summed synthesis windows, so there is no amplitude flutter.
 * - Unvoiced parts (consonants, breaths) are taken from the original with a short crossfade,
 *   so the harmony "sings the words" instead of only humming the vowels.
 */
object Psola {
    fun shift(
        x: FloatArray,
        f0: FloatArray,
        f0Hop: Int,
        ratios: FloatArray,
        sampleRate: Int,
        unvoicedGain: Float = 0.7f,
    ): FloatArray {
        val n = x.size
        val out = FloatArray(n)
        if (f0.isEmpty() || n == 0) return out
        fun frameAt(t: Int) = (t / f0Hop).coerceIn(0, f0.size - 1)
        fun periodAt(t: Int): Int {
            val f = f0[frameAt(t)]
            return if (f > 0f) (sampleRate / f).roundToInt().coerceAtLeast(8) else 0
        }

        // Voicing mask (sample domain) with ~15 ms raised-cosine edges.
        val voiced = FloatArray(n) { i -> if (f0[frameAt(i)] > 0f && ratios[frameAt(i)] > 0f) 1f else 0f }
        val ramp = (0.015f * sampleRate).toInt().coerceAtLeast(1)
        val mask = smoothMask(voiced, ramp)

        // Analysis marks.
        val marks = IntArrayList()
        var t = 0
        while (t < n) {
            val p = periodAt(t)
            if (p == 0) { t += f0Hop / 4 + 1; continue }
            val runStart = marks.size == 0 || periodAt(marks.last()) == 0 || t - marks.last() > 2 * p
            val radius = if (runStart) p / 2 else p / 10
            var best = t
            for (j in maxOf(0, t - radius)..minOf(n - 1, t + radius)) if (abs(x[j]) > abs(x[best])) best = j
            if (marks.size > 0 && best <= marks.last()) best = marks.last() + p
            if (best >= n) break
            marks.add(best)
            t = best + p
        }

        // Synthesis.
        val shifted = FloatArray(n)
        val weight = FloatArray(n)
        if (marks.size > 0) {
            var ts = marks[0].toDouble()
            var k = 0
            while (ts < n) {
                val s = ts.roundToInt().coerceAtMost(n - 1)
                while (k + 1 < marks.size && abs(marks[k + 1] - s) <= abs(marks[k] - s)) k++
                val a = marks[k]
                val p = periodAt(a)
                val ratio = ratios[frameAt(s)]
                if (p == 0 || ratio <= 0f || f0[frameAt(s)] <= 0f || abs(a - s) > 2 * p) {
                    ts += f0Hop / 4 + 1
                    continue
                }
                for (j in -p until p) {
                    val src = a + j
                    val dst = s + j
                    if (src < 0 || src >= n || dst < 0 || dst >= n) continue
                    val w = 0.5f - 0.5f * cos(PI * (j + p) / p).toFloat()
                    shifted[dst] += x[src] * w
                    weight[dst] += w
                }
                ts += p / ratio.toDouble()
            }
        }
        for (i in 0 until n) {
            val v = shifted[i] / maxOf(weight[i], 0.35f)
            out[i] = mask[i] * v + (1f - mask[i]) * x[i] * unvoicedGain
        }
        return out
    }

    private fun smoothMask(binary: FloatArray, ramp: Int): FloatArray {
        // Moving average of the binary mask over 2·ramp+1 samples, then a raised-cosine shape.
        val n = binary.size
        val out = FloatArray(n)
        var acc = 0f
        val w = 2 * ramp + 1
        for (i in -ramp until n + ramp) {
            val add = i + ramp
            if (add in 0 until n) acc += binary[add]
            val drop = i - ramp - 1
            if (drop in 0 until n) acc -= binary[drop]
            if (i in 0 until n) {
                val m = (acc / w).coerceIn(0f, 1f)
                out[i] = 0.5f - 0.5f * cos(PI * m).toFloat()
            }
        }
        return out
    }

    private class IntArrayList {
        private var data = IntArray(1024)
        var size = 0
            private set
        fun add(v: Int) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = v
        }
        operator fun get(i: Int) = data[i]
        fun last() = data[size - 1]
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
        val f0 = analyse(leadMono, sampleRate)
        val ratios = HarmonyPlanner.ratios(f0, key, interval)
        val hop = YinPitchTracker(ANALYSIS_RATE).hop * sampleRate / ANALYSIS_RATE
        return Psola.shift(leadMono, f0, hop, ratios, sampleRate)
    }

    /** Pitch track of [mono] at the analysis rate (one value per 128 analysis samples). */
    fun analyse(mono: FloatArray, sampleRate: Int): FloatArray {
        val low = ResamplingSource(ArrayStereoSource(mono, mono), sampleRate, ANALYSIS_RATE)
        val ds = FloatArray(low.length.toInt())
        val tmp = FloatArray(ds.size)
        var got = 0
        while (got < ds.size) {
            val n = low.read(ds, tmp, got, ds.size - got)
            if (n <= 0) break
            got += n
        }
        return YinPitchTracker(ANALYSIS_RATE).track(ds)
    }

    /** Semitone offset of [interval] for a given in-scale note (for UI previews). */
    fun semitones(note: Int, key: MusicalKey, interval: HarmonyInterval): Int =
        HarmonyPlanner.harmonyNote(HarmonyPlanner.snapToScale(note, key), key, interval.scaleSteps) - note
}

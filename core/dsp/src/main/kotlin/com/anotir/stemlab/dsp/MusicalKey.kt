package com.anotir.stemlab.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A tonal centre: [root] is a pitch class (0 = C … 11 = B). */
data class MusicalKey(val root: Int, val minor: Boolean) {
    init {
        require(root in 0..11)
    }

    /** Pitch classes of the natural major / natural minor scale, relative to [root]. */
    val scale: IntArray get() = if (minor) MINOR_SCALE else MAJOR_SCALE

    fun transposed(semitones: Int) = copy(root = Math.floorMod(root + semitones, 12))

    /** Portuguese name, e.g. "Lá menor", "Fá# maior". */
    val displayName: String get() = "${NOTE_NAMES_PT[root]} ${if (minor) "menor" else "maior"}"

    /** Chord-symbol style, e.g. "Am", "F#". */
    val symbol: String get() = NOTE_SYMBOLS[root] + if (minor) "m" else ""

    companion object {
        val MAJOR_SCALE = intArrayOf(0, 2, 4, 5, 7, 9, 11)
        val MINOR_SCALE = intArrayOf(0, 2, 3, 5, 7, 8, 10)
        val NOTE_NAMES_PT = arrayOf("Dó", "Dó#", "Ré", "Mi♭", "Mi", "Fá", "Fá#", "Sol", "Lá♭", "Lá", "Si♭", "Si")
        val NOTE_SYMBOLS = arrayOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    }
}

/**
 * Key estimation from a chromagram correlated against the Albrecht–Shanahan key profiles
 * (more robust than Krumhansl–Kessler on harmonic-rich audio, which tends to confuse a major key
 * with the minor key a third above). Square-root magnitudes reduce the dominance of loud partials.
 */
object KeyDetector {
    private val MAJOR = floatArrayOf(.238f, .006f, .111f, .006f, .137f, .094f, .016f, .214f, .009f, .080f, .008f, .081f)
    private val MINOR = floatArrayOf(.220f, .006f, .104f, .123f, .019f, .103f, .012f, .214f, .062f, .022f, .061f, .052f)

    private const val FRAME = 8192

    data class Result(val key: MusicalKey, val confidence: Float, val chroma: FloatArray)

    fun detect(source: StereoSource, sampleRate: Int = 44_100, maxFrames: Int = 2_000): Result {
        val fft = Fft(FRAME)
        val window = FloatArray(FRAME) { (0.5 - 0.5 * cos(2.0 * PI * it / FRAME)).toFloat() }
        val pitchClass = IntArray(FRAME / 2) { k ->
            val f = k.toDouble() * sampleRate / FRAME
            if (f < 80.0 || f > 2000.0) -1 else Math.floorMod((12 * log2(f / 440.0) + 69).roundToInt(), 12)
        }
        val l = FloatArray(FRAME); val r = FloatArray(FRAME)
        val re = FloatArray(FRAME); val im = FloatArray(FRAME)
        val chroma = FloatArray(12)

        // Analyse up to maxFrames evenly spread frames (skipping the rest keeps long songs fast).
        val totalFrames = (source.length / FRAME).toInt()
        val stride = maxOf(1, totalFrames / maxFrames)
        var frame = 0
        while (true) {
            var got = 0
            while (got < FRAME) {
                val k = source.read(l, r, got, FRAME - got)
                if (k <= 0) break
                got += k
            }
            if (got < FRAME) break
            if (frame++ % stride != 0) continue
            for (i in 0 until FRAME) {
                re[i] = 0.5f * (l[i] + r[i]) * window[i]
                im[i] = 0f
            }
            fft.forward(re, im)
            for (k in 1 until FRAME / 2) {
                val pc = pitchClass[k]
                if (pc >= 0) chroma[pc] += sqrt(sqrt(re[k] * re[k] + im[k] * im[k]))
            }
        }
        return fromChroma(chroma)
    }

    fun fromChroma(chroma: FloatArray): Result {
        var best = MusicalKey(0, false)
        var bestScore = Float.NEGATIVE_INFINITY
        var second = Float.NEGATIVE_INFINITY
        for (root in 0 until 12) {
            for (minor in listOf(false, true)) {
                val profile = if (minor) MINOR else MAJOR
                val score = correlation(chroma, profile, root)
                if (score > bestScore) {
                    second = bestScore
                    bestScore = score
                    best = MusicalKey(root, minor)
                } else if (score > second) {
                    second = score
                }
            }
        }
        val confidence = if (bestScore.isFinite() && second.isFinite()) (bestScore - second).coerceIn(0f, 1f) else 0f
        return Result(best, confidence, chroma.copyOf())
    }

    private fun correlation(chroma: FloatArray, profile: FloatArray, root: Int): Float {
        val mx = chroma.average().toFloat()
        val my = profile.average().toFloat()
        var num = 0f; var dx = 0f; var dy = 0f
        for (i in 0 until 12) {
            val x = chroma[i] - mx
            val y = profile[Math.floorMod(i - root, 12)] - my
            num += x * y; dx += x * x; dy += y * y
        }
        return if (dx <= 0f || dy <= 0f) Float.NEGATIVE_INFINITY else num / sqrt(dx * dy)
    }
}

package com.anotir.stemlab.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * A synthetic "sung phrase" that looks like a separated lead vocal: three notes with vibrato and
 * a soft attack/decay, a consonant-like noise burst between notes, and a noise floor (bleed).
 */
class HarmonyContinuityTest {
    private val sr = 44_100
    private val noteSeconds = 0.7
    private val burstSeconds = 0.06
    private val notes = intArrayOf(57, 60, 62) // A3, C4, D4 in C major

    private fun midiHz(m: Double) = 440.0 * 2.0.pow((m - 69) / 12.0)

    private fun phrase(): FloatArray {
        val rnd = Random(7)
        val noteLen = (noteSeconds * sr).toInt()
        val burstLen = (burstSeconds * sr).toInt()
        val out = FloatArray(notes.size * (noteLen + burstLen))
        var pos = 0
        var phase = 0.0
        for (note in notes) {
            for (i in 0 until noteLen) {
                val t = i.toDouble() / sr
                val vibrato = 0.3 * sin(2 * PI * 5.5 * t)
                val f = midiHz(note + vibrato)
                phase += 2 * PI * f / sr
                val env = minOf(1.0, t / 0.04) * minOf(1.0, (noteSeconds - t) / 0.06)
                var s = 0.0
                for (h in 1..8) s += (0.5 / h) * sin(h * phase)
                out[pos + i] = (0.6 * env * s).toFloat()
            }
            pos += noteLen
            for (i in 0 until burstLen) out[pos + i] = (rnd.nextFloat() - 0.5f) * 0.15f
            pos += burstLen
        }
        for (i in out.indices) out[i] += (rnd.nextFloat() - 0.5f) * 0.01f
        return out
    }

    private fun rms(x: FloatArray, from: Int, len: Int): Float {
        var s = 0.0
        for (i in from until from + len) s += x[i] * x[i]
        return sqrt(s / len).toFloat()
    }

    @Test
    fun harmonyIsContinuousAndOnTheRightNotes() {
        val lead = phrase()
        val key = MusicalKey(0, false)
        val harmony = HarmonyGenerator.generate(lead, sr, key, HarmonyInterval.THIRD_ABOVE)
        assertEquals(lead.size, harmony.size)

        val noteLen = (noteSeconds * sr).toInt()
        val burstLen = (burstSeconds * sr).toInt()
        val expected = intArrayOf(60, 64, 65) // C4, E4, F4 (diatonic thirds above A, C, D)
        val frame = sr / 50 // 20 ms
        for ((n, note) in notes.withIndex()) {
            val start = n * (noteLen + burstLen) + (0.1 * sr).toInt()
            val end = n * (noteLen + burstLen) + noteLen - (0.1 * sr).toInt()

            // No dropouts: every 20 ms frame inside the sustained note keeps most of the level.
            val levels = (start until end - frame step frame).map { rms(harmony, it, frame) }
            val leadLevel = rms(lead, start, end - start)
            val minLevel = levels.min()
            assertTrue("note $note: dropout, min frame rms $minLevel vs lead $leadLevel", minLevel > leadLevel * 0.45f)

            // Right pitch (median over the note, vibrato averages out).
            val segment = harmony.copyOfRange(start, end)
            val f0 = HarmonyGenerator.analyse(segment, sr).filter { it > 0f }.sorted()
            assertTrue("note $note: harmony not voiced (${f0.size} frames)", f0.size > 20)
            val target = midiHz(expected[n].toDouble()).toFloat()
            assertEquals("note $note → ${expected[n]}", target, f0[f0.size / 2], target * 0.03f)
        }
    }

    @Test
    fun pitchTrackBridgesConsonants() {
        val f0 = HarmonyGenerator.analyse(phrase(), sr)
        // Inside the phrase (after the first note's attack, before the last decay) nothing is unvoiced.
        val hopSeconds = 128.0 / HarmonyGenerator.ANALYSIS_RATE
        val from = (0.1 / hopSeconds).toInt()
        val to = ((notes.size * (noteSeconds + burstSeconds) - 0.2) / hopSeconds).toInt().coerceAtMost(f0.size)
        val unvoiced = (from until to).count { f0[it] <= 0f }
        assertTrue("unvoiced frames inside phrase: $unvoiced of ${to - from}", unvoiced <= (to - from) / 50)
    }
}

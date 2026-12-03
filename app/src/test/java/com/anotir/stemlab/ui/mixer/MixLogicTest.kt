package com.anotir.stemlab.ui.mixer

import com.anotir.stemlab.separation.EngineType
import com.anotir.stemlab.separation.Stem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixLogicTest {
    private val fast = EngineType.FAST.stems.map { TrackUi(it) }
    private val hq = EngineType.HIGH_QUALITY.stems.map { TrackUi(it) }

    @Test
    fun soloOverridesMute() {
        val tracks = fast.map { if (it.stem == Stem.BASS) it.copy(solo = true, muted = true) else it }
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 0f), MixerViewModel.gains(tracks), 0f)
    }

    @Test
    fun volumeUsesPerceptualCurve() {
        val tracks = fast.map { if (it.stem == Stem.DRUMS) it.copy(volume = 0.5f) else it }
        assertEquals(0.25f, MixerViewModel.gains(tracks)[1], 1e-6f)
    }

    @Test
    fun describesCommonMixes() {
        assertEquals("Mix", MixerViewModel.describeMix(fast))
        assertEquals("Instrumental", MixerViewModel.describeMix(fast.map { it.copy(muted = it.stem == Stem.VOCALS) }))
        assertEquals("Instrumental", MixerViewModel.describeMix(hq.map { it.copy(muted = it.stem.isVoice) }))
        assertEquals("Karaokê", MixerViewModel.describeMix(hq.map { it.copy(muted = it.stem == Stem.LEAD_VOCALS) }))
        assertEquals("Voz principal", MixerViewModel.describeMix(hq.map { it.copy(solo = it.stem == Stem.LEAD_VOCALS) }))
        assertEquals("Vozes", MixerViewModel.describeMix(hq.map { it.copy(muted = !it.stem.isVoice) }))
    }

    @Test
    fun presetsFollowAvailableStemsAndAreDetected() {
        val state = MixerUiState(tracks = hq.map { it.copy(muted = it.stem == Stem.GUITAR) })
        // Original, Karaokê, Sem vozes, Só vozes, Sem vozes de apoio + 5 instruments
        assertEquals(10, state.presets.size)
        assertEquals(MixPreset.Without(Stem.GUITAR), state.activePreset)
        assertEquals("Sem guitarra", MixPreset.Without(Stem.GUITAR).label)
        assertEquals(MixPreset.Original, MixerUiState(tracks = hq).activePreset)
        assertNull(MixerUiState(tracks = hq.map { it.copy(volume = 0.5f) }).activePreset)
        // Karaokê keeps the backing vocals.
        assertTrue(!MixPreset.Karaoke.mutes(Stem.BACKING_VOCALS) && MixPreset.Karaoke.mutes(Stem.LEAD_VOCALS))
        // Fast engine has no backing vocals, so no separate "Sem vozes".
        assertTrue(MixPreset.NoVoices !in MixerUiState(tracks = fast).presets)
    }
}

package com.anotir.stemlab.ui.mixer

import com.anotir.stemlab.separation.EngineType
import com.anotir.stemlab.separation.Stem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MixLogicTest {
    private val all = EngineType.FAST.stems.map { TrackUi(it) }
    private val six = EngineType.HIGH_QUALITY.stems.map { TrackUi(it) }

    @Test
    fun soloOverridesMute() {
        val tracks = all.map { if (it.stem == Stem.BASS) it.copy(solo = true, muted = true) else it }
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 0f), MixerViewModel.gains(tracks), 0f)
    }

    @Test
    fun volumeUsesPerceptualCurve() {
        val tracks = all.map { if (it.stem == Stem.DRUMS) it.copy(volume = 0.5f) else it }
        assertEquals(0.25f, MixerViewModel.gains(tracks)[1], 1e-6f)
    }

    @Test
    fun describesCommonMixes() {
        assertEquals("Mix", MixerViewModel.describeMix(all))
        assertEquals("Instrumental", MixerViewModel.describeMix(all.map { it.copy(muted = it.stem == Stem.VOCALS) }))
        assertEquals("Voz", MixerViewModel.describeMix(six.map { it.copy(solo = it.stem == Stem.VOCALS) }))
    }

    @Test
    fun presetsFollowAvailableStemsAndAreDetected() {
        val state = MixerUiState(tracks = six.map { it.copy(muted = it.stem == Stem.GUITAR) })
        assertEquals(3 + 5, state.presets.size)
        assertEquals(MixPreset.Without(Stem.GUITAR), state.activePreset)
        assertEquals("Sem guitarra", MixPreset.Without(Stem.GUITAR).label)
        assertEquals(MixPreset.Original, MixerUiState(tracks = six).activePreset)
        assertNull(MixerUiState(tracks = six.map { it.copy(volume = 0.5f) }).activePreset)
    }
}

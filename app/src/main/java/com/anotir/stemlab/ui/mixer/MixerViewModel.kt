package com.anotir.stemlab.ui.mixer

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.anotir.stemlab.appContainer
import com.anotir.stemlab.dsp.WavReader
import com.anotir.stemlab.player.MultitrackPlayer
import com.anotir.stemlab.separation.EngineType
import com.anotir.stemlab.separation.Stem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TrackUi(
    val stem: Stem,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val solo: Boolean = false,
    val peaks: FloatArray = FloatArray(0),
)

/** One-tap mixes. "Sem X" presets are generated for every non-vocal stem the song has. */
sealed class MixPreset(val label: String) {
    data object Original : MixPreset("Original")
    data object Karaoke : MixPreset("Karaokê")
    data object Acapella : MixPreset("Só voz")
    data class Without(val stem: Stem) : MixPreset("Sem ${stem.label.substringBefore('/').lowercase()}")

    fun mutes(stem: Stem): Boolean = when (this) {
        Original -> false
        Karaoke -> stem == Stem.VOCALS
        Acapella -> stem != Stem.VOCALS
        is Without -> stem == this.stem
    }

    companion object {
        fun forStems(stems: List<Stem>): List<MixPreset> =
            listOf(Original, Karaoke, Acapella) + stems.filter { it != Stem.VOCALS }.map { Without(it) }
    }
}

data class MixerUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val songId: String = "",
    val title: String = "",
    val engine: EngineType = EngineType.FAST,
    val tracks: List<TrackUi> = emptyList(),
    val masterPeaks: FloatArray = FloatArray(0),
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val player: MultitrackPlayer.State = MultitrackPlayer.State(),
    val exportProgress: Float? = null,
    val message: String? = null,
) {
    val presets: List<MixPreset> get() = MixPreset.forStems(tracks.map { it.stem })

    /** The preset the current mix corresponds to, if any (for chip highlighting). */
    val activePreset: MixPreset?
        get() = if (tracks.any { it.solo || it.volume != 1f }) null
        else presets.firstOrNull { p -> tracks.all { it.muted == p.mutes(it.stem) } }
}

class MixerViewModel(application: Application, private val songId: String) : AndroidViewModel(application) {

    private val container = application.appContainer
    private var player: MultitrackPlayer? = null

    private val _state = MutableStateFlow(MixerUiState(songId = songId))
    val state: StateFlow<MixerUiState> = _state.asStateFlow()

    private val _share = MutableSharedFlow<Intent>(extraBufferCapacity = 1)
    val share: SharedFlow<Intent> = _share

    init {
        viewModelScope.launch {
            try {
                val song = container.repository.get(songId) ?: error("Música não encontrada")
                val engine = EngineType.parse(song.engine)
                val stems = engine.stems
                val (p, peaks) = withContext(Dispatchers.IO) {
                    val readers = stems.map { WavReader(container.repository.stemFile(songId, it)) }
                    val peaks = readers.map { it.peaks(PEAK_BUCKETS) }
                    MultitrackPlayer(getApplication(), readers) to peaks
                }
                player = p
                _state.update {
                    it.copy(
                        loading = false,
                        title = song.title,
                        engine = engine,
                        durationMs = p.durationMs,
                        tracks = stems.mapIndexed { i, stem -> TrackUi(stem, peaks = peaks[i]) },
                        masterPeaks = FloatArray(PEAK_BUCKETS) { b -> peaks.maxOf { pk -> pk[b] } },
                    )
                }
                launch { p.state.collect { ps -> _state.update { it.copy(player = ps) } } }
                while (true) {
                    _state.update { it.copy(positionMs = p.positionMs) }
                    delay(if (p.state.value.isPlaying) 33 else 200)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: "Erro ao abrir as faixas") }
            }
        }
    }

    fun togglePlay() { player?.toggle() }
    fun seekTo(ms: Long) { player?.seekTo(ms); _state.update { it.copy(positionMs = ms) } }
    fun seekBy(deltaMs: Long) { player?.seekBy(deltaMs) }
    fun cycleLoop() { player?.cycleLoop() }
    fun setSpeed(speed: Float) { player?.setSpeed(speed) }
    fun setSemitones(semitones: Int) { player?.setSemitones(semitones) }

    fun setVolume(stem: Stem, volume: Float) = editTrack(stem) { it.copy(volume = volume) }
    fun toggleMute(stem: Stem) = editTrack(stem) { it.copy(muted = !it.muted) }
    fun toggleSolo(stem: Stem) = editTrack(stem) { it.copy(solo = !it.solo) }

    fun applyPreset(preset: MixPreset) {
        _state.update { s -> s.copy(tracks = s.tracks.map { it.copy(muted = preset.mutes(it.stem), solo = false, volume = 1f) }) }
        pushGains()
    }

    fun exportMix() {
        viewModelScope.launch {
            val s = _state.value
            _state.update { it.copy(exportProgress = 0f) }
            try {
                val file = container.exporter.mixdown(
                    s.tracks.map { container.repository.stemFile(songId, it.stem) },
                    gains(s.tracks),
                    "${s.title} - ${describeMix(s.tracks)}",
                ) { p -> _state.update { it.copy(exportProgress = p) } }
                _share.emit(container.exporter.shareIntent(file))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = "Falha ao exportar: ${e.message}") }
            } finally {
                _state.update { it.copy(exportProgress = null) }
            }
        }
    }

    fun exportStem(stem: Stem) {
        viewModelScope.launch {
            val file = container.exporter.copyForShare(container.repository.stemFile(songId, stem), "${_state.value.title} - ${stem.label}")
            _share.emit(container.exporter.shareIntent(file))
        }
    }

    fun messageShown() { _state.update { it.copy(message = null) } }

    private fun editTrack(stem: Stem, change: (TrackUi) -> TrackUi) {
        _state.update { s -> s.copy(tracks = s.tracks.map { if (it.stem == stem) change(it) else it }) }
        pushGains()
    }

    private fun pushGains() { player?.setGains(gains(_state.value.tracks)) }

    override fun onCleared() {
        player?.close()
        player = null
    }

    companion object {
        private const val PEAK_BUCKETS = 180

        /** Effective linear gain per stem: solo overrides mute; slider uses a perceptual (squared) curve. */
        fun gains(tracks: List<TrackUi>): FloatArray {
            val anySolo = tracks.any { it.solo }
            return FloatArray(tracks.size) { i ->
                val t = tracks[i]
                val audible = if (anySolo) t.solo else !t.muted
                if (audible) t.volume * t.volume else 0f
            }
        }

        fun describeMix(tracks: List<TrackUi>): String {
            val g = gains(tracks)
            val on = tracks.filterIndexed { i, _ -> g[i] > 0f }.map { it.stem }
            return when {
                on.size == tracks.size -> "Mix"
                on == listOf(Stem.VOCALS) -> "Voz"
                on.isEmpty() -> "Silêncio"
                Stem.VOCALS !in on && on.size == tracks.size - 1 -> "Instrumental"
                else -> on.joinToString(" + ") { it.label }
            }
        }
    }
}

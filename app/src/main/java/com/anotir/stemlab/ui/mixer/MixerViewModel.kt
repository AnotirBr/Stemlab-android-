package com.anotir.stemlab.ui.mixer

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.anotir.stemlab.appContainer
import com.anotir.stemlab.dsp.WavReader
import com.anotir.stemlab.player.MultitrackPlayer
import com.anotir.stemlab.separation.Stem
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

enum class MixPreset(val label: String) {
    ORIGINAL("Original"),
    KARAOKE("Karaokê"),
    ACAPELLA("Só voz"),
    NO_DRUMS("Sem bateria"),
    NO_BASS("Sem baixo"),
}

data class MixerUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val title: String = "",
    val tracks: List<TrackUi> = Stem.entries.map { TrackUi(it) },
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val player: MultitrackPlayer.State = MultitrackPlayer.State(),
    val exportProgress: Float? = null,
    val message: String? = null,
)

class MixerViewModel(application: Application, private val songId: String) : AndroidViewModel(application) {

    private val container = application.appContainer
    private var player: MultitrackPlayer? = null

    private val _state = MutableStateFlow(MixerUiState())
    val state: StateFlow<MixerUiState> = _state.asStateFlow()

    private val _share = MutableSharedFlow<Intent>(extraBufferCapacity = 1)
    val share: SharedFlow<Intent> = _share

    init {
        viewModelScope.launch {
            try {
                val song = container.repository.get(songId) ?: error("Música não encontrada")
                val (p, peaks) = withContext(Dispatchers.IO) {
                    val readers = Stem.entries.map { WavReader(container.repository.stemFile(songId, it)) }
                    val peaks = readers.map { it.peaks(PEAK_BUCKETS) }
                    MultitrackPlayer(getApplication(), readers) to peaks
                }
                player = p
                _state.update { s ->
                    s.copy(
                        loading = false,
                        title = song.title,
                        durationMs = p.durationMs,
                        tracks = s.tracks.mapIndexed { i, t -> t.copy(peaks = peaks[i]) },
                    )
                }
                launch { p.state.collect { ps -> _state.update { it.copy(player = ps) } } }
                while (true) {
                    _state.update { it.copy(positionMs = p.positionMs) }
                    delay(if (p.state.value.isPlaying) 33 else 200)
                }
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
        _state.update { s ->
            s.copy(tracks = s.tracks.map { t ->
                val muted = when (preset) {
                    MixPreset.ORIGINAL -> false
                    MixPreset.KARAOKE -> t.stem == Stem.VOCALS
                    MixPreset.ACAPELLA -> t.stem != Stem.VOCALS
                    MixPreset.NO_DRUMS -> t.stem == Stem.DRUMS
                    MixPreset.NO_BASS -> t.stem == Stem.BASS
                }
                t.copy(muted = muted, solo = false, volume = 1f)
            })
        }
        pushGains()
    }

    fun exportMix() { viewModelScope.launch {
        val s = _state.value
        val label = describeMix(s.tracks)
        _state.update { it.copy(exportProgress = 0f) }
        try {
            val file = container.exporter.mixdown(
                Stem.entries.map { container.repository.stemFile(songId, it) },
                gains(s.tracks),
                "${s.title} - $label",
            ) { p -> _state.update { it.copy(exportProgress = p) } }
            _share.emit(container.exporter.shareIntent(file))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            _state.update { it.copy(message = "Falha ao exportar: ${e.message}") }
        } finally {
            _state.update { it.copy(exportProgress = null) }
        }
    } }

    fun exportStem(stem: Stem) { viewModelScope.launch {
        val file = container.exporter.copyForShare(container.repository.stemFile(songId, stem), "${_state.value.title} - ${stem.label}")
        _share.emit(container.exporter.shareIntent(file))
    } }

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
        private const val PEAK_BUCKETS = 240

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

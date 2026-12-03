package com.anotir.stemlab.ui.mixer

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.anotir.stemlab.appContainer
import com.anotir.stemlab.data.SongStatus
import com.anotir.stemlab.dsp.HarmonyGenerator
import com.anotir.stemlab.dsp.HarmonyInterval
import com.anotir.stemlab.dsp.KeyDetector
import com.anotir.stemlab.dsp.MusicalKey
import com.anotir.stemlab.dsp.StereoSource
import com.anotir.stemlab.dsp.WavReader
import com.anotir.stemlab.dsp.WavWriter
import com.anotir.stemlab.player.Delivery
import com.anotir.stemlab.player.ExportFormat
import com.anotir.stemlab.player.MultitrackPlayer
import com.anotir.stemlab.separation.EngineType
import com.anotir.stemlab.separation.Stem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class TrackUi(
    val stem: Stem,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val solo: Boolean = false,
    val peaks: FloatArray = FloatArray(0),
)

/** One-tap mixes, generated from the stems a song actually has. */
sealed class MixPreset(val label: String) {
    data object Original : MixPreset("Original")
    data object Karaoke : MixPreset("Karaokê")
    data object NoVoices : MixPreset("Sem vozes")
    data object Acapella : MixPreset("Só vozes")
    data class Without(val stem: Stem) : MixPreset("Sem ${stem.shortLabel}")

    fun mutes(stem: Stem): Boolean = when (this) {
        Original -> false
        Karaoke -> stem == Stem.LEAD_VOCALS || stem == Stem.VOCALS
        NoVoices -> stem.isVoice
        Acapella -> !stem.isVoice
        is Without -> stem == this.stem
    }

    companion object {
        fun forStems(stems: List<Stem>): List<MixPreset> = buildList {
            add(Original)
            add(Karaoke)
            if (Stem.BACKING_VOCALS in stems || Stem.HARMONY in stems) add(NoVoices)
            add(Acapella)
            if (Stem.BACKING_VOCALS in stems) add(Without(Stem.BACKING_VOCALS))
            stems.filter { !it.isVoice }.forEach { add(Without(it)) }
        }
    }
}

/** Short-lived message, optionally with a file the user can share from the snackbar. */
data class Snack(val text: String, val delivery: Delivery? = null)

data class HarmonyUi(
    val interval: HarmonyInterval = HarmonyInterval.THIRD_ABOVE,
    val generating: Boolean = false,
    /** Description of the existing harmony track, e.g. "Terça acima • Lá menor". */
    val description: String? = null,
)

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
    /** Key of the original recording; null while unknown. */
    val key: MusicalKey? = null,
    val detectingKey: Boolean = false,
    val harmony: HarmonyUi = HarmonyUi(),
    val exportFormat: ExportFormat = ExportFormat.M4A,
    /** Non-null while a download/export is running. */
    val exportProgress: Float? = null,
    val snack: Snack? = null,
    /** Set while the rest of the song is still being separated, e.g. "Separando instrumentos • 63%". */
    val processing: String? = null,
) {
    val presets: List<MixPreset> get() = MixPreset.forStems(tracks.map { it.stem })

    /** The preset the current mix corresponds to, if any (for chip highlighting). */
    val activePreset: MixPreset?
        get() = if (tracks.any { it.solo || it.volume != 1f }) null
        else presets.firstOrNull { p -> tracks.all { it.muted == p.mutes(it.stem) } }

    /** Key as heard right now, including the user's transposition. */
    val soundingKey: MusicalKey? get() = key?.transposed(player.semitones)

    val hasVoice: Boolean get() = tracks.any { it.stem == Stem.LEAD_VOCALS || it.stem == Stem.VOCALS }
}

class MixerViewModel(application: Application, private val songId: String) : AndroidViewModel(application) {

    private val container = application.appContainer
    private val repository = container.repository
    private val prefs = application.getSharedPreferences("mixer", Context.MODE_PRIVATE)
    private var player: MultitrackPlayer? = null
    private var playerJob: Job? = null
    private val playerLock = Mutex()

    private val _state = MutableStateFlow(
        MixerUiState(
            songId = songId,
            exportFormat = ExportFormat.entries.firstOrNull { it.name == prefs.getString(KEY_FORMAT, null) } ?: ExportFormat.M4A,
            harmony = HarmonyUi(description = prefs.getString(harmonyKey(), null)),
        ),
    )
    val state: StateFlow<MixerUiState> = _state.asStateFlow()

    private val _share = MutableSharedFlow<Intent>(extraBufferCapacity = 1)
    val share: SharedFlow<Intent> = _share

    init {
        viewModelScope.launch {
            try {
                val song = repository.get(songId) ?: error("Música não encontrada")
                _state.update {
                    it.copy(
                        title = song.title,
                        engine = EngineType.parse(song.engine),
                        key = if (song.keyRoot >= 0) MusicalKey(song.keyRoot, song.keyMinor) else null,
                    )
                }
                loadPlayer()
                if (song.keyRoot < 0) detectKey()
                watchSeparation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: "Erro ao abrir as faixas") }
            }
        }
    }

    /** (Re)creates the player from the stems on disk, keeping position, tempo, pitch and track settings. */
    private suspend fun loadPlayer() = playerLock.withLock { loadPlayerLocked() }

    private suspend fun loadPlayerLocked() {
        val previous = player
        val wasPlaying = previous?.state?.value?.isPlaying == true
        val position = previous?.positionMs ?: 0L
        val prevState = previous?.state?.value
        previous?.pause()
        playerJob?.cancel()

        val stems = repository.availableStems(songId)
        check(stems.isNotEmpty()) { "As faixas desta música não foram encontradas" }
        val (p, peaks) = withContext(Dispatchers.IO) {
            previous?.close()
            val readers = stems.map { WavReader(repository.stemFile(songId, it)) }
            MultitrackPlayer(getApplication(), readers) to readers.map { it.peaks(PEAK_BUCKETS) }
        }
        player = p
        val old = _state.value.tracks.associateBy { it.stem }
        val tracks = stems.mapIndexed { i, stem ->
            (old[stem] ?: TrackUi(stem, volume = if (stem == Stem.HARMONY) 0.85f else 1f)).copy(peaks = peaks[i])
        }
        _state.update {
            it.copy(
                loading = false,
                durationMs = p.durationMs,
                tracks = tracks,
                masterPeaks = FloatArray(PEAK_BUCKETS) { b -> peaks.maxOf { pk -> pk[b] } },
            )
        }
        p.setGains(gains(tracks))
        if (prevState != null) {
            p.setSpeed(prevState.speed)
            p.setSemitones(prevState.semitones)
        }
        p.seekTo(position)
        if (wasPlaying) p.play()

        playerJob = viewModelScope.launch {
            launch { p.state.collect { ps -> _state.update { it.copy(player = ps) } } }
            while (true) {
                _state.update { it.copy(positionMs = p.positionMs) }
                delay(if (p.state.value.isPlaying) 33 else 200)
            }
        }
    }

    /** While separation continues in the background, pick up each newly finished track. */
    private fun watchSeparation() {
        viewModelScope.launch {
            repository.observe(songId).collect { song ->
                song ?: return@collect
                val busy = song.status == SongStatus.PROCESSING || song.status == SongStatus.QUEUED
                _state.update {
                    it.copy(processing = if (busy) "${song.stage ?: "Processando"} • ${(song.progress * 100).toInt()}%" else null)
                }
                if (song.keyRoot >= 0 && _state.value.key == null) {
                    _state.update { it.copy(key = MusicalKey(song.keyRoot, song.keyMinor)) }
                }
                val onDisk = withContext(Dispatchers.IO) { repository.availableStems(songId) }
                if (onDisk.isNotEmpty() && onDisk != _state.value.tracks.map { it.stem }) {
                    loadPlayer()
                    if (!busy) _state.update { it.copy(snack = Snack("Separação concluída: todas as faixas prontas")) }
                }
            }
        }
    }

    // --- Transport ---
    fun togglePlay() { player?.toggle() }
    fun seekTo(ms: Long) { player?.seekTo(ms); _state.update { it.copy(positionMs = ms) } }
    fun seekBy(deltaMs: Long) { player?.seekBy(deltaMs) }
    fun cycleLoop() { player?.cycleLoop() }
    fun setSpeed(speed: Float) { player?.setSpeed(speed) }
    fun setSemitones(semitones: Int) { player?.setSemitones(semitones) }

    // --- Mixing ---
    fun setVolume(stem: Stem, volume: Float) = editTrack(stem) { it.copy(volume = volume) }
    fun toggleMute(stem: Stem) = editTrack(stem) { it.copy(muted = !it.muted) }
    fun toggleSolo(stem: Stem) = editTrack(stem) { it.copy(solo = !it.solo) }

    fun applyPreset(preset: MixPreset) {
        _state.update { s ->
            s.copy(tracks = s.tracks.map { it.copy(muted = preset.mutes(it.stem), solo = false, volume = if (it.stem == Stem.HARMONY) it.volume else 1f) })
        }
        pushGains()
    }

    private fun editTrack(stem: Stem, change: (TrackUi) -> TrackUi) {
        _state.update { s -> s.copy(tracks = s.tracks.map { if (it.stem == stem) change(it) else it }) }
        pushGains()
    }

    private fun pushGains() { player?.setGains(gains(_state.value.tracks)) }

    // --- Key ---
    private fun detectKey() {
        viewModelScope.launch {
            _state.update { it.copy(detectingKey = true) }
            try {
                val stems = repository.availableStems(songId).filter { !it.isVoice }.ifEmpty { repository.availableStems(songId) }
                val key = withContext(Dispatchers.Default) {
                    val readers = stems.map { WavReader(repository.stemFile(songId, it)) }
                    try {
                        KeyDetector.detect(SummingSource(readers)).key
                    } finally {
                        readers.forEach { it.close() }
                    }
                }
                repository.setKey(songId, key.root, key.minor)
                _state.update { it.copy(key = key) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Leave the key unknown; the user can still pick it manually.
            } finally {
                _state.update { it.copy(detectingKey = false) }
            }
        }
    }

    /** Manual correction of the detected key. */
    fun setKey(key: MusicalKey) {
        _state.update { it.copy(key = key) }
        viewModelScope.launch { repository.setKey(songId, key.root, key.minor) }
    }

    // --- Second voice ---
    fun setHarmonyInterval(interval: HarmonyInterval) = _state.update { it.copy(harmony = it.harmony.copy(interval = interval)) }

    fun generateHarmony() {
        val s = _state.value
        val key = s.key ?: return
        val interval = s.harmony.interval
        val source = listOf(Stem.LEAD_VOCALS, Stem.VOCALS).map { repository.stemFile(songId, it) }.firstOrNull { it.exists() } ?: return
        _state.update { it.copy(harmony = it.harmony.copy(generating = true)) }
        viewModelScope.launch {
            try {
                val target = repository.stemFile(songId, Stem.HARMONY)
                withContext(Dispatchers.Default) {
                    val mono = WavReader(source).use { reader ->
                        val n = reader.frameCount.toInt()
                        val l = FloatArray(n); val r = FloatArray(n)
                        reader.read(0, l, r, 0, n)
                        for (i in 0 until n) l[i] = 0.5f * (l[i] + r[i])
                        l
                    }
                    val harmony = HarmonyGenerator.generate(mono, 44_100, key, interval)
                    val tmp = File(target.parentFile, "harmony.tmp")
                    WavWriter(tmp, 44_100).use { w ->
                        var o = 0
                        while (o < harmony.size) {
                            val n = minOf(65_536, harmony.size - o)
                            w.write(harmony, harmony, o, n)
                            o += n
                        }
                    }
                    target.delete()
                    check(tmp.renameTo(target)) { "Falha ao salvar a 2ª voz" }
                }
                val description = "${interval.label} • ${key.displayName}"
                prefs.edit().putString(harmonyKey(), description).apply()
                _state.update { it.copy(harmony = it.harmony.copy(description = description)) }
                loadPlayer()
                _state.update { it.copy(snack = Snack("2ª voz criada: ${interval.label.lowercase()} em ${key.displayName}")) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(snack = Snack("Não foi possível criar a 2ª voz: ${e.message}")) }
            } finally {
                _state.update { it.copy(harmony = it.harmony.copy(generating = false)) }
            }
        }
    }

    fun removeHarmony() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.stemFile(songId, Stem.HARMONY).delete() }
            prefs.edit().remove(harmonyKey()).apply()
            _state.update { it.copy(harmony = it.harmony.copy(description = null)) }
            loadPlayer()
        }
    }

    // --- Download / share ---
    fun setExportFormat(format: ExportFormat) {
        prefs.edit().putString(KEY_FORMAT, format.name).apply()
        _state.update { it.copy(exportFormat = format) }
    }

    /** Saves one stem, or the current mix when [stem] is null, to Downloads/StemLab. */
    fun download(stem: Stem?, shareAfter: Boolean = false) {
        if (_state.value.exportProgress != null) return
        viewModelScope.launch {
            val s = _state.value
            _state.update { it.copy(exportProgress = 0f) }
            var temp: File? = null
            try {
                val wav = if (stem != null) {
                    repository.stemFile(songId, stem)
                } else {
                    container.exporter.mixdown(
                        s.tracks.map { repository.stemFile(songId, it.stem) },
                        gains(s.tracks),
                    ) { p -> _state.update { it.copy(exportProgress = p * 0.5f) } }.also { temp = it }
                }
                val base = if (stem == null) 0.5f else 0f
                val name = "${s.title} - ${stem?.label ?: describeMix(s.tracks)}"
                val delivery = container.exporter.deliver(wav, name, s.exportFormat) { p ->
                    _state.update { it.copy(exportProgress = base + p * (1f - base)) }
                }
                if (shareAfter || delivery.savedTo == null) {
                    _share.emit(container.exporter.shareIntent(delivery))
                } else {
                    _state.update { it.copy(snack = Snack("Salvo em ${delivery.savedTo}", delivery)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(snack = Snack("Falha ao salvar: ${e.message}")) }
            } finally {
                temp?.delete()
                _state.update { it.copy(exportProgress = null) }
            }
        }
    }

    fun share(delivery: Delivery) {
        _share.tryEmit(container.exporter.shareIntent(delivery))
    }

    fun snackShown() { _state.update { it.copy(snack = null) } }

    override fun onCleared() {
        playerJob?.cancel()
        player?.close()
        player = null
    }

    private fun harmonyKey() = "harmony-$songId"

    /** Sums several stems (sample-aligned) into one source, e.g. the instrumental for key detection. */
    private class SummingSource(private val readers: List<WavReader>) : StereoSource {
        private var position = 0L
        private val scratchL = FloatArray(8192)
        private val scratchR = FloatArray(8192)
        override val length: Long = readers.maxOf { it.frameCount }
        override fun read(left: FloatArray, right: FloatArray, offset: Int, count: Int): Int {
            val n = minOf(count.toLong(), length - position, scratchL.size.toLong()).toInt()
            if (n <= 0) return 0
            left.fill(0f, offset, offset + n); right.fill(0f, offset, offset + n)
            for (reader in readers) {
                val got = reader.read(position, scratchL, scratchR, 0, n)
                for (i in 0 until got) { left[offset + i] += scratchL[i]; right[offset + i] += scratchR[i] }
            }
            position += n
            return n
        }
    }

    companion object {
        private const val PEAK_BUCKETS = 180
        private const val KEY_FORMAT = "format"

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
            val voices = tracks.map { it.stem }.filter { it.isVoice }
            val instruments = tracks.map { it.stem }.filter { !it.isVoice }
            return when {
                on.size == tracks.size -> "Mix"
                on.isEmpty() -> "Silêncio"
                on.size == 1 -> on.first().label
                on.all { it.isVoice } -> "Vozes"
                on.none { it.isVoice } && on.containsAll(instruments) -> "Instrumental"
                on.containsAll(instruments) && Stem.LEAD_VOCALS in voices && Stem.LEAD_VOCALS !in on -> "Karaokê"
                else -> on.joinToString(" + ") { it.label }
            }
        }
    }
}

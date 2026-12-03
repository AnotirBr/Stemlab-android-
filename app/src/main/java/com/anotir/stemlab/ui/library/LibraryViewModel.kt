package com.anotir.stemlab.ui.library

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.anotir.stemlab.appContainer
import com.anotir.stemlab.data.Song
import com.anotir.stemlab.separation.EngineType
import com.anotir.stemlab.work.SeparationWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class LibraryViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = application.appContainer.repository
    private val prefs = application.getSharedPreferences("ui", Context.MODE_PRIVATE)

    val songs: StateFlow<List<Song>?> =
        repository.songs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Phones with < ~4 GB RAM may not fit HT-Demucs; we still allow it but warn and default to FAST. */
    val lowMemoryDevice: Boolean = run {
        val info = ActivityManager.MemoryInfo()
        application.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        info.totalMem < 3_800_000_000L
    }

    private val _pendingImport = MutableStateFlow<Uri?>(null)
    /** A picked file waiting for the user to choose the separation quality. */
    val pendingImport: StateFlow<Uri?> = _pendingImport.asStateFlow()

    private val _preferredEngine = MutableStateFlow(
        prefs.getString(KEY_ENGINE, null)?.let(EngineType::parse)
            ?: if (lowMemoryDevice) EngineType.FAST else EngineType.VOICES,
    )
    val preferredEngine: StateFlow<EngineType> = _preferredEngine.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    private val enginePrefs = application.getSharedPreferences(SeparationWorker.PREFS, Context.MODE_PRIVATE)

    private val _pendingDurationMs = MutableStateFlow<Long?>(null)
    /** Duration of the picked file, for time estimates (null while unknown). */
    val pendingDurationMs: StateFlow<Long?> = _pendingDurationMs.asStateFlow()

    fun onFilePicked(uri: Uri) {
        _pendingImport.value = uri
        _pendingDurationMs.value = null
        viewModelScope.launch {
            _pendingDurationMs.value = withContext(Dispatchers.IO) {
                runCatching {
                    MediaMetadataRetriever().run {
                        try {
                            setDataSource(getApplication(), uri)
                            extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        } finally {
                            release()
                        }
                    }
                }.getOrNull()
            }
        }
    }

    fun cancelImport() { _pendingImport.value = null }

    /** Learned on this phone after the first separation with each engine; a sensible guess until then. */
    fun speedFactor(engine: EngineType): Pair<Float, Boolean> {
        val learned = enginePrefs.getFloat(SeparationWorker.speedKey(engine), -1f)
        return if (learned > 0f) learned to true else engine.defaultSpeedFactor to false
    }

    fun confirmImport(engine: EngineType) {
        val uri = _pendingImport.value ?: return
        _pendingImport.value = null
        _preferredEngine.value = engine
        prefs.edit().putString(KEY_ENGINE, engine.name).apply()
        viewModelScope.launch {
            runCatching { repository.import(uri, engine) }
                .onSuccess { _messages.emit("Separação iniciada. Pode sair do app, avisamos quando terminar.") }
                .onFailure { _messages.emit("Não foi possível importar: ${it.message}") }
        }
    }

    fun retry(id: String, engine: EngineType? = null) { viewModelScope.launch { repository.retry(id, engine) } }
    fun delete(id: String) { viewModelScope.launch { repository.delete(id) } }
    fun rename(id: String, title: String) { viewModelScope.launch { if (title.isNotBlank()) repository.rename(id, title) } }

    private companion object {
        const val KEY_ENGINE = "engine"
    }
}

package com.anotir.stemlab.ui.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.anotir.stemlab.appContainer
import com.anotir.stemlab.data.Song
import com.anotir.stemlab.data.SongRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class LibraryViewModel(private val repository: SongRepository) : ViewModel() {

    val songs: StateFlow<List<Song>?> =
        repository.songs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    fun import(uri: Uri) = viewModelScope.launch {
        runCatching { repository.import(uri) }
            .onSuccess { _messages.emit("Música adicionada. A separação começou.") }
            .onFailure { _messages.emit("Não foi possível importar: ${it.message}") }
    }

    fun retry(id: String) = viewModelScope.launch { repository.retry(id) }
    fun delete(id: String) = viewModelScope.launch { repository.delete(id) }
    fun rename(id: String, title: String) = viewModelScope.launch { if (title.isNotBlank()) repository.rename(id, title) }

    companion object {
        val Factory = viewModelFactory {
            initializer { LibraryViewModel(this[APPLICATION_KEY]!!.appContainer.repository) }
        }
    }
}

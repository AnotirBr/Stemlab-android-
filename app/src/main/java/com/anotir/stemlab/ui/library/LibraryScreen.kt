package com.anotir.stemlab.ui.library

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.anotir.stemlab.data.Song
import com.anotir.stemlab.data.SongStatus
import com.anotir.stemlab.separation.Stem
import com.anotir.stemlab.ui.components.formatTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    sharedUri: Uri?,
    onSharedUriConsumed: () -> Unit,
    onOpenSong: (String) -> Unit,
    vm: LibraryViewModel = viewModel(factory = LibraryViewModel.Factory),
) {
    val songs by vm.songs.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            vm.import(uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(sharedUri) {
        if (sharedUri != null) {
            vm.import(sharedUri)
            onSharedUriConsumed()
        }
    }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    var renaming by remember { mutableStateOf<Song?>(null) }
    var deleting by remember { mutableStateOf<Song?>(null) }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text("StemLab") },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.largeTopAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { picker.launch(arrayOf("audio/*", "video/*")) },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text("Importar música") },
                containerColor = MaterialTheme.colorScheme.primary,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        val list = songs
        when {
            list == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            list.isEmpty() -> EmptyState(Modifier.padding(padding))
            else -> LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(list, key = { it.id }) { song ->
                    SongCard(
                        song = song,
                        onClick = { if (song.status == SongStatus.READY) onOpenSong(song.id) },
                        onRetry = { vm.retry(song.id) },
                        onRename = { renaming = song },
                        onDelete = { deleting = song },
                    )
                }
            }
        }
    }

    renaming?.let { song ->
        var text by rememberSaveable(song.id) { mutableStateOf(song.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Renomear") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { vm.rename(song.id, text); renaming = null }) { Text("Salvar") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancelar") } },
        )
    }
    deleting?.let { song ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Excluir música?") },
            text = { Text("\"${song.title}\" e todas as faixas separadas serão removidas do aparelho.") },
            confirmButton = { TextButton(onClick = { vm.delete(song.id); deleting = null }) { Text("Excluir") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
            listOf(36, 56, 28, 44).zip(Stem.entries).forEach { (h, stem) ->
                Box(Modifier.width(14.dp).height(h.dp).clip(RoundedCornerShape(4.dp)).background(Color(stem.colorArgb)))
            }
        }
        Spacer(Modifier.height(24.dp))
        Text("Separe qualquer música", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "Importe um áudio ou vídeo e a IA separa voz, bateria, baixo e outros instrumentos — tudo no seu celular, sem enviar nada para a internet.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SongCard(
    song: Song,
    onClick: () -> Unit,
    onRetry: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).animateContentSize(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(
                        Brush.linearGradient(Stem.entries.map { Color(it.colorArgb).copy(alpha = 0.85f) }),
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (song.status == SongStatus.FAILED) Icons.Filled.ErrorOutline
                        else if (song.status == SongStatus.READY) Icons.Filled.GraphicEq else Icons.Filled.MusicNote,
                        null, tint = Color.White,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle(song), style = MaterialTheme.typography.labelMedium, color = statusColor(song), maxLines = 2)
                }
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Opções") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (song.status == SongStatus.FAILED) {
                            DropdownMenuItem(text = { Text("Tentar novamente") }, onClick = { menu = false; onRetry() })
                        }
                        DropdownMenuItem(text = { Text("Renomear") }, onClick = { menu = false; onRename() })
                        DropdownMenuItem(text = { Text("Excluir") }, onClick = { menu = false; onDelete() })
                    }
                }
            }
            if (song.status == SongStatus.PROCESSING || song.status == SongStatus.QUEUED) {
                Spacer(Modifier.height(12.dp))
                if (song.status == SongStatus.QUEUED) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)))
                } else {
                    LinearProgressIndicator(
                        progress = { song.progress },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                    )
                }
            }
            if (song.status == SongStatus.FAILED) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onRetry) { Text("Tentar novamente") }
            }
        }
    }
}

@Composable
private fun statusColor(song: Song) = when (song.status) {
    SongStatus.FAILED -> MaterialTheme.colorScheme.error
    SongStatus.READY -> MaterialTheme.colorScheme.onSurfaceVariant
    else -> MaterialTheme.colorScheme.primary
}

private fun subtitle(song: Song): String = when (song.status) {
    SongStatus.QUEUED -> "Na fila…"
    SongStatus.PROCESSING -> "${song.stage ?: "Processando"} • ${(song.progress * 100).toInt()}%"
    SongStatus.READY -> buildString {
        append("4 faixas • ").append(formatTime(song.durationMs))
        if (song.processingMs > 0) append(" • separado em ").append(formatTime(song.processingMs))
    }
    SongStatus.FAILED -> "Falhou: ${song.error ?: "erro desconhecido"}"
}

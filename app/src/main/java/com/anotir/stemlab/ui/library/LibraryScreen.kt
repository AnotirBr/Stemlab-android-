package com.anotir.stemlab.ui.library

import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.anotir.stemlab.data.Song
import com.anotir.stemlab.data.SongStatus
import com.anotir.stemlab.separation.EngineType
import com.anotir.stemlab.separation.Stem
import com.anotir.stemlab.ui.components.SongCover
import com.anotir.stemlab.ui.components.formatTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    sharedUri: Uri?,
    onSharedUriConsumed: () -> Unit,
    onOpenSong: (String) -> Unit,
    vm: LibraryViewModel = viewModel(),
) {
    val songs by vm.songs.collectAsStateWithLifecycle()
    val pending by vm.pendingImport.collectAsStateWithLifecycle()
    val preferred by vm.preferredEngine.collectAsStateWithLifecycle()
    val pendingDuration by vm.pendingDurationMs.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.onFilePicked(uri)
    }

    LaunchedEffect(sharedUri) {
        if (sharedUri != null) {
            vm.onFilePicked(sharedUri)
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
                title = { Text("Suas músicas", fontWeight = FontWeight.Bold) },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { picker.launch(arrayOf("audio/*", "video/*")) },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text("Nova música") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = Color.White,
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
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(list, key = { it.id }) { song ->
                    SongCard(
                        song = song,
                        modifier = Modifier.animateItem(),
                        onClick = { if (song.status == SongStatus.READY || song.playable) onOpenSong(song.id) },
                        onRetry = { engine -> vm.retry(song.id, engine) },
                        onRename = { renaming = song },
                        onDelete = { deleting = song },
                    )
                }
            }
        }
    }

    if (pending != null) {
        EngineSheet(
            initial = preferred,
            lowMemory = vm.lowMemoryDevice,
            estimate = { engine ->
                pendingDuration?.let { d ->
                    val (factor, learned) = vm.speedFactor(engine)
                    val minutes = (d * factor / 60_000f)
                    val text = if (minutes < 1f) "menos de 1 min" else "≈ ${Math.round(minutes)} min"
                    if (learned) "$text neste celular" else "$text (estimativa)"
                }
            },
            onDismiss = vm::cancelImport,
            onConfirm = { engine ->
                vm.confirmImport(engine)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
        )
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EngineSheet(
    initial: EngineType,
    lowMemory: Boolean,
    estimate: (EngineType) -> String?,
    onDismiss: () -> Unit,
    onConfirm: (EngineType) -> Unit,
) {
    var selected by remember { mutableStateOf(initial) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            Text("Como separar?", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                "Tudo é processado no seu celular. Você pode sair do app enquanto separa.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            EngineType.entries.forEach { engine ->
                val isSelected = engine == selected
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    border = if (isSelected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(16.dp)).clickable { selected = engine },
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                        RadioButton(selected = isSelected, onClick = { selected = engine })
                        Column(Modifier.weight(1f).padding(top = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(engine.label, style = MaterialTheme.typography.titleMedium)
                                estimate(engine)?.let { eta ->
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        eta,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White,
                                        modifier = Modifier.clip(RoundedCornerShape(6.dp))
                                            .background(MaterialTheme.colorScheme.primary).padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(engine.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(10.dp))
                            StemIconRow(engine.stems)
                            if (engine == EngineType.HIGH_QUALITY && lowMemory) {
                                Spacer(Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.WarningAmber, null, tint = Color(0xFFFFB020), modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "Este celular tem pouca memória; pode não funcionar.",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color(0xFFFFB020),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = { onConfirm(selected) },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(14.dp),
            ) { Text("Separar faixas", style = MaterialTheme.typography.titleMedium) }
        }
    }
}

@Composable
private fun StemIconRow(stems: List<Stem>) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        stems.forEach { stem ->
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(Color(stem.colorArgb).copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(stem.icon), stem.label, tint = Color(stem.colorArgb), modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
            initialValue = 0.6f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "alpha",
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EngineType.HIGH_QUALITY.stems.forEach { stem ->
                Box(
                    Modifier.size(38.dp).alpha(pulse).clip(CircleShape).background(Color(stem.colorArgb).copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(painterResource(stem.icon), null, tint = Color(stem.colorArgb), modifier = Modifier.size(20.dp)) }
            }
        }
        Spacer(Modifier.height(28.dp))
        Text("Separe qualquer música", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(10.dp))
        Text(
            "Voz principal, vozes de apoio, bateria, baixo, guitarra, piano e outros em faixas independentes, e ainda uma 2ª voz gerada pela IA. Toque em \"Nova música\" para começar.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun SongCard(
    song: Song,
    modifier: Modifier,
    onClick: () -> Unit,
    onRetry: (EngineType?) -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val engine = EngineType.parse(song.engine)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable(onClick = onClick).animateContentSize(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SongCover(song.id, Modifier.size(56.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(2.dp))
                    when (song.status) {
                        SongStatus.READY -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${formatTime(song.durationMs)}  •  ",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            engine.stems.forEach { stem ->
                                Box(Modifier.padding(end = 3.dp).size(7.dp).clip(CircleShape).background(Color(stem.colorArgb)))
                            }
                            Text(
                                " ${engine.stems.size} faixas",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        SongStatus.FAILED -> Text(
                            song.error ?: "Erro desconhecido",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                        )
                        else -> Text(
                            processingLabel(song),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Opções") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Renomear") }, onClick = { menu = false; onRename() })
                        DropdownMenuItem(text = { Text("Excluir") }, onClick = { menu = false; onDelete() })
                    }
                }
            }
            if (song.status == SongStatus.PROCESSING && song.playable) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "▶ Toque para já ouvir voz e instrumental",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
            if (song.status == SongStatus.PROCESSING || song.status == SongStatus.QUEUED) {
                Spacer(Modifier.height(10.dp))
                if (song.status == SongStatus.QUEUED || song.progress <= 0f) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)))
                } else {
                    LinearProgressIndicator(
                        progress = { song.progress },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                        drawStopIndicator = {},
                    )
                }
            }
            if (song.status == SongStatus.FAILED) {
                Row(Modifier.padding(top = 6.dp)) {
                    TextButton(onClick = { onRetry(null) }) { Text("Tentar de novo") }
                    if (engine == EngineType.HIGH_QUALITY) {
                        TextButton(onClick = { onRetry(EngineType.FAST) }) { Text("Usar modo Rápido") }
                    }
                }
            }
        }
    }
}

/** "Separando instrumentos • 42% • ~2 min" — remaining time is estimated from the observed rate. */
@Composable
private fun processingLabel(song: Song): String {
    if (song.status == SongStatus.QUEUED) return "Na fila…"
    val first = remember(song.id) { mutableStateOf<Pair<Float, Long>?>(null) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(song.progress) { now = SystemClock.elapsedRealtime() }
    if (first.value == null && song.progress > 0.18f) first.value = song.progress to now
    val pct = (song.progress * 100).toInt()
    val base = "${song.stage ?: "Processando"} • $pct%"
    val (p0, t0) = first.value ?: return base
    val dp = song.progress - p0
    if (dp < 0.04f) return base
    val remainingMs = ((now - t0) / dp * (1f - song.progress)).toLong()
    val minutes = (remainingMs / 60_000).toInt()
    return base + if (minutes < 1) " • menos de 1 min" else " • ~$minutes min"
}

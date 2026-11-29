package com.anotir.stemlab.ui.mixer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.anotir.stemlab.separation.Stem
import com.anotir.stemlab.ui.components.formatTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MixerScreen(songId: String, onBack: () -> Unit) {
    val vm: MixerViewModel = viewModel(
        key = "mixer-$songId",
        factory = viewModelFactory { initializer { MixerViewModel(this[APPLICATION_KEY]!!, songId) } },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.share.collect { context.startActivity(it) } }
    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); vm.messageShown() }
    }
    var exportMenu by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
                actions = {
                    Box {
                        IconButton(onClick = { exportMenu = true }, enabled = !state.loading) {
                            Icon(Icons.Filled.IosShare, "Exportar")
                        }
                        DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Exportar mix atual (${MixerViewModel.describeMix(state.tracks)})") },
                                onClick = { exportMenu = false; vm.exportMix() },
                            )
                            Stem.entries.forEach { stem ->
                                DropdownMenuItem(text = { Text("Exportar ${stem.label}") }, onClick = { exportMenu = false; vm.exportStem(stem) })
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        when {
            state.loading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            state.error != null -> Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) {
                Text(state.error!!, color = MaterialTheme.colorScheme.error)
            }
            else -> Column(Modifier.fillMaxSize().padding(padding)) {
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Presets(onPreset = vm::applyPreset)
                    val progress = if (state.durationMs > 0) state.positionMs.toFloat() / state.durationMs else 0f
                    state.tracks.forEach { track ->
                        TrackRow(
                            track = track,
                            progress = progress,
                            anySolo = state.tracks.any { it.solo },
                            onVolume = { vm.setVolume(track.stem, it) },
                            onMute = { vm.toggleMute(track.stem) },
                            onSolo = { vm.toggleSolo(track.stem) },
                        )
                    }
                    SpeedPitch(state.player.speed, state.player.semitones, vm::setSpeed, vm::setSemitones)
                    Spacer(Modifier.height(8.dp))
                }
                Transport(state, vm)
            }
        }
    }

    state.exportProgress?.let { p ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Exportando…") },
            text = { LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
    }
}

@Composable
private fun Presets(onPreset: (MixPreset) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MixPreset.entries.forEach { preset ->
            FilterChip(selected = false, onClick = { onPreset(preset) }, label = { Text(preset.label) })
        }
    }
}

@Composable
private fun TrackRow(
    track: TrackUi,
    progress: Float,
    anySolo: Boolean,
    onVolume: (Float) -> Unit,
    onMute: () -> Unit,
    onSolo: () -> Unit,
) {
    val color = Color(track.stem.colorArgb)
    val audible = if (anySolo) track.solo else !track.muted
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (audible) color else color.copy(alpha = 0.3f)))
                Spacer(Modifier.width(8.dp))
                Text(
                    track.stem.label,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    color = if (audible) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ToggleBox("M", track.muted, MaterialTheme.colorScheme.error, onMute)
                Spacer(Modifier.width(6.dp))
                ToggleBox("S", track.solo, Color(0xFFFFC94D), onSolo)
            }
            Spacer(Modifier.height(8.dp))
            Waveform(track.peaks, progress, if (audible) color else color.copy(alpha = 0.25f), Modifier.fillMaxWidth().height(40.dp))
            Slider(
                value = track.volume,
                onValueChange = onVolume,
                colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color),
            )
        }
    }
}

@Composable
private fun ToggleBox(label: String, active: Boolean, activeColor: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) activeColor else Color.Transparent)
            .border(1.dp, if (active) activeColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontWeight = FontWeight.Bold, color = if (active) Color.Black else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Waveform(peaks: FloatArray, progress: Float, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        if (peaks.isEmpty()) return@Canvas
        val barWidth = size.width / peaks.size
        val mid = size.height / 2
        val playedUntil = progress * size.width
        for (i in peaks.indices) {
            val x = i * barWidth
            val h = (peaks[i].coerceIn(0.02f, 1f)) * size.height
            drawRoundRect(
                color = if (x <= playedUntil) color else color.copy(alpha = color.alpha * 0.35f),
                topLeft = Offset(x + barWidth * 0.15f, mid - h / 2),
                size = Size(barWidth * 0.7f, h),
                cornerRadius = CornerRadius(barWidth * 0.35f),
            )
        }
    }
}

@Composable
private fun SpeedPitch(speed: Float, semitones: Int, onSpeed: (Float) -> Unit, onSemitones: (Int) -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Velocidade", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text("${"%.2f".format(java.util.Locale.US, speed)}x", color = MaterialTheme.colorScheme.primary)
            }
            var local by remember(speed) { mutableFloatStateOf(speed) }
            Slider(
                value = local,
                onValueChange = { local = it },
                onValueChangeFinished = { onSpeed((local * 20).toInt() / 20f) },
                valueRange = 0.5f..1.5f,
                steps = 19,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Tom", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { onSemitones(semitones - 1) }) { Icon(Icons.Filled.Remove, "Baixar tom") }
                Text(
                    if (semitones > 0) "+$semitones" else "$semitones",
                    modifier = Modifier.width(36.dp),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                IconButton(onClick = { onSemitones(semitones + 1) }) { Icon(Icons.Filled.Add, "Subir tom") }
            }
        }
    }
}

@Composable
private fun Transport(state: MixerUiState, vm: MixerViewModel) {
    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
            var dragging by remember { mutableStateOf<Float?>(null) }
            val duration = state.durationMs.coerceAtLeast(1)
            Slider(
                value = dragging ?: (state.positionMs.toFloat() / duration).coerceIn(0f, 1f),
                onValueChange = { dragging = it },
                onValueChangeFinished = { dragging?.let { vm.seekTo((it * duration).toLong()) }; dragging = null },
            )
            Row {
                Text(formatTime(dragging?.let { (it * duration).toLong() } ?: state.positionMs), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(1f))
                Text(formatTime(state.durationMs), style = MaterialTheme.typography.labelMedium)
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val loop = state.player
                val loopLabel = when {
                    loop.loopStartFrame < 0 -> "A-B"
                    loop.loopEndFrame < 0 -> "A…"
                    else -> "A-B ✓"
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { vm.cycleLoop() }) {
                    Icon(
                        Icons.Filled.Repeat, "Repetir trecho",
                        tint = if (loop.loopStartFrame >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(loopLabel, style = MaterialTheme.typography.labelMedium)
                }
                IconButton(onClick = { vm.seekBy(-10_000) }) { Icon(Icons.Filled.Replay10, "Voltar 10s", Modifier.size(30.dp)) }
                FilledIconButton(
                    onClick = { vm.togglePlay() },
                    modifier = Modifier.size(68.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    Icon(
                        if (state.player.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (state.player.isPlaying) "Pausar" else "Tocar",
                        Modifier.size(38.dp),
                    )
                }
                IconButton(onClick = { vm.seekBy(10_000) }) { Icon(Icons.Filled.Forward10, "Avançar 10s", Modifier.size(30.dp)) }
                Spacer(Modifier.width(40.dp))
            }
        }
    }
}

package com.anotir.stemlab.ui.mixer

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.anotir.stemlab.ui.components.SongCover
import com.anotir.stemlab.ui.components.formatTime
import java.util.Locale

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
    var tuningSheet by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
                actions = {
                    Box {
                        IconButton(onClick = { exportMenu = true }, enabled = !state.loading && state.error == null) {
                            Icon(Icons.Filled.IosShare, "Exportar")
                        }
                        DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Mix atual (${MixerViewModel.describeMix(state.tracks)})", fontWeight = FontWeight.SemiBold) },
                                onClick = { exportMenu = false; vm.exportMix() },
                            )
                            state.tracks.forEach { track ->
                                DropdownMenuItem(
                                    text = { Text(track.stem.label) },
                                    leadingIcon = { Icon(painterResource(track.stem.icon), null, tint = Color(track.stem.colorArgb)) },
                                    onClick = { exportMenu = false; vm.exportStem(track.stem) },
                                )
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
                Text(state.error!!, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            }
            else -> Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item { Header(state) }
                    item { Presets(state, vm::applyPreset) }
                    items(state.tracks, key = { it.stem.id }) { track ->
                        TrackRow(
                            track = track,
                            progress = if (state.durationMs > 0) state.positionMs.toFloat() / state.durationMs else 0f,
                            anySolo = state.tracks.any { it.solo },
                            onVolume = { vm.setVolume(track.stem, it) },
                            onMute = { vm.toggleMute(track.stem) },
                            onSolo = { vm.toggleSolo(track.stem) },
                        )
                    }
                    item { Spacer(Modifier.height(8.dp)) }
                }
                Transport(state, vm, onOpenTuning = { tuningSheet = true })
            }
        }
    }

    if (tuningSheet) {
        TuningSheet(state.player.speed, state.player.semitones, vm::setSpeed, vm::setSemitones) { tuningSheet = false }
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
private fun Header(state: MixerUiState) {
    Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        SongCover(state.songId, Modifier.size(72.dp), corner = 16.dp)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(state.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(
                "${state.tracks.size} faixas • ${formatTime(state.durationMs)} • ${state.engine.label}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Presets(state: MixerUiState, onPreset: (MixPreset) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val active = state.activePreset
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        state.presets.forEach { preset ->
            val selected = preset == active
            Surface(
                shape = RoundedCornerShape(50),
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onPreset(preset)
                },
            ) {
                Text(
                    preset.label,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                )
            }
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
    val alpha by animateFloatAsState(if (audible) 1f else 0.35f, label = "alpha")
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(start = 12.dp, end = 10.dp, top = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.18f * alpha + 0.04f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(track.stem.icon), null, tint = color.copy(alpha = alpha), modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        track.stem.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f + 0.6f * alpha),
                    )
                    Text(
                        if (!audible) "silenciado" else "${(track.volume * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ToggleButton("M", track.muted, Color(0xFFFF6B6B), onMute)
                Spacer(Modifier.width(6.dp))
                ToggleButton("S", track.solo, Color(0xFFFFC94D), onSolo)
            }
            Spacer(Modifier.height(8.dp))
            Waveform(track.peaks, progress, color.copy(alpha = alpha), Modifier.fillMaxWidth().height(34.dp))
            Slider(
                value = track.volume,
                onValueChange = onVolume,
                modifier = Modifier.height(36.dp),
                colors = SliderDefaults.colors(
                    thumbColor = color,
                    activeTrackColor = color.copy(alpha = alpha),
                    inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            )
        }
    }
}

@Composable
private fun ToggleButton(label: String, active: Boolean, activeColor: Color, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val bg by animateColorAsState(if (active) activeColor else MaterialTheme.colorScheme.surfaceVariant, label = "bg")
    Box(
        Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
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
            val h = peaks[i].coerceIn(0.04f, 1f) * size.height
            drawRoundRect(
                color = if (x <= playedUntil) color else color.copy(alpha = color.alpha * 0.3f),
                topLeft = Offset(x + barWidth * 0.18f, mid - h / 2),
                size = Size(barWidth * 0.64f, h),
                cornerRadius = CornerRadius(barWidth * 0.32f),
            )
        }
    }
}

/** Overall waveform used as the seek bar: tap or drag anywhere to jump. Shows the A–B loop region. */
@Composable
private fun SeekWaveform(state: MixerUiState, onSeek: (Float) -> Unit, modifier: Modifier) {
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val seek by rememberUpdatedState(onSeek)
    val progress = dragFraction ?: if (state.durationMs > 0) state.positionMs.toFloat() / state.durationMs else 0f
    val primary = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    val loopColor = primary.copy(alpha = 0.18f)
    val totalFrames = state.durationMs * 44_100 / 1000
    Canvas(
        modifier
            .pointerInput(Unit) {
                detectTapGestures { seek((it.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragFraction = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { dragFraction?.let(seek); dragFraction = null },
                    onDragCancel = { dragFraction = null },
                ) { change, _ -> dragFraction = (change.position.x / size.width).coerceIn(0f, 1f) }
            },
    ) {
        val peaks = state.masterPeaks
        if (peaks.isEmpty()) return@Canvas
        val loop = state.player
        if (loop.loopStartFrame >= 0 && totalFrames > 0) {
            val a = loop.loopStartFrame.toFloat() / totalFrames * size.width
            val b = if (loop.loopEndFrame > 0) loop.loopEndFrame.toFloat() / totalFrames * size.width else a + 2f
            drawRect(loopColor, topLeft = Offset(a, 0f), size = Size(b - a, size.height))
        }
        val barWidth = size.width / peaks.size
        val mid = size.height / 2
        val playedUntil = progress * size.width
        for (i in peaks.indices) {
            val x = i * barWidth
            val h = peaks[i].coerceIn(0.05f, 1f) * size.height * 0.9f
            drawRoundRect(
                color = if (x <= playedUntil) primary else inactive,
                topLeft = Offset(x + barWidth * 0.2f, mid - h / 2),
                size = Size(barWidth * 0.6f, h),
                cornerRadius = CornerRadius(barWidth * 0.3f),
            )
        }
        drawRect(Color.White, topLeft = Offset(playedUntil - 1f, 0f), size = Size(2f, size.height))
    }
}

@Composable
private fun Transport(state: MixerUiState, vm: MixerViewModel, onOpenTuning: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        Column(Modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 10.dp)) {
            SeekWaveform(
                state,
                onSeek = { vm.seekTo((it * state.durationMs).toLong()) },
                modifier = Modifier.fillMaxWidth().height(48.dp),
            )
            Row(Modifier.padding(top = 4.dp)) {
                Text(formatTime(state.positionMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text(formatTime(state.durationMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val p = state.player
                TransportChip(
                    text = when {
                        p.loopStartFrame < 0 -> "A-B"
                        p.loopEndFrame < 0 -> "A…B"
                        else -> "Loop"
                    },
                    icon = { Icon(Icons.Filled.Repeat, null, Modifier.size(16.dp)) },
                    active = p.loopStartFrame >= 0,
                ) { haptics.performHapticFeedback(HapticFeedbackType.LongPress); vm.cycleLoop() }
                IconButton(onClick = { vm.seekBy(-10_000) }) { Icon(Icons.Filled.Replay10, "Voltar 10 segundos", Modifier.size(30.dp)) }
                FilledIconButton(
                    onClick = { vm.togglePlay() },
                    modifier = Modifier.size(64.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    Icon(
                        if (p.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (p.isPlaying) "Pausar" else "Tocar",
                        Modifier.size(36.dp),
                        tint = Color.White,
                    )
                }
                IconButton(onClick = { vm.seekBy(10_000) }) { Icon(Icons.Filled.Forward10, "Avançar 10 segundos", Modifier.size(30.dp)) }
                val tuned = p.speed != 1f || p.semitones != 0
                TransportChip(
                    text = if (tuned) "${speedText(p.speed)} ${semitoneText(p.semitones)}" else "Tom",
                    icon = null,
                    active = tuned,
                    onClick = onOpenTuning,
                )
            }
        }
    }
}

@Composable
private fun TransportChip(text: String, icon: (@Composable () -> Unit)?, active: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { icon(); Spacer(Modifier.width(4.dp)) }
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

private fun speedText(speed: Float) = String.format(Locale.US, "%.2fx", speed).replace(".00x", "x")
private fun semitoneText(st: Int) = when {
    st > 0 -> "+$st"
    st < 0 -> "$st"
    else -> ""
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TuningSheet(
    speed: Float,
    semitones: Int,
    onSpeed: (Float) -> Unit,
    onSemitones: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Velocidade e tom", style = MaterialTheme.typography.titleLarge)
            Text(
                "Mude o andamento sem alterar o tom, ou transponha sem alterar o andamento.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Velocidade", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(speedText(speed), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            var local by remember(speed) { mutableFloatStateOf(speed) }
            Slider(
                value = local,
                onValueChange = { local = it },
                onValueChangeFinished = { onSpeed(Math.round(local * 20) / 20f) },
                valueRange = 0.5f..1.5f,
                steps = 19,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0.5f, 0.75f, 1f, 1.25f).forEach { v ->
                    OutlinedButton(onClick = { onSpeed(v) }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(speedText(v)) }
                }
            }
            Spacer(Modifier.height(24.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Tom", style = MaterialTheme.typography.titleMedium)
                    Text("em semitons", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FilledIconButton(
                    onClick = { onSemitones(semitones - 1) },
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) { Icon(Icons.Filled.Remove, "Baixar meio tom") }
                Text(
                    if (semitones > 0) "+$semitones" else "$semitones",
                    modifier = Modifier.width(56.dp),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                )
                FilledIconButton(
                    onClick = { onSemitones(semitones + 1) },
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) { Icon(Icons.Filled.Add, "Subir meio tom") }
            }
            Spacer(Modifier.height(24.dp))
            OutlinedButton(
                onClick = { onSpeed(1f); onSemitones(0) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Restaurar original") }
        }
    }
}

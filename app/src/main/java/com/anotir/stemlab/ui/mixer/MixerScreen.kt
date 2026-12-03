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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.TextButton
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
import com.anotir.stemlab.dsp.HarmonyInterval
import com.anotir.stemlab.dsp.HarmonyPlanner
import com.anotir.stemlab.dsp.MusicalKey
import com.anotir.stemlab.player.ExportFormat
import com.anotir.stemlab.separation.Stem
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
    LaunchedEffect(state.snack) {
        val snack = state.snack ?: return@LaunchedEffect
        vm.snackShown()
        val result = snackbar.showSnackbar(
            message = snack.text,
            actionLabel = if (snack.delivery != null) "Compartilhar" else null,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) snack.delivery?.let(vm::share)
    }
    var exportMenu by remember { mutableStateOf(false) }
    var tuningSheet by remember { mutableStateOf(false) }
    var harmonySheet by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
                actions = {
                    if (state.hasVoice) {
                        TextButton(onClick = { harmonySheet = true }, enabled = !state.loading) {
                            Icon(painterResource(Stem.HARMONY.icon), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("2ª voz")
                        }
                    }
                    Box {
                        IconButton(onClick = { exportMenu = true }, enabled = !state.loading && state.error == null) {
                            Icon(Icons.Filled.Download, "Baixar")
                        }
                        DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Baixar mix atual (${MixerViewModel.describeMix(state.tracks)})", fontWeight = FontWeight.SemiBold) },
                                leadingIcon = { Icon(Icons.Filled.Download, null) },
                                onClick = { exportMenu = false; vm.download(null) },
                            )
                            DropdownMenuItem(
                                text = { Text("Compartilhar mix atual") },
                                leadingIcon = { Icon(Icons.Filled.Share, null) },
                                onClick = { exportMenu = false; vm.download(null, shareAfter = true) },
                            )
                            HorizontalDivider()
                            state.tracks.forEach { track ->
                                DropdownMenuItem(
                                    text = { Text("Baixar ${track.stem.label}") },
                                    leadingIcon = { Icon(painterResource(track.stem.icon), null, tint = Color(track.stem.colorArgb)) },
                                    onClick = { exportMenu = false; vm.download(track.stem) },
                                )
                            }
                            HorizontalDivider()
                            ExportFormat.entries.forEach { format ->
                                DropdownMenuItem(
                                    text = { Text(format.label, style = MaterialTheme.typography.labelMedium) },
                                    leadingIcon = { if (format == state.exportFormat) Icon(Icons.Filled.Check, null) else Spacer(Modifier.size(24.dp)) },
                                    onClick = { vm.setExportFormat(format) },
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
                    item { Header(state, onKeyClick = { harmonySheet = true }) }
                    state.processing?.let { text ->
                        item {
                            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    Text(
                                        "Você já pode ouvir as faixas prontas; as outras aparecem aqui sozinhas.",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                    item { Presets(state, vm::applyPreset) }
                    items(state.tracks, key = { it.stem.id }) { track ->
                        TrackRow(
                            track = track,
                            progress = if (state.durationMs > 0) state.positionMs.toFloat() / state.durationMs else 0f,
                            anySolo = state.tracks.any { it.solo },
                            onVolume = { vm.setVolume(track.stem, it) },
                            onMute = { vm.toggleMute(track.stem) },
                            onSolo = { vm.toggleSolo(track.stem) },
                            onDownload = { vm.download(track.stem) },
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

    if (harmonySheet) {
        HarmonySheet(state, vm) { harmonySheet = false }
    }

    state.exportProgress?.let { p ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Salvando faixa…") },
            text = { LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
    }
}

@Composable
private fun Header(state: MixerUiState, onKeyClick: () -> Unit) {
    Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        SongCover(state.songId, Modifier.size(72.dp), corner = 16.dp)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(state.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(
                "${state.tracks.size} faixas • ${formatTime(state.durationMs)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            val sounding = state.soundingKey
            val keyText = when {
                state.detectingKey -> "Detectando o tom…"
                sounding == null -> "Tom: definir"
                state.player.semitones != 0 -> "Tom: ${sounding.displayName} (original ${state.key?.displayName})"
                else -> "Tom: ${sounding.displayName}"
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onKeyClick),
            ) {
                Text(
                    keyText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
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
    onDownload: () -> Unit,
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
                IconButton(onClick = onDownload, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Download, "Baixar ${track.stem.label}", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(4.dp))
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HarmonySheet(state: MixerUiState, vm: MixerViewModel, onDismiss: () -> Unit) {
    var pickingKey by remember { mutableStateOf(state.key == null) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text("2ª voz", style = MaterialTheme.typography.titleLarge)
            Text(
                "A IA acompanha a melodia da voz principal e canta junto um intervalo acima ou abaixo, sempre dentro da escala do tom.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Tom da música", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            state.detectingKey -> "Detectando…"
                            state.key == null -> "Não detectado; escolha abaixo"
                            else -> "${state.key.displayName} (${state.key.symbol})"
                        },
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                TextButton(onClick = { pickingKey = !pickingKey }) { Text(if (pickingKey) "Fechar" else "Corrigir") }
            }
            if (pickingKey) KeyPicker(state.key) { vm.setKey(it) }

            Spacer(Modifier.height(20.dp))
            Text("Intervalo", style = MaterialTheme.typography.titleMedium)
            val key = state.key
            HarmonyInterval.entries.forEach { interval ->
                val selected = interval == state.harmony.interval
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { vm.setHarmonyInterval(interval) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = { vm.setHarmonyInterval(interval) })
                    Column {
                        Text(interval.label)
                        if (key != null) {
                            val tonic = 60 + key.root
                            val target = HarmonyPlanner.harmonyNote(tonic, key, interval.scaleSteps)
                            Text(
                                "Ex.: ${MusicalKey.NOTE_NAMES_PT[key.root]} → ${MusicalKey.NOTE_NAMES_PT[Math.floorMod(target, 12)]}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            if (state.harmony.generating) {
                Text("Analisando a melodia e gerando a 2ª voz…", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                Button(
                    onClick = { vm.generateHarmony() },
                    enabled = key != null,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text(if (state.harmony.description == null) "Gerar 2ª voz" else "Gerar de novo") }
            }
            state.harmony.description?.let { desc ->
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(Stem.HARMONY.icon), null, tint = Color(Stem.HARMONY.colorArgb), modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Atual: $desc", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.download(Stem.HARMONY) }) { Text("Baixar") }
                    TextButton(onClick = { vm.removeHarmony() }) { Text("Remover") }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "Dica: toque em \"Só vozes\" no mixer para ouvir a 2ª voz junto com a principal. Funciona melhor em trechos cantados por uma pessoa só.",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun KeyPicker(current: MusicalKey?, onPick: (MusicalKey) -> Unit) {
    var minor by remember(current) { mutableStateOf(current?.minor ?: false) }
    Column(Modifier.padding(top = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false to "Maior", true to "Menor").forEach { (isMinor, label) ->
                val selected = minor == isMinor
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable {
                        minor = isMinor
                        current?.let { onPick(it.copy(minor = isMinor)) }
                    },
                ) {
                    Text(label, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        (0 until 12).chunked(6).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { root ->
                    val selected = current != null && current.root == root && current.minor == minor
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable { onPick(MusicalKey(root, minor)) },
                    ) {
                        Text(
                            MusicalKey.NOTE_SYMBOLS[root] + if (minor) "m" else "",
                            Modifier.padding(vertical = 10.dp),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

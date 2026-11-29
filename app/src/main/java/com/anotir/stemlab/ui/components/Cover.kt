package com.anotir.stemlab.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.random.Random

private val palettes = listOf(
    listOf(Color(0xFF8B5CF6), Color(0xFFEC4899)),
    listOf(Color(0xFF06B6D4), Color(0xFF3B82F6)),
    listOf(Color(0xFFF59E0B), Color(0xFFEF4444)),
    listOf(Color(0xFF10B981), Color(0xFF0EA5E9)),
    listOf(Color(0xFFF43F5E), Color(0xFF8B5CF6)),
    listOf(Color(0xFF6366F1), Color(0xFF14B8A6)),
)

/**
 * Deterministic generative "album art": a gradient plus equaliser bars seeded by the song id,
 * so every song gets a recognisable, stable cover without needing artwork.
 */
@Composable
fun SongCover(seed: String, modifier: Modifier = Modifier, corner: Dp = 12.dp) {
    val (colors, bars) = remember(seed) {
        val rnd = Random(seed.hashCode())
        palettes[rnd.nextInt(palettes.size)] to FloatArray(7) { 0.25f + rnd.nextFloat() * 0.6f }
    }
    Box(
        modifier
            .clip(RoundedCornerShape(corner))
            .background(Brush.linearGradient(colors)),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val gap = size.width / (bars.size * 2 + 1)
            bars.forEachIndexed { i, h ->
                val barH = size.height * h * 0.7f
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.85f),
                    topLeft = Offset(gap * (1 + i * 2), (size.height - barH) / 2),
                    size = Size(gap, barH),
                    cornerRadius = CornerRadius(gap / 2),
                )
            }
        }
    }
}

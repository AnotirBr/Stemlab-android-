package com.anotir.stemlab.ui.components

fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val seconds = (total % 60).toString().padStart(2, '0')
    return "${total / 60}:$seconds"
}

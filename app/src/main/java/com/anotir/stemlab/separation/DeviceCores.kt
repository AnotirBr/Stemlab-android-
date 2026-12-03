package com.anotir.stemlab.separation

import java.io.File

/**
 * Phones mix fast "performance" cores with slow "efficiency" cores. Giving ONNX Runtime all of them
 * makes every parallel step wait for the slowest core, so inference is usually faster with only the
 * fast ones. We read each core's max frequency from sysfs and keep those within 70% of the fastest.
 */
object DeviceCores {
    val performanceCores: Int by lazy { detect() }

    private fun detect(): Int {
        val total = Runtime.getRuntime().availableProcessors()
        val freqs = (0 until total).mapNotNull { cpu ->
            runCatching {
                File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            }.getOrNull()
        }
        val fast = if (freqs.size == total && freqs.isNotEmpty()) {
            val max = freqs.max()
            freqs.count { it >= max * 0.7 }
        } else {
            total / 2
        }
        return fast.coerceIn(2, 6)
    }
}

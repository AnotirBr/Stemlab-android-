package com.anotir.stemlab.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Process
import android.util.Log
import com.anotir.stemlab.dsp.WavReader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.pow

/**
 * Sample-accurate multitrack player: mixes N memory-mapped stem WAVs in real time on a dedicated
 * audio thread and feeds a float [AudioTrack].
 *
 * - Per-track gain changes are ramped across one buffer to avoid zipper noise/clicks.
 * - Seeking is lock-free (atomic position + CAS), so the UI thread never blocks on audio.
 * - Tempo and pitch use the platform time-stretcher via [PlaybackParams] (independent controls).
 * - Optional A–B loop region.
 */
class MultitrackPlayer(
    context: Context,
    private val readers: List<WavReader>,
    private val sampleRate: Int = 44_100,
) : Closeable {

    data class State(
        val isPlaying: Boolean = false,
        val loopStartFrame: Long = -1,
        val loopEndFrame: Long = -1,
        val speed: Float = 1f,
        val semitones: Int = 0,
    )

    val frameCount: Long = readers.maxOf { it.frameCount }
    val durationMs: Long get() = frameCount * 1000 / sampleRate

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val position = AtomicLong(0)
    val positionMs: Long get() = position.get() * 1000 / sampleRate

    @Volatile private var gains = FloatArray(readers.size) { 1f }
    @Volatile private var playing = false
    @Volatile private var released = false
    @Volatile private var loopA = -1L
    @Volatile private var loopB = -1L
    private val lock = Object()

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause()
        }
        .build()

    private val track: AudioTrack = run {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min * 2, CHUNK * 8 * 2))
            .build()
    }

    private val thread = Thread(::renderLoop, "stemlab-mixer").apply { start() }

    fun play() {
        if (released || playing) return
        audioManager.requestAudioFocus(focusRequest)
        if (position.get() >= frameCount) position.set(0)
        track.play()
        playing = true
        _state.value = _state.value.copy(isPlaying = true)
        synchronized(lock) { lock.notifyAll() }
    }

    fun pause() {
        if (!playing) return
        playing = false
        runCatching { track.pause() }
        audioManager.abandonAudioFocusRequest(focusRequest)
        _state.value = _state.value.copy(isPlaying = false)
    }

    fun toggle() = if (playing) pause() else play()

    fun seekTo(ms: Long) {
        val frame = (ms * sampleRate / 1000).coerceIn(0L, frameCount)
        position.set(frame)
        // Drop audio already queued so the seek is heard immediately.
        val wasPlaying = playing
        runCatching {
            track.pause(); track.flush()
            if (wasPlaying) track.play()
        }
    }

    fun seekBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    /** Linear gains, one per reader. Already accounts for mute/solo (computed by the caller). */
    fun setGains(values: FloatArray) {
        require(values.size == readers.size)
        gains = values.copyOf()
    }

    fun setSpeed(speed: Float) = applyParams(speed.coerceIn(0.5f, 2f), _state.value.semitones)
    fun setSemitones(semitones: Int) = applyParams(_state.value.speed, semitones.coerceIn(-12, 12))

    private fun applyParams(speed: Float, semitones: Int) {
        try {
            track.playbackParams = PlaybackParams()
                .setSpeed(speed)
                .setPitch(2.0.pow(semitones / 12.0).toFloat())
            _state.value = _state.value.copy(speed = speed, semitones = semitones)
        } catch (e: RuntimeException) {
            Log.w("MultitrackPlayer", "PlaybackParams not supported", e)
        }
    }

    /** Sets A at the current position, then B, then clears — the classic one-button A–B loop. */
    fun cycleLoop() {
        val now = position.get()
        when {
            loopA < 0 -> loopA = now
            loopB < 0 && now > loopA + sampleRate / 4 -> loopB = now
            else -> { loopA = -1; loopB = -1 }
        }
        _state.value = _state.value.copy(loopStartFrame = loopA, loopEndFrame = loopB)
    }

    private fun renderLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val l = FloatArray(CHUNK)
        val r = FloatArray(CHUNK)
        val mix = FloatArray(CHUNK * 2)
        val current = gains.copyOf()
        while (!released) {
            if (!playing) {
                synchronized(lock) { while (!playing && !released) lock.wait(250) }
                continue
            }
            val observed = position.get()
            var pos = observed
            val a = loopA
            val b = loopB
            val looping = a >= 0 && b > a
            if (looping && (pos >= b || pos < a)) pos = a
            val end = if (looping) b else frameCount
            val n = minOf(CHUNK.toLong(), end - pos).toInt()
            if (n <= 0) {
                if (looping) position.compareAndSet(observed, a) else {
                    position.set(frameCount)
                    pause()
                }
                continue
            }

            java.util.Arrays.fill(mix, 0, n * 2, 0f)
            val target = gains
            for (t in readers.indices) {
                val g0 = current[t]
                val g1 = target[t]
                if (g0 == 0f && g1 == 0f) continue
                val got = readers[t].read(pos, l, r, 0, n)
                val step = (g1 - g0) / n
                for (i in 0 until got) {
                    val g = g0 + step * i
                    mix[2 * i] += l[i] * g
                    mix[2 * i + 1] += r[i] * g
                }
                current[t] = g1
            }
            for (i in 0 until n * 2) {
                val v = mix[i]
                mix[i] = if (v > 1f) 1f else if (v < -1f) -1f else v
            }
            // If the UI seeked while we were mixing, discard this chunk.
            if (!position.compareAndSet(observed, pos + n)) continue
            track.write(mix, 0, n * 2, AudioTrack.WRITE_BLOCKING)
        }
    }

    override fun close() {
        pause()
        released = true
        synchronized(lock) { lock.notifyAll() }
        thread.join(500)
        track.release()
        readers.forEach { runCatching { it.close() } }
    }

    companion object {
        private const val CHUNK = 2048
    }
}

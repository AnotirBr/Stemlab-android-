package com.anotir.stemlab.dsp

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/** Streams 16-bit PCM stereo WAV; the RIFF header is patched with final sizes on [close]. */
class WavWriter(file: File, private val sampleRate: Int) : StereoSink, Closeable {
    private val raf = RandomAccessFile(file, "rw").apply { setLength(0) }
    private var frames = 0L
    private var scratch = ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN)

    init {
        raf.write(header(0))
    }

    override fun write(left: FloatArray, right: FloatArray, offset: Int, count: Int) {
        if (scratch.capacity() < count * 4) {
            scratch = ByteBuffer.allocate(count * 4).order(ByteOrder.LITTLE_ENDIAN)
        }
        scratch.clear()
        for (i in offset until offset + count) {
            scratch.putShort(toPcm16(left[i]))
            scratch.putShort(toPcm16(right[i]))
        }
        raf.write(scratch.array(), 0, count * 4)
        frames += count
    }

    override fun close() {
        raf.seek(0)
        raf.write(header(frames * 4))
        raf.close()
    }

    private fun header(dataBytes: Long): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt((36 + dataBytes).toInt())
        put("WAVE".toByteArray())
        put("fmt ".toByteArray()); putInt(16)
        putShort(1); putShort(2)                 // PCM, stereo
        putInt(sampleRate); putInt(sampleRate * 4)
        putShort(4); putShort(16)                // block align, bits
        put("data".toByteArray()); putInt(dataBytes.toInt())
    }.array()

    companion object {
        fun toPcm16(v: Float): Short {
            val c = if (v > 1f) 1f else if (v < -1f) -1f else v
            return (c * 32767f).toInt().toShort()
        }
    }
}

/**
 * Memory-mapped reader for 16-bit PCM stereo WAV files written by [WavWriter].
 * Random access is O(1), which the multitrack player relies on for instant seeking.
 */
class WavReader(file: File) : Closeable {
    private val channel: FileChannel = RandomAccessFile(file, "r").channel
    private val buffer: MappedByteBuffer
    private val dataOffset: Int
    val sampleRate: Int
    val frameCount: Long

    init {
        val head = channel.map(FileChannel.MapMode.READ_ONLY, 0, minOf(channel.size(), 4096))
            .order(ByteOrder.LITTLE_ENDIAN)
        require(head.getInt(0) == 0x46464952 && head.getInt(8) == 0x45564157) { "Not a WAV file" }
        var pos = 12
        var rate = 44100
        var data = -1
        var dataSize = 0L
        while (pos + 8 <= head.limit()) {
            val id = head.getInt(pos)
            val size = head.getInt(pos + 4).toLong() and 0xFFFFFFFFL
            if (id == 0x20746d66) { // "fmt "
                require(head.getShort(pos + 8).toInt() == 1) { "Only PCM WAV supported" }
                require(head.getShort(pos + 10).toInt() == 2) { "Only stereo WAV supported" }
                rate = head.getInt(pos + 12)
                require(head.getShort(pos + 22).toInt() == 16) { "Only 16-bit WAV supported" }
            } else if (id == 0x61746164) { // "data"
                data = pos + 8
                dataSize = size
                break
            }
            pos += 8 + size.toInt() + (size.toInt() and 1)
        }
        require(data > 0) { "WAV has no data chunk" }
        sampleRate = rate
        dataOffset = data
        val available = channel.size() - data
        val bytes = if (dataSize == 0L || dataSize > available) available else dataSize
        frameCount = bytes / 4
        buffer = channel.map(FileChannel.MapMode.READ_ONLY, data.toLong(), frameCount * 4)
        buffer.order(ByteOrder.LITTLE_ENDIAN)
    }

    /** Reads frames starting at [frame]; returns frames read (0 at end). Thread-safe (absolute gets). */
    fun read(frame: Long, left: FloatArray, right: FloatArray, offset: Int, count: Int): Int {
        if (frame >= frameCount) return 0
        val n = minOf(count.toLong(), frameCount - frame).toInt()
        var p = (frame * 4).toInt()
        for (i in offset until offset + n) {
            left[i] = buffer.getShort(p) / 32768f
            right[i] = buffer.getShort(p + 2) / 32768f
            p += 4
        }
        return n
    }

    /** Peak amplitude per bucket, for waveform thumbnails. */
    fun peaks(buckets: Int): FloatArray {
        val out = FloatArray(buckets)
        if (frameCount == 0L) return out
        val per = maxOf(1L, frameCount / buckets)
        val stride = maxOf(1L, per / 256) // subsample long buckets; plenty for a thumbnail
        for (b in 0 until buckets) {
            var peak = 0
            var f = b * per
            val end = minOf(frameCount, f + per)
            while (f < end) {
                val p = (f * 4).toInt()
                val l = kotlin.math.abs(buffer.getShort(p).toInt())
                val r = kotlin.math.abs(buffer.getShort(p + 2).toInt())
                if (l > peak) peak = l
                if (r > peak) peak = r
                f += stride
            }
            out[b] = peak / 32768f
        }
        return out
    }

    override fun close() = channel.close()
}

/** Adapts a [WavReader] into a sequential [StereoSource]. */
class WavStereoSource(private val reader: WavReader) : StereoSource {
    private var position = 0L
    override val length: Long get() = reader.frameCount
    override fun read(left: FloatArray, right: FloatArray, offset: Int, count: Int): Int {
        val n = reader.read(position, left, right, offset, count)
        position += n
        return n
    }
}

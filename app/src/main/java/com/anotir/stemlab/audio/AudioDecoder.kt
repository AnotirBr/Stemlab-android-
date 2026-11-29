package com.anotir.stemlab.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.anotir.stemlab.dsp.WavWriter
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

data class DecodedAudio(val wav: File, val sampleRate: Int, val durationMs: Long)

/**
 * Decodes any container/codec Android supports (MP3, AAC/M4A, FLAC, OGG/Opus, WAV, and the audio
 * track of MP4/MKV videos) into a 16-bit stereo WAV at the source sample rate.
 */
class AudioDecoder {

    fun decode(input: File, output: File, onProgress: (Float) -> Unit, isCancelled: () -> Boolean): DecodedAudio {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(input.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("O arquivo não contém faixa de áudio")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            var writer: WavWriter? = null
            var sampleRate = format.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
            var channels = format.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
            var pcmFloat = false
            var left = FloatArray(0)
            var right = FloatArray(0)
            var frames = 0L
            try {
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                while (!outputDone) {
                    if (isCancelled()) throw InterruptedException("cancelled")
                    if (!inputDone) {
                        val inIndex = codec.dequeueInputBuffer(10_000)
                        if (inIndex >= 0) {
                            val buf = codec.getInputBuffer(inIndex)!!
                            val size = extractor.readSampleData(buf, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = codec.outputFormat
                            sampleRate = f.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                            channels = f.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels)
                            pcmFloat = f.getIntegerOrDefault(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) ==
                                AudioFormat.ENCODING_PCM_FLOAT
                        }
                        outIndex >= 0 -> {
                            if (info.size > 0) {
                                val buf = codec.getOutputBuffer(outIndex)!!.order(ByteOrder.nativeOrder())
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                val bytesPerSample = if (pcmFloat) 4 else 2
                                val count = info.size / (bytesPerSample * channels)
                                if (left.size < count) { left = FloatArray(count); right = FloatArray(count) }
                                for (i in 0 until count) {
                                    val l: Float
                                    val r: Float
                                    if (pcmFloat) {
                                        l = buf.float
                                        r = if (channels > 1) buf.float else l
                                        repeat(maxOf(0, channels - 2)) { buf.float }
                                    } else {
                                        l = buf.short / 32768f
                                        r = if (channels > 1) buf.short / 32768f else l
                                        repeat(maxOf(0, channels - 2)) { buf.short }
                                    }
                                    left[i] = l; right[i] = r
                                }
                                val w = writer ?: WavWriter(output, sampleRate).also { writer = it }
                                w.write(left, right, 0, count)
                                frames += count
                                if (durationUs > 0) onProgress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
                writer?.close()
            }
            if (frames == 0L) throw IOException("Não foi possível decodificar o áudio")
            onProgress(1f)
            return DecodedAudio(output, sampleRate, frames * 1000 / sampleRate)
        } finally {
            extractor.release()
        }
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int) =
        if (containsKey(key)) getInteger(key) else default
}

package com.anotir.stemlab.separation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.anotir.stemlab.dsp.WaveformModel
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs a waveform-in / stems-out ONNX graph such as HT-Demucs: `[1, 2, S] → [1, stems, 2, S]`.
 * The segment length is read from the graph when it is static.
 */
class OnnxWaveformModel(
    private val env: OrtEnvironment,
    modelFile: File,
    threads: Int,
    defaultSegment: Int,
    private val stems: Int,
) : WaveformModel, Closeable {

    private val session: OrtSession = OrtSession.SessionOptions().use { options ->
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        options.setIntraOpNumThreads(threads)
        options.setInterOpNumThreads(1)
        env.createSession(modelFile.absolutePath, options)
    }

    private val inputName = session.inputNames.first()

    val segment: Int = (session.inputInfo.getValue(inputName).info as TensorInfo).shape
        .lastOrNull()?.takeIf { it > 0 }?.toInt() ?: defaultSegment

    private val shape = longArrayOf(1, 2, segment.toLong())
    private val inputBuffer = ByteBuffer.allocateDirect(2 * segment * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val output = FloatArray(stems * 2 * segment)

    override fun separate(input: FloatArray): FloatArray {
        inputBuffer.clear()
        inputBuffer.put(input, 0, 2 * segment)
        inputBuffer.rewind()
        OnnxTensor.createTensor(env, inputBuffer, shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val fb = (result.get(0) as OnnxTensor).floatBuffer
                check(fb.remaining() >= output.size) { "Saída inesperada do modelo: ${fb.remaining()} valores" }
                fb.get(output, 0, output.size)
            }
        }
        return output
    }

    override fun close() = session.close()
}

package com.anotir.stemlab.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.anotir.stemlab.dsp.MdxConfig
import com.anotir.stemlab.dsp.SpectrogramModel
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Runs a UVR MDX-Net graph: `[1, 4, dimF, dimT] → [1, 4, dimF, dimT]`. */
class OnnxSpectrogramModel(
    private val env: OrtEnvironment,
    modelFile: File,
    ortConfig: OrtConfig,
    private val config: MdxConfig,
) : SpectrogramModel, Closeable {

    private val session: OrtSession = Sessions.create(env, modelFile, ortConfig)

    private val inputName = session.inputNames.first()
    private val shape = longArrayOf(1, 4, config.dimF.toLong(), config.dimT.toLong())
    // Per-thread buffers: ORT sessions accept concurrent run() calls, so chunks can be inferred in parallel.
    private val inputs = ThreadLocal.withInitial { ByteBuffer.allocateDirect(config.tensorSize * 4).order(ByteOrder.nativeOrder()).asFloatBuffer() }
    private val outputs = ThreadLocal.withInitial { FloatArray(config.tensorSize) }

    init {
        // Fail early and clearly if the file doesn't match the geometry we were told.
        val declared = (session.inputInfo.getValue(inputName).info as TensorInfo).shape
        if (declared.size == 4) {
            val (_, c, f, t) = declared.toList()
            check((c <= 0 || c == 4L) && (f <= 0 || f == config.dimF.toLong()) && (t <= 0 || t == config.dimT.toLong())) {
                "Modelo ${modelFile.name} incompatível: ${declared.joinToString()}"
            }
        }
    }

    /** Thread-safe; the returned array belongs to the calling thread and is reused on its next call. */
    override fun predict(input: FloatArray): FloatArray {
        val buffer = inputs.get()
        val output = outputs.get()
        buffer.clear()
        buffer.put(input, 0, config.tensorSize)
        buffer.rewind()
        OnnxTensor.createTensor(env, buffer, shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val fb = (result.get(0) as OnnxTensor).floatBuffer
                check(fb.remaining() >= output.size) { "Saída inesperada do modelo: ${fb.remaining()}" }
                fb.get(output, 0, output.size)
            }
        }
        return output
    }

    override fun close() = session.close()
}

package com.anotir.stemlab.separation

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
    threads: Int,
    private val config: MdxConfig,
) : SpectrogramModel, Closeable {

    private val session: OrtSession = OrtSession.SessionOptions().use { options ->
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        options.setIntraOpNumThreads(threads)
        options.setInterOpNumThreads(1)
        env.createSession(modelFile.absolutePath, options)
    }

    private val inputName = session.inputNames.first()
    private val shape = longArrayOf(1, 4, config.dimF.toLong(), config.dimT.toLong())
    private val input = ByteBuffer.allocateDirect(config.tensorSize * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val output = FloatArray(config.tensorSize)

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

    override fun predict(input: FloatArray): FloatArray {
        this.input.clear()
        this.input.put(input, 0, config.tensorSize)
        this.input.rewind()
        OnnxTensor.createTensor(env, this.input, shape).use { tensor ->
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

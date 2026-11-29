package com.anotir.stemlab.separation

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.annotation.SuppressLint
import android.util.Half
import com.anotir.stemlab.dsp.SeparationConfig
import com.anotir.stemlab.dsp.StemEstimator
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs one Spleeter U-Net (ONNX) on a `[2, 1, frames, bins]` magnitude block.
 * Works with both float32 and float16 graph I/O; buffers are direct and reused between calls.
 */
class OnnxStemEstimator(
    private val env: OrtEnvironment,
    modelFile: File,
    threads: Int,
    private val config: SeparationConfig = SeparationConfig.SPLEETER,
) : StemEstimator, Closeable {

    private val session: OrtSession = OrtSession.SessionOptions().use { options ->
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        options.setIntraOpNumThreads(threads)
        options.setInterOpNumThreads(1)
        env.createSession(modelFile.absolutePath, options)
    }

    private val inputName = session.inputNames.first()
    private val inputType = (session.inputInfo.getValue(inputName).info as TensorInfo).type
    private val shape = longArrayOf(2, 1, config.framesPerBlock.toLong(), config.modelBins.toLong())

    private val floatInput = if (inputType == OnnxJavaType.FLOAT16) null else
        ByteBuffer.allocateDirect(config.modelInputSize * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val halfInput = if (inputType == OnnxJavaType.FLOAT16)
        ByteBuffer.allocateDirect(config.modelInputSize * 2).order(ByteOrder.nativeOrder()).asShortBuffer() else null
    private val output = FloatArray(config.modelInputSize)

    // Half bits are stored raw in a ShortBuffer on purpose: that is ORT's FLOAT16 wire format.
    @SuppressLint("HalfFloat")
    override fun estimate(magnitude: FloatArray): FloatArray {
        val tensor = if (halfInput != null) {
            halfInput.clear()
            for (v in magnitude) halfInput.put(Half.toHalf(v))
            halfInput.rewind()
            OnnxTensor.createTensor(env, halfInput, shape, OnnxJavaType.FLOAT16)
        } else {
            val fb = floatInput!!
            fb.clear(); fb.put(magnitude); fb.rewind()
            OnnxTensor.createTensor(env, fb, shape)
        }
        tensor.use { input ->
            session.run(mapOf(inputName to input)).use { result ->
                val out = result.get(0) as OnnxTensor
                // getFloatBuffer() up-converts FLOAT16 outputs to float32.
                val fb = out.floatBuffer
                fb.get(output, 0, minOf(output.size, fb.remaining()))
            }
        }
        return output
    }

    override fun close() = session.close()
}

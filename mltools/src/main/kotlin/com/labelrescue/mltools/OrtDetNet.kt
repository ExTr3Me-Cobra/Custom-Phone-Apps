package com.labelrescue.mltools

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.labelrescue.core.ml.NetRunner
import java.nio.FloatBuffer

/** The PaddleOCR text detector through ONNX Runtime, with the phone model's NHWC in / flat map out. */
class OrtDetNet(model: ByteArray) : NetRunner, AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(model, OrtSession.SessionOptions().apply { setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR) })
    private val inputName = session.inputNames.first()

    override fun run(input: FloatArray, h: Int, w: Int): FloatArray {
        val chw = FloatArray(3 * h * w)
        for (i in 0 until h * w) for (c in 0 until 3) chw[c * h * w + i] = input[i * 3 + c]
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), longArrayOf(1, 3, h.toLong(), w.toLong())).use { t ->
            session.run(mapOf(inputName to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                val m = (r[0].value as Array<Array<Array<FloatArray>>>)[0][0]
                FloatArray(h * w) { m[it / w][it % w] }
            }
        }
    }

    override fun close() { session.close() }
}

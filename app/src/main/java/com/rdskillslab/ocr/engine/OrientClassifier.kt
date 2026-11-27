package com.rdskillslab.ocr.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Indra `orient.onnx` page-orientation classifier (0/90/180/270 + vertical class 4),
 * usable standalone by Hybrid mode with only the 372 KB ORIENT tier installed.
 */
object OrientClassifier {

    const val ORIENT_MIN = 0.95f
    const val VERTICAL = 4
    private const val SIDE = 768

    /** Returns the orientation class index (0..4); 0 when unsure. */
    fun classify(env: OrtEnvironment, sess: OrtSession, gray: GrayImage): Int {
        val s = SIDE.toFloat() / max(gray.height, gray.width)
        val nw = max(1, (gray.width * s).roundToInt())
        val nh = max(1, (gray.height * s).roundToInt())
        val small = ImageOps.resize(gray, nw, nh)
        val out = FloatArray(SIDE * SIDE)
        for (y in 0 until nh) {
            val sRow = y * nw
            val dRow = y * SIDE
            for (x in 0 until nw) {
                out[dRow + x] = 1.0f - (small.pixels[sRow + x].toInt() and 0xFF) / 255.0f
            }
        }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(out), longArrayOf(1, 1, SIDE.toLong(), SIDE.toLong())).use { t ->
            sess.run(mapOf("x" to t)).use { res ->
                val buf = (res[0] as OnnxTensor).floatBuffer
                val n = buf.remaining()
                var bestIdx = 0
                var bestVal = Float.NEGATIVE_INFINITY
                for (i in 0 until n) {
                    val v = buf.get(i)
                    if (v > bestVal) { bestVal = v; bestIdx = i }
                }
                return if (bestVal > ORIENT_MIN) bestIdx else 0
            }
        }
    }
}

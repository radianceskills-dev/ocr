package com.rdskillslab.ocr.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.exp

/**
 * Optional MathRec stage (mathcls.onnx + math_enc.onnx + math_dec_init.onnx + math_dec_step.onnx).
 */
class MathReader private constructor(
    private val env: OrtEnvironment,
    private val cls: OrtSession,
    private val enc: OrtSession,
    private val init: OrtSession,
    private val step: OrtSession,
    private val height: Int,
    private val maxTokens: Int,
    private val layers: Int,
    private val heads: Int,
    private val headDim: Int,
    private val itos: List<String>,
) : AutoCloseable {

    companion object {
        const val MATH_MIN = 0.5f
        const val MATH_MIN_CONF = 0.9f
        const val EARLY_STOP_MARGIN = 0.1f
        private const val BOS = 1L
        private const val EOS = 2L
        private const val N_SPECIAL = 4
        private val FILES = listOf(
            "mathcls.onnx",
            "math_enc.onnx",
            "math_dec_init.onnx",
            "math_dec_step.onnx",
            "math_meta.json",
        )
        private val json = Json { ignoreUnknownKeys = true }

        fun load(env: OrtEnvironment, modelDir: File, opts: OrtSession.SessionOptions): MathReader? {
            if (!FILES.all { File(modelDir, it).exists() }) return null
            val meta = json.parseToJsonElement(File(modelDir, "math_meta.json").readText()).jsonObject
            val cfg = meta["config"]!!.jsonObject
            val tokens = meta["tokens"]!!.jsonArray.map { it.jsonPrimitive.content }
            val channels = cfg["channels"]!!.jsonPrimitive.int
            val decHeads = cfg["dec_heads"]!!.jsonPrimitive.int
            return MathReader(
                env = env,
                cls = env.createSession(File(modelDir, "mathcls.onnx").absolutePath, opts),
                enc = env.createSession(File(modelDir, "math_enc.onnx").absolutePath, opts),
                init = env.createSession(File(modelDir, "math_dec_init.onnx").absolutePath, opts),
                step = env.createSession(File(modelDir, "math_dec_step.onnx").absolutePath, opts),
                height = cfg["height"]!!.jsonPrimitive.int,
                maxTokens = cfg["max_tokens"]!!.jsonPrimitive.int,
                layers = cfg["dec_layers"]!!.jsonPrimitive.int,
                heads = decHeads,
                headDim = channels / decHeads,
                itos = listOf("", "", "", "") + tokens,
            )
        }

        fun detokenize(tokens: List<String>): String {
            val out = ArrayList<String>()
            val math = ArrayList<String>()
            var inMath = false
            for (t in tokens) {
                if (t == "$") {
                    if (inMath) {
                        out.add("$" + math.joinToString(" ") + "$")
                        math.clear()
                    }
                    inMath = !inMath
                } else if (inMath) {
                    math.add(t)
                } else {
                    out.add(t)
                }
            }
            if (inMath && math.isNotEmpty()) {
                out.add("$" + math.joinToString(" ") + "$")
            }
            return out.joinToString("").trim().replace(Regex("\\s+"), " ")
        }
    }

    fun flags(crops: List<LineCrop>, batch: Int = 64): BooleanArray {
        val out = BooleanArray(crops.size)
        if (crops.isEmpty()) return out
        val widths = IntArray(crops.size) { crops[it].width }
        for (idx in RecPreproc.widthBatches(widths, batch)) {
            val sub = idx.map { crops[it] }
            val padded = RecPreproc.padBatch(sub)
            OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(padded.data),
                longArrayOf(padded.batchSize.toLong(), 1, padded.height.toLong(), padded.maxWidth.toLong())
            ).use { xTensor ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(padded.widths), longArrayOf(padded.batchSize.toLong())).use { wTensor ->
                    cls.run(mapOf("x" to xTensor, "widths" to wTensor)).use { res ->
                        val probs = (res[0] as OnnxTensor).floatBuffer
                        for (k in idx.indices) {
                            out[idx[k]] = probs.get(k) > MATH_MIN
                        }
                    }
                }
            }
        }
        return out
    }

    fun read(gray: GrayImage, boxes: List<FloatArray>, batch: Int = 64): List<Pair<String, Float>> {
        val crops = boxes.map { RecPreproc.cropLine(gray, it, height = height) }
        val out = MutableList(crops.size) { "" to 0.0f }
        if (crops.isEmpty()) return out
        val widths = IntArray(crops.size) { crops[it].width }
        val initInputs = init.inputNames
        val stepInputs = step.inputNames

        for (idx in RecPreproc.widthBatches(widths, batch, maxRatio = 4.0f, maxArea = 16 * 64 * 640)) {
            val sub = idx.map { crops[it] }
            val padded = RecPreproc.padBatch(sub)
            val bSize = idx.size

            val encRes = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(padded.data),
                longArrayOf(bSize.toLong(), 1, padded.height.toLong(), padded.maxWidth.toLong())
            ).use { xTensor ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(padded.widths), longArrayOf(bSize.toLong())).use { wTensor ->
                    enc.run(mapOf("x" to xTensor, "widths" to wTensor))
                }
            }

            encRes.use { encOut ->
                val memVal = encOut[0] as OnnxTensor
                val maskVal = encOut[1] as OnnxTensor
                val initFeed = HashMap<String, OnnxTensor>()
                if ("memory" in initInputs) initFeed["memory"] = memVal
                if ("mask" in initInputs) initFeed["mask"] = maskVal

                init.run(initFeed).use { initOut ->
                    var skTensor = OnnxTensor.createTensor(
                        env,
                        FloatBuffer.allocate(0),
                        longArrayOf(layers.toLong(), bSize.toLong(), heads.toLong(), 0L, headDim.toLong())
                    )
                    var svTensor = OnnxTensor.createTensor(
                        env,
                        FloatBuffer.allocate(0),
                        longArrayOf(layers.toLong(), bSize.toLong(), heads.toLong(), 0L, headDim.toLong())
                    )
                    val ckTensor = initOut[0] as OnnxTensor
                    val cvTensor = initOut[1] as OnnxTensor

                    var tokArr = LongArray(bSize) { BOS }
                    val seqs = Array(bSize) { ArrayList<Int>() }
                    val probs = Array(bSize) { ArrayList<Float>() }
                    val done = BooleanArray(bSize)

                    for (t in 0 until (maxTokens - 1)) {
                        val tokTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(tokArr), longArrayOf(bSize.toLong()))
                        val posTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(t.toLong())), longArrayOf())
                        val stepFeed = HashMap<String, OnnxTensor>()
                        if ("token" in stepInputs) stepFeed["token"] = tokTensor
                        if ("pos" in stepInputs) stepFeed["pos"] = posTensor
                        if ("self_k" in stepInputs) stepFeed["self_k"] = skTensor
                        if ("self_v" in stepInputs) stepFeed["self_v"] = svTensor
                        if ("cross_k" in stepInputs) stepFeed["cross_k"] = ckTensor
                        if ("cross_v" in stepInputs) stepFeed["cross_v"] = cvTensor
                        if ("mask" in stepInputs) stepFeed["mask"] = maskVal

                        val stepOut = step.run(stepFeed)
                        tokTensor.close()
                        posTensor.close()

                        val logitsTensor = stepOut[0] as OnnxTensor
                        val newSk = stepOut[1] as OnnxTensor
                        val newSv = stepOut[2] as OnnxTensor

                        val logitsShape = logitsTensor.info.shape
                        val vocabSize = logitsShape[logitsShape.size - 1].toInt()
                        val logitsBuf = logitsTensor.floatBuffer

                        val nextTok = LongArray(bSize)
                        for (b in 0 until bSize) {
                            val rowOff = b * vocabSize
                            var maxVal = Float.NEGATIVE_INFINITY
                            var maxIdx = 0
                            for (v in 0 until vocabSize) {
                                val lv = logitsBuf.get(rowOff + v)
                                if (lv > maxVal) { maxVal = lv; maxIdx = v }
                            }
                            var expSum = 0.0
                            for (v in 0 until vocabSize) {
                                expSum += exp((logitsBuf.get(rowOff + v) - maxVal).toDouble())
                            }
                            val topProb = (1.0 / expSum).toFloat()
                            nextTok[b] = maxIdx.toLong()
                            if (!done[b]) {
                                probs[b].add(topProb)
                                if (nextTok[b] == EOS) {
                                    done[b] = true
                                } else if (probs[b].size >= 8 && probs[b].average().toFloat() < MATH_MIN_CONF - EARLY_STOP_MARGIN) {
                                    done[b] = true
                                } else if (maxIdx >= N_SPECIAL) {
                                    seqs[b].add(maxIdx)
                                }
                            }
                        }

                        // Copy next KV cache out before closing stepOut
                        val skInfo = newSk.info.shape
                        val skCopy = FloatArray(newSk.floatBuffer.remaining())
                        newSk.floatBuffer.get(skCopy)
                        val svCopy = FloatArray(newSv.floatBuffer.remaining())
                        newSv.floatBuffer.get(svCopy)
                        stepOut.close()

                        skTensor.close()
                        svTensor.close()
                        skTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(skCopy), skInfo)
                        svTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(svCopy), skInfo)
                        tokArr = nextTok
                        if (done.all { it }) break
                    }
                    skTensor.close()
                    svTensor.close()

                    for (k in idx.indices) {
                        val text = detokenize(seqs[k].map { itos.getOrElse(it) { "" } })
                        val meanConf = if (probs[k].isNotEmpty()) probs[k].average().toFloat() else 0.0f
                        out[idx[k]] = text to meanConf
                    }
                }
            }
        }
        return out
    }

    override fun close() {
        cls.close()
        enc.close()
        init.close()
        step.close()
    }
}

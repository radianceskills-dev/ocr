package com.rdskillslab.ocr.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.exp
import kotlin.math.max

/**
 * Lightweight Indra base recognizer used as an optional fallback for low-confidence OCRia lines
 * in the Hybrid / OCRia modes. Loads only `rec.onnx` + its vocabulary from the Indra model dir and
 * returns (text, meanConfidence) per axis-aligned line box (work-frame pixels).
 */
class IndraRecFallback private constructor(
    private val env: OrtEnvironment,
    private val rec: OrtSession,
    private val vocab: Vocab,
    private val height: Int,
) : AutoCloseable {

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun load(env: OrtEnvironment, modelDir: File, opts: OrtSession.SessionOptions): IndraRecFallback? {
            val recFile = File(modelDir, "rec.onnx")
            val metaFile = File(modelDir, "meta.json")
            if (!recFile.isFile || recFile.length() <= 0L || !metaFile.isFile) return null
            return try {
                val meta = json.parseToJsonElement(metaFile.readText()).jsonObject
                val vocab = Vocab.fromJson(meta["vocab"]!!.jsonPrimitive.content)
                val height = meta["rec_height"]?.jsonPrimitive?.content?.toIntOrNull() ?: 32
                IndraRecFallback(env, env.createSession(recFile.absolutePath, opts), vocab, height)
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun recognize(gray: GrayImage, boxes: List<FloatArray>, batch: Int = 32): List<Pair<String, Float>> {
        val out = MutableList(boxes.size) { "" to 0.0f }
        if (boxes.isEmpty()) return out
        val crops = boxes.map { RecPreproc.cropLine(gray, it, height = height) }
        val widths = IntArray(crops.size) { crops[it].width }
        val outNames = rec.outputNames
        val hasConf = "conf" in outNames
        val hasLogits = !hasConf && "logits" in outNames
        val reqOutputs = when {
            hasConf -> setOf("ids", "conf", "lengths")
            hasLogits -> setOf("ids", "logits", "lengths")
            else -> setOf("ids", "lengths")
        }
        for (idx in RecPreproc.widthBatches(widths, batch)) {
            val padded = RecPreproc.padBatch(idx.map { crops[it] })
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(padded.data),
                longArrayOf(padded.batchSize.toLong(), 1, padded.height.toLong(), padded.maxWidth.toLong()),
            ).use { xTensor ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(padded.widths), longArrayOf(padded.batchSize.toLong())).use { wTensor ->
                    rec.run(mapOf("x" to xTensor, "widths" to wTensor), reqOutputs).use { res ->
                        val idsT = res["ids"].get() as OnnxTensor
                        val confT = if (hasConf) res["conf"].get() as OnnxTensor else null
                        val logitsT = if (hasLogits) res["logits"].get() as OnnxTensor else null
                        val lenT = res["lengths"].get() as OnnxTensor
                        val maxT = idsT.info.shape[1].toInt()
                        val idsBuf = idsT.longBuffer
                        val confBuf = confT?.floatBuffer
                        val logitsBuf = logitsT?.floatBuffer
                        val vocabSize = logitsT?.info?.shape?.getOrNull(2)?.toInt() ?: 0
                        val lenBuf = lenT.longBuffer
                        for (k in idx.indices) {
                            val j = idx[k]
                            val n = lenBuf.get(k).toInt().coerceIn(0, maxT)
                            val rowOff = k * maxT
                            val keptIds = ArrayList<Int>()
                            var confSum = 0.0
                            var prevId = -1L
                            for (t in 0 until n) {
                                val id = idsBuf.get(rowOff + t)
                                val isNew = (t == 0 || id != prevId)
                                prevId = id
                                if (id != 0L && isNew) {
                                    keptIds.add(id.toInt())
                                    val cVal = when {
                                        confBuf != null -> confBuf.get(rowOff + t).toDouble()
                                        logitsBuf != null && vocabSize > 0 -> {
                                            val lOff = (rowOff + t) * vocabSize
                                            var maxL = Float.NEGATIVE_INFINITY
                                            for (v in 0 until vocabSize) { val lv = logitsBuf.get(lOff + v); if (lv > maxL) maxL = lv }
                                            var expSum = 0.0
                                            for (v in 0 until vocabSize) expSum += exp((logitsBuf.get(lOff + v) - maxL).toDouble())
                                            exp((logitsBuf.get(lOff + id.toInt()) - maxL).toDouble()) / expSum
                                        }
                                        else -> 1.0
                                    }
                                    confSum += cVal
                                }
                            }
                            val conf = if (keptIds.isNotEmpty()) (confSum / keptIds.size).toFloat() else 0.0f
                            out[j] = vocab.decode(keptIds) to conf
                        }
                    }
                }
            }
        }
        return out
    }

    override fun close() {
        rec.close()
    }
}

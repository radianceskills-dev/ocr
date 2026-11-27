package com.rdskillslab.ocr.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer

/**
 * OCRia-nano-1 TableNet (tablenet.onnx): joint table-structure + layout-class model.
 * Inputs: feats [1,N,68], mask [1,N] bool, pairf [1,N,N,2], image [1,1,1024,1024],
 * boxes [1,N,4] fractions, valid [1,2]. Outputs: node [1,N,2], pair [5,N,N], cls [1,N,13].
 */
class TableNet(modelDir: File, threads: Int = 4) : AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads.coerceIn(1, 4))
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setCPUArenaAllocator(false)
    }
    private val sess: OrtSession

    init {
        val f = File(modelDir, "tablenet.onnx")
        require(f.isFile && f.length() > 0L) { "Missing tablenet.onnx" }
        sess = env.createSession(f.absolutePath, opts)
    }

    fun forward(feats: FloatArray, pairf: FloatArray, n: Int, img: TPageImage?, pboxes: List<FloatArray>): TLogits {
        val side = TableFeatures.IMG_SIDE
        val canvas = img?.canvas() ?: FloatArray(side * side)
        val boxes = img?.boxes(pboxes) ?: FloatArray(n * 4)
        val valid = img?.valid() ?: floatArrayOf(0f, 0f)
        val mask = Array(1) { BooleanArray(n) { true } }
        val tensors = ArrayList<OnnxTensor>()
        try {
            val tFeats = OnnxTensor.createTensor(env, FloatBuffer.wrap(feats), longArrayOf(1, n.toLong(), TableFeatures.FEAT_DIM.toLong()))
            tensors.add(tFeats)
            val tMask = OnnxTensor.createTensor(env, mask)
            tensors.add(tMask)
            val tPairf = OnnxTensor.createTensor(env, FloatBuffer.wrap(pairf), longArrayOf(1, n.toLong(), n.toLong(), 2))
            tensors.add(tPairf)
            val tImage = OnnxTensor.createTensor(env, FloatBuffer.wrap(canvas), longArrayOf(1, 1, side.toLong(), side.toLong()))
            tensors.add(tImage)
            val tBoxes = OnnxTensor.createTensor(env, FloatBuffer.wrap(boxes), longArrayOf(1, n.toLong(), 4))
            tensors.add(tBoxes)
            val tValid = OnnxTensor.createTensor(env, FloatBuffer.wrap(valid), longArrayOf(1, 2))
            tensors.add(tValid)
            sess.run(
                mapOf(
                    "feats" to tFeats, "mask" to tMask, "pairf" to tPairf,
                    "image" to tImage, "boxes" to tBoxes, "valid" to tValid,
                ),
            ).use { res ->
                val nodeT = res.get("node").get() as OnnxTensor
                val pairT = res.get("pair").get() as OnnxTensor
                val clsT = res.get("cls").get() as OnnxTensor
                val node = FloatArray(n * 2)
                nodeT.floatBuffer.position(0)
                nodeT.floatBuffer.get(node)
                val pairShape = pairT.info.shape // [1, 5, N, N] — batch, channel, N, N
                val nPair = pairShape[pairShape.size - 3].toInt()
                val pair = FloatArray(nPair * n * n)
                pairT.floatBuffer.position(0)
                pairT.floatBuffer.get(pair)
                val nCls = clsT.info.shape[2].toInt()
                val cls = FloatArray(n * nCls)
                clsT.floatBuffer.position(0)
                clsT.floatBuffer.get(cls)
                return TLogits(n, node, pair, cls, nPair, nCls)
            }
        } finally {
            tensors.forEach { it.close() }
        }
    }

    override fun close() {
        sess.close()
        opts.close()
    }
}

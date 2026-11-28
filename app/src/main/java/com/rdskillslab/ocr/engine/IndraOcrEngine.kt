package com.rdskillslab.ocr.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.Normalizer
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class OcrLine(
    val box: List<Float>,
    val text: String,
    val conf: Float,
)

data class OcrPageResult(
    val pageNumber: Int,
    val lines: List<OcrLine>,
    val markdown: String,
    val text: String,
    val blocks: List<OcrBlock>,
    val rotationDeg: Int,
    val skewDeg: Float,
    val vertical: Boolean,
    val timingsMs: Map<String, Long>,
    val pageWidth: Int = 0,
    val pageHeight: Int = 0,
    val engineLabel: String = "Indra",
    val layoutInfo: String = "",
)

private data class RecToken(
    val idOrChar: Any, // Int (vocab id) or String (char/math)
    val x: Float,
    val text: String = "",
)

private data class LineRec(
    val text: String,
    val conf: Float,
    val tokens: List<RecToken>,
)

class IndraOcrEngine(
    modelDir: File,
    threads: Int = 4,
    enableMath: Boolean = true,
    private val keepFurniture: Boolean = false,
    private val scriptOverride: String? = null,
) : PageOcrEngine {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val opts: OrtSession.SessionOptions = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads.coerceIn(1, 4))
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setCPUArenaAllocator(false)
    }

    private val det: OrtSession
    private val rec: OrtSession
    private val order: OrtSession?
    private val orient: OrtSession?
    private val script: OrtSession?
    private val groups: Map<String, Pair<OrtSession, Vocab>>
    private val scriptGroups: List<String>
    private val mathReader: MathReader?
    private val orderThumbs: Pair<Int, Int>?
    private val recHw: OrtSession?
    private val hwCls: OrtSession?
    private val hwHeight: Int
    private val hwWindow: Int
    private val hwRouteMin: Float
    private val tsrRel: OrtSession?
    private val tsrSplit: OrtSession?
    private val tsrRefine: OrtSession?
    private val tsrSpan: String
    private val tsrNVocab: Int

    private val vocab: Vocab
    private val longSide: Int
    private val height: Int
    private val window: Int
    private val adaptive: Boolean = true

    private var lastPicLogit: FloatArray? = null
    private var lastPicH: Int = 0
    private var lastPicW: Int = 0
    private var lastPicScale: Float = 1f
    private var pageRtl: Boolean = false

    init {
        fun need(name: String): String {
            val f = File(modelDir, name)
            require(f.isFile) { "Missing required Indra model: ${f.absolutePath}" }
            return f.absolutePath
        }
        fun opt(name: String): OrtSession? {
            val f = File(modelDir, name)
            return if (f.isFile && f.length() > 0L) env.createSession(f.absolutePath, opts) else null
        }

        det = env.createSession(need("det.onnx"), opts)
        rec = env.createSession(need("rec.onnx"), opts)
        order = opt("order.onnx")
        orient = opt("orient.onnx")

        val json = Json { ignoreUnknownKeys = true }
        val meta = json.parseToJsonElement(File(need("meta.json")).readText()).jsonObject
        vocab = Vocab.fromJson(meta["vocab"]!!.jsonPrimitive.content)
        longSide = meta["det_long_side"]!!.jsonPrimitive.int
        height = meta["rec_height"]!!.jsonPrimitive.int
        window = meta["rec_window"]?.jsonPrimitive?.int ?: 1
        scriptGroups = meta["script_groups"]?.jsonArray?.map { it.jsonPrimitive.content }
            ?: listOf("base", "cjk", "rtl", "other")

        val grpMap = LinkedHashMap<String, Pair<OrtSession, Vocab>>()
        for (key in meta.keys) {
            if (key.startsWith("vocab_")) {
                val gName = key.removePrefix("vocab_")
                val gFile = File(modelDir, "rec_$gName.onnx")
                if (gFile.isFile && gFile.length() > 0L) {
                    val gSess = env.createSession(gFile.absolutePath, opts)
                    val gVocab = Vocab.fromJson(meta[key]!!.jsonPrimitive.content)
                    grpMap[gName] = gSess to gVocab
                }
            }
        }
        groups = grpMap
        script = if (groups.isNotEmpty()) opt("script.onnx") else null
        mathReader = if (enableMath) MathReader.load(env, modelDir, opts) else null
        orderThumbs = order?.inputInfo?.get("thumbs")?.let { node ->
            val shape = (node.info as? ai.onnxruntime.TensorInfo)?.shape
            if (shape != null && shape.size >= 5) (shape[3].toInt() to shape[4].toInt()) else null
        }
        recHw = opt("rec_hw.onnx")
        hwCls = if (recHw != null) opt("hw.onnx") else null
        hwHeight = meta["rec_hw_height"]?.jsonPrimitive?.intOrNull ?: height
        hwWindow = meta["rec_hw_window"]?.jsonPrimitive?.intOrNull ?: window
        hwRouteMin = meta["hw_route_min"]?.jsonPrimitive?.floatOrNull ?: 0.5f
        tsrRel = opt("tsr_rel.onnx")
        tsrSplit = if (tsrRel != null) opt("tsr_split.onnx") else null
        tsrRefine = if (tsrRel != null) opt("tsr_refine.onnx") else null
        tsrSpan = meta["tsr_rel_span"]?.jsonPrimitive?.content ?: "geo"
        tsrNVocab = tsrRel?.metadata?.customMetadata?.get("n_vocab")?.toIntOrNull() ?: 0
    }

    override suspend fun recognizeBitmap(
        bitmap: Bitmap,
        pageNumber: Int,
        turn: Boolean,
        onStage: ((String) -> Unit)?,
    ): OcrPageResult = withContext(Dispatchers.Default) {
        val gray = ImageOps.bitmapToGray(bitmap)
        recognizeGray(gray, pageNumber, turn, onStage)
    }

    override suspend fun recognizePdfPages(
        context: Context,
        uri: Uri,
        pagesZeroBased: List<Int>,
        dpi: Float,
        turn: Boolean,
        onProgress: ((done: Int, total: Int, stage: String) -> Unit)?,
    ): List<OcrPageResult> = withContext(Dispatchers.Default) {
        val fd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("Cannot open PDF")
        val renderer = PdfRenderer(fd)
        val results = ArrayList<OcrPageResult>(pagesZeroBased.size)
        try {
            val total = pagesZeroBased.size
            for ((idx, pageIdx) in pagesZeroBased.withIndex()) {
                coroutineContext.ensureActive()
                if (pageIdx < 0 || pageIdx >= renderer.pageCount) continue
                onProgress?.invoke(idx, total, "Rendering PDF page ${pageIdx + 1}…")
                val page = renderer.openPage(pageIdx)
                val scale = dpi / 72.0f
                val w = max(1, (page.width * scale).roundToInt()).coerceAtMost(3200)
                val h = max(1, (page.height * scale).roundToInt()).coerceAtMost(3200)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                } finally {
                    page.close()
                }
                val gray = try {
                    ImageOps.bitmapToGray(bmp)
                } finally {
                    bmp.recycle()
                }
                val res = recognizeGray(gray, pageIdx + 1, turn = turn) { stage ->
                    onProgress?.invoke(idx, total, "Page ${pageIdx + 1}: $stage")
                }
                results.add(res)
                onProgress?.invoke(idx + 1, total, "Completed page ${pageIdx + 1}")
            }
        } finally {
            renderer.close()
            fd.close()
        }
        results
    }

    private fun preview(gray: GrayImage, side: Int = 1600): GrayImage {
        val s = side.toFloat() / max(gray.height, gray.width)
        if (s >= 1.0f) return gray
        val nw = max(1, (gray.width * s).roundToInt())
        val nh = max(1, (gray.height * s).roundToInt())
        return ImageOps.resize(gray, nw, nh)
    }

    private fun estimateSkew(gray: GrayImage, side: Int = 800): Float = Deskew.estimateSkew(gray, side)

    private fun orientation(gray: GrayImage): Int {
        val sess = orient ?: return 0
        return OrientClassifier.classify(env, sess, gray)
    }

    private fun detectAt(gray: GrayImage, targetLongSide: Int): Pair<List<DetBox>, Float> {
        val input = DetPost.pageToInput(gray, targetLongSide)
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(input.data),
            longArrayOf(1, 1, input.height.toLong(), input.width.toLong())
        ).use { tensor ->
            det.run(mapOf("x" to tensor)).use { res ->
                val outTensor = res[0] as OnnxTensor
                val shape = outTensor.info.shape // [1, C, h, w]
                val c = shape[1].toInt()
                val oh = shape[2].toInt()
                val ow = shape[3].toInt()
                val planeSize = oh * ow
                val buf = outTensor.floatBuffer

                val core = FloatArray(planeSize)
                val top = FloatArray(planeSize)
                val bot = FloatArray(planeSize)
                buf.position(0)
                buf.get(core)
                buf.position(planeSize)
                buf.get(top)
                buf.position(2 * planeSize)
                buf.get(bot)

                if (c > 3) {
                    val pic = FloatArray(planeSize)
                    buf.position(3 * planeSize)
                    buf.get(pic)
                    lastPicLogit = pic
                    lastPicH = oh
                    lastPicW = ow
                    lastPicScale = input.scale
                } else {
                    lastPicLogit = null
                }
                return DetPost.decode(core, top, bot, oh, ow) to input.scale
            }
        }
    }

    private fun detectAll(gray: GrayImage): Pair<List<FloatArray>, List<FloatArray>> {
        lastPicLogit = null
        var (boxes, s) = detectAt(gray, longSide)
        if (adaptive && boxes.size >= 8) {
            val medH = OrderPost.median(FloatArray(boxes.size) { boxes[it].y1 - boxes[it].y0 })
            if (medH < ADAPTIVE_MIN_H) {
                val ls = (min(ADAPTIVE_MAX_SIDE.toFloat(), longSide * ADAPTIVE_TARGET_H / max(medH, 1.0f)).toInt() / 32) * 32
                if (ls > longSide) {
                    val second = detectAt(gray, ls)
                    boxes = second.first
                    s = second.second
                }
            }
        }
        val scaledBoxes = boxes.map { b ->
            floatArrayOf(
                (b.x0 / s).coerceIn(0f, gray.width.toFloat()),
                (b.y0 / s).coerceIn(0f, gray.height.toFloat()),
                (b.x1 / s).coerceIn(0f, gray.width.toFloat()),
                (b.y1 / s).coerceIn(0f, gray.height.toFloat()),
            )
        }
        val picLogit = lastPicLogit
        val pics = if (picLogit != null) {
            DetPost.pictureBoxes(picLogit, lastPicH, lastPicW, lastPicScale, gray.width, gray.height)
        } else {
            emptyList()
        }
        return scaledBoxes to pics
    }

    private fun lineGroups(crops: List<LineCrop>, batch: Int = 64): Pair<List<String>, BooleanArray> {
        val out = MutableList(crops.size) { "base" }
        val sure = BooleanArray(crops.size) { true }
        val scriptSess = script ?: return out to sure
        val widths = IntArray(crops.size) { crops[it].width }
        for (idx in RecPreproc.widthBatches(widths, batch)) {
            val padded = RecPreproc.padBatch(idx.map { crops[it] })
            OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(padded.data),
                longArrayOf(padded.batchSize.toLong(), 1, padded.height.toLong(), padded.maxWidth.toLong())
            ).use { xTensor ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(padded.widths), longArrayOf(padded.batchSize.toLong())).use { wTensor ->
                    scriptSess.run(mapOf("x" to xTensor, "widths" to wTensor)).use { res ->
                        val t = res[0] as OnnxTensor
                        val shape = t.info.shape
                        val buf = t.floatBuffer
                        if (shape.size == 1) {
                            for (k in idx.indices) {
                                val p = buf.get(k)
                                val g = if (p > 0.5f) "cjk" else "base"
                                val pk = max(p, 1.0f - p)
                                out[idx[k]] = if (g in groups) g else "base"
                                sure[idx[k]] = pk > ROUTE_SURE
                            }
                        } else {
                            val numCls = shape[1].toInt()
                            for (k in idx.indices) {
                                val off = k * numCls
                                var maxIdx = 0
                                var maxP = Float.NEGATIVE_INFINITY
                                for (c in 0 until numCls) {
                                    val p = buf.get(off + c)
                                    if (p > maxP) { maxP = p; maxIdx = c }
                                }
                                val g = scriptGroups.getOrElse(maxIdx) { "base" }
                                out[idx[k]] = if (g in groups) g else "base"
                                sure[idx[k]] = maxP > ROUTE_SURE
                            }
                        }
                    }
                }
            }
        }
        return out to sure
    }

    /** Per base-height line crop, whether hw.onnx calls it handwritten (p >= hwRouteMin). */
    private fun hwLines(crops: List<LineCrop>, batch: Int = 64): BooleanArray {
        val out = BooleanArray(crops.size)
        val cls = hwCls ?: return out
        val widths = IntArray(crops.size) { crops[it].width }
        for (idx in RecPreproc.widthBatches(widths, batch)) {
            val padded = RecPreproc.padBatch(idx.map { crops[it] })
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(padded.data),
                longArrayOf(padded.batchSize.toLong(), 1, padded.height.toLong(), padded.maxWidth.toLong())
            ).use { xTensor ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(padded.widths), longArrayOf(padded.batchSize.toLong())).use { wTensor ->
                    cls.run(mapOf("x" to xTensor, "widths" to wTensor)).use { res ->
                        val buf = (res[0] as OnnxTensor).floatBuffer
                        for (k in idx.indices) out[idx[k]] = buf.get(k) >= hwRouteMin
                    }
                }
            }
        }
        return out
    }

    private fun recognizeLines(
        gray: GrayImage,
        boxes: List<FloatArray>,
        vertical: Boolean,
        batch: Int = 64,
    ): List<LineRec> {
        if (boxes.isEmpty()) return emptyList()
        val darkFlags = if (window > 1) BooleanArray(boxes.size) { RecPreproc.isDarkLine(gray, boxes[it]) } else null
        val crops = boxes.indices.map { i ->
            RecPreproc.cropLine(gray, boxes[i], height = height, window = 1, darkOverride = darkFlags?.get(i))
        }
        val tall = if (window > 1) {
            boxes.indices.map { i ->
                RecPreproc.cropLine(gray, boxes[i], height = height, window = window, darkOverride = darkFlags?.get(i))
            }
        } else {
            crops
        }

        val out = MutableList(crops.size) { LineRec("", 0.0f, emptyList()) }
        val recGroupsBuilt: List<Triple<OrtSession, Vocab, Pair<List<Int>, Boolean>>> = when {
            scriptOverride != null && scriptOverride != "auto" -> {
                val all = boxes.indices.toList()
                val g = groups[scriptOverride]
                if (g != null) listOf(Triple(g.first, g.second, all to true))
                else listOf(Triple(rec, vocab, all to false))
            }
            vertical && "cjk" in groups -> {
                val (s, v) = groups["cjk"]!!
                listOf(Triple(s, v, boxes.indices.toList() to true))
            }
            script != null -> {
                val (names, sure) = lineGroups(crops, batch)
                val baseSel = boxes.indices.filter { names[it] == "base" || !sure[it] }
                val list = ArrayList<Triple<OrtSession, Vocab, Pair<List<Int>, Boolean>>>()
                list.add(Triple(rec, vocab, baseSel to false))
                for ((gName, pair) in groups) {
                    val gSel = boxes.indices.filter { names[it] == gName }
                    if (gSel.isNotEmpty()) {
                        list.add(Triple(pair.first, pair.second, gSel to true))
                    }
                }
                list
            }
            else -> listOf(Triple(rec, vocab, boxes.indices.toList() to false))
        }

        val recGroups = recGroupsBuilt.toMutableList()
        val rhw = recHw
        var hwCropSrc: List<LineCrop> = crops
        if (rhw != null && hwCls != null && !vertical && crops.isNotEmpty()) {
            val hwFlags = hwLines(crops, batch)
            val baseIdx = recGroups.indexOfFirst { it.first === rec }
            if (baseIdx >= 0) {
                val baseSel = recGroups[baseIdx].third.first
                val moved = baseSel.filter { hwFlags[it] }
                if (moved.isNotEmpty()) {
                    recGroups[baseIdx] = Triple(rec, vocab, baseSel.filter { !hwFlags[it] } to false)
                    recGroups.add(Triple(rhw, vocab, moved to false))
                    val src = MutableList(crops.size) { crops[it] }
                    for (j in moved) {
                        src[j] = RecPreproc.cropLine(gray, boxes[j], height = hwHeight, window = hwWindow)
                    }
                    hwCropSrc = src
                }
            }
        }

        val bestConf = FloatArray(crops.size) { -1.0f }
        for ((sess, vcb, selPair) in recGroups) {
            val (sel, asChars) = selPair
            if (sel.isEmpty()) continue
            val selWidths = IntArray(sel.size) { crops[sel[it]].width }
            for (part in RecPreproc.widthBatches(selWidths, batch)) {
                val idx = part.map { sel[it] }
                val src = when {
                    sess === rhw -> hwCropSrc
                    sess === rec -> tall
                    else -> crops
                }
                val padded = RecPreproc.padBatch(idx.map { src[it] })
                val outNames = sess.outputNames
                val hasConf = "conf" in outNames
                val hasLogits = !hasConf && "logits" in outNames
                val reqOutputs = when {
                    hasConf -> setOf("ids", "conf", "lengths")
                    hasLogits -> setOf("ids", "logits", "lengths")
                    else -> setOf("ids", "lengths")
                }
                OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(padded.data),
                    longArrayOf(padded.batchSize.toLong(), 1, padded.height.toLong(), padded.maxWidth.toLong())
                ).use { xTensor ->
                    OnnxTensor.createTensor(env, LongBuffer.wrap(padded.widths), longArrayOf(padded.batchSize.toLong())).use { wTensor ->
                        sess.run(mapOf("x" to xTensor, "widths" to wTensor), reqOutputs).use { res ->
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
                            val stride = padded.maxWidth.toFloat() / max(maxT, 1)

                            for (k in idx.indices) {
                                val j = idx[k]
                                val n = lenBuf.get(k).toInt().coerceIn(0, maxT)
                                val rowOff = k * maxT
                                val keptIds = ArrayList<Int>()
                                val keptSteps = ArrayList<Int>()
                                var confSum = 0.0
                                var prevId = -1L
                                for (t in 0 until n) {
                                    val id = idsBuf.get(rowOff + t)
                                    val isNew = (t == 0 || id != prevId)
                                    prevId = id
                                    if (id != 0L && isNew) {
                                        keptIds.add(id.toInt())
                                        keptSteps.add(t)
                                        val cVal = when {
                                            confBuf != null -> confBuf.get(rowOff + t).toDouble()
                                            logitsBuf != null && vocabSize > 0 -> {
                                                val lOff = (rowOff + t) * vocabSize
                                                var maxL = Float.NEGATIVE_INFINITY
                                                for (v in 0 until vocabSize) {
                                                    val lv = logitsBuf.get(lOff + v)
                                                    if (lv > maxL) maxL = lv
                                                }
                                                var expSum = 0.0
                                                for (v in 0 until vocabSize) {
                                                    expSum += kotlin.math.exp((logitsBuf.get(lOff + v) - maxL).toDouble())
                                                }
                                                kotlin.math.exp((logitsBuf.get(lOff + id.toInt()) - maxL).toDouble()) / expSum
                                            }
                                            else -> 1.0
                                        }
                                        confSum += cVal
                                    }
                                }
                                val conf = if (keptIds.isNotEmpty()) (confSum / keptIds.size).toFloat() else 0.0f
                                if (conf <= bestConf[j]) continue
                                bestConf[j] = conf

                                val b = boxes[j]
                                val h = max(1.0f, b[3] - b[1])
                                val ix0 = floor(b[0] - RecPreproc.PAD_X * h)
                                val cw = ceil(b[2] + RecPreproc.PAD_X * h) - ix0
                                val f = cw / (if (sess === rhw) hwCropSrc[j].width else crops[j].width)

                                val toks = keptIds.indices.map { ti ->
                                    val xPos = ix0 + (keptSteps[ti] + 0.5f) * stride * f
                                    val tokVal: Any = if (asChars) vcb.chars[keptIds[ti] - 1] else keptIds[ti]
                                    val tokText = if (asChars) tokVal as String else vcb.chars.getOrElse(keptIds[ti] - 1) { "" }
                                    RecToken(tokVal, xPos, tokText)
                                }
                                out[j] = if (conf >= MIN_CONF) {
                                    LineRec(vcb.decode(keptIds), conf, toks)
                                } else {
                                    LineRec("", conf, emptyList())
                                }
                            }
                        }
                    }
                }
            }
        }

        val mr = mathReader
        if (mr != null && crops.isNotEmpty()) {
            val flags = mr.flags(crops, batch)
            val mathIdx = flags.indices.filter { flags[it] }
            if (mathIdx.isNotEmpty()) {
                val mathBoxes = mathIdx.map { boxes[it] }
                val mathRes = mr.read(gray, mathBoxes, batch)
                for (mi in mathIdx.indices) {
                    val j = mathIdx[mi]
                    val (text, conf) = mathRes[mi]
                    if ('$' in text && conf >= MathReader.MATH_MIN_CONF) {
                        val xc = 0.5f * (boxes[j][0] + boxes[j][2])
                        out[j] = LineRec(text, 1.0f, listOf(RecToken(text, xc, text)))
                    }
                }
            }
        }
        return out
    }

    private fun isSpaceToken(tok: Any): Boolean =
        tok == " " || tok == vocab.index[" "]

    private fun decodeTokens(toks: List<RecToken>): String {
        if (toks.isNotEmpty() && toks[0].idOrChar is String) {
            val raw = toks.joinToString("") { it.idOrChar as String }
                .trim()
                .replace(Regex("\\s+"), " ")
            val normalized = Normalizer.normalize(raw, Normalizer.Form.NFC)
            return if (RtlBidi.hasRtl(normalized)) {
                RtlBidi.flip(normalized, baseRtl = if (pageRtl) true else null)
            } else {
                normalized
            }
        }
        return vocab.decode(toks.map { it.idOrChar as Int })
    }

    private fun gutterCuts(boxes: List<FloatArray>, rec: List<LineRec>): List<List<Float>> {
        val lefts = FloatArray(boxes.size) { boxes[it][0] }
        val rights = FloatArray(boxes.size) { boxes[it][2] }
        return boxes.indices.map { i ->
            val b = boxes[i]
            val h = max(1.0f, b[3] - b[1])
            val xs = rec[i].tokens.filter { !isSpaceToken(it.idOrChar) }.map { it.x }
            val mine = ArrayList<Float>()
            for (k in 0 until xs.size - 1) {
                val a = xs[k]
                val c = xs[k + 1]
                if (c - a <= GUTTER_GAP * h) continue
                val gl = a + 0.35f * h
                val gr = c - 0.35f * h
                var near = 0
                for (j in boxes.indices) {
                    if (j == i) continue
                    if (abs(rights[j] - gl) < 0.5f * h || abs(lefts[j] - gr) < 0.5f * h) {
                        near++
                    }
                }
                if (near >= GUTTER_EDGES) mine.add(0.5f * (a + c))
            }
            mine
        }
    }

    private fun splitLine(
        box: FloatArray,
        toks: List<RecToken>,
        gap: Float,
        at: List<Float> = emptyList(),
    ): List<Triple<FloatArray, String, List<RecToken>>> {
        val h = max(1.0f, box[3] - box[1])
        val segs = ArrayList<MutableList<RecToken>>()
        segs.add(ArrayList())
        var prev: Float? = null
        val sortedAt = at.sorted()
        for (tk in toks) {
            val x = tk.x
            if (!isSpaceToken(tk.idOrChar)) {
                val cut = prev != null && (x - prev > gap * h || sortedAt.any { it > prev && it < x })
                if (cut) segs.add(ArrayList())
                prev = x
            }
            segs.last().add(tk)
        }
        if (segs.size == 1) {
            return listOf(Triple(box.copyOf(), decodeTokens(toks), toks))
        }
        val out = ArrayList<Triple<FloatArray, String, List<RecToken>>>()
        for (sg in segs) {
            val text = decodeTokens(sg).trim()
            val xs = sg.filter { !isSpaceToken(it.idOrChar) }.map { it.x }
            if (text.isNotEmpty() && xs.isNotEmpty()) {
                val bx = floatArrayOf(
                    max(box[0], xs.min() - 0.35f * h),
                    box[1],
                    min(box[2], xs.max() + 0.35f * h),
                    box[3],
                )
                out.add(Triple(bx, text, sg))
            }
        }
        return out
    }

    private fun tidyLines(
        boxesIn: List<FloatArray>,
        recIn: List<LineRec>,
        rtl: Boolean,
    ): Pair<List<FloatArray>, List<LineRec>> {
        val n = recIn.size
        val keep = BooleanArray(n) { true }
        val boxes = boxesIn.map { it.copyOf() }.toMutableList()
        val rec = recIn.toMutableList()
        val h = FloatArray(n) { boxes[it][3] - boxes[it][1] }
        val w = FloatArray(n) { boxes[it][2] - boxes[it][0] }

        for (i in 0 until n) {
            val core = rec[i].text.replace(" ", "")
            if (core.isNotEmpty() && core.all { it in LEADER_CHARS }) {
                val wide = w[i] >= 3f * h[i]
                if (core.length >= 3 || wide || core.none { it in DASHES }) {
                    keep[i] = false
                }
            }
        }

        val spaceId = vocab.index[" "]
        for (i in 0 until n) {
            val t = rec[i].text.trim()
            if (!keep[i] || !((t.length == 1 && t[0] in BULLETS) || ENUMERATOR.matches(t))) continue
            var best: Int? = null
            var bestGap: Float? = null
            for (j in 0 until n) {
                if (j == i || !keep[j] || rec[j].text.isBlank()) continue
                val ov = min(boxes[i][3], boxes[j][3]) - max(boxes[i][1], boxes[j][1])
                if (ov < 0.5f * min(h[i], h[j])) continue
                val gap = if (rtl) boxes[i][0] - boxes[j][2] else boxes[j][0] - boxes[i][2]
                if (gap >= -0.3f * h[i] && gap <= MARKER_GAP * max(h[i], h[j]) &&
                    (bestGap == null || gap < bestGap)
                ) {
                    best = j
                    bestGap = gap
                }
            }
            val bIdx = best ?: continue
            val (tj, cj, kj) = rec[bIdx]
            val chars = kj.isNotEmpty() && kj[0].idOrChar is String
            val sp: Any? = if (chars) " " else spaceId
            var newToks = kj
            val toksI = rec[i].tokens
            if (!rtl && toksI.isNotEmpty() && kj.isNotEmpty() && sp != null &&
                (toksI[0].idOrChar is String) == chars
            ) {
                val xMid = 0.5f * (boxes[i][2] + boxes[bIdx][0])
                newToks = toksI + listOf(RecToken(sp, xMid)) + kj
            }
            rec[bIdx] = LineRec("$t ${tj.trim()}", cj, newToks)
            boxes[bIdx] = floatArrayOf(
                min(boxes[i][0], boxes[bIdx][0]),
                min(boxes[i][1], boxes[bIdx][1]),
                max(boxes[i][2], boxes[bIdx][2]),
                max(boxes[i][3], boxes[bIdx][3]),
            )
            keep[i] = false
        }

        val outBoxes = ArrayList<FloatArray>()
        val outRec = ArrayList<LineRec>()
        for (i in 0 until n) {
            if (keep[i]) {
                outBoxes.add(boxes[i])
                outRec.add(rec[i])
            }
        }
        return outBoxes to outRec
    }

    private data class OrderResult(
        val order: IntArray,
        val cls: FloatArray?,
        val same: FloatArray?,
        val numClasses: Int,
        val tab: FloatArray? = null,
    )

    private fun readingOrder(
        boxes: List<FloatArray>,
        texts: List<String>,
        w: Float,
        h: Float,
        gray: GrayImage? = null,
        imgBoxes: List<FloatArray>? = null,
    ): OrderResult {
        val n = boxes.size
        if (n < 2 || order == null) {
            return OrderResult(OrderPost.orderXycut(boxes), null, null, 0)
        }
        val feats = OrderPost.lineFeatures(boxes, w, h, texts)
        val mask = ByteArray(n) { 1 }
        val tensors = ArrayList<OnnxTensor>()
        try {
            val fTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(feats), longArrayOf(1, n.toLong(), OrderPost.N_FEATS.toLong()))
            tensors.add(fTensor)
            val mTensor = OnnxTensor.createTensor(env, ByteBuffer.wrap(mask), longArrayOf(1, n.toLong()), ai.onnxruntime.OnnxJavaType.BOOL)
            tensors.add(mTensor)
            val feed = HashMap<String, OnnxTensor>()
            feed["feats"] = fTensor
            feed["mask"] = mTensor
            val thumbSize = orderThumbs
            if (thumbSize != null) {
                val (th, tw) = thumbSize
                val src = imgBoxes ?: boxes
                val thumbData = if (gray != null) OrderPost.lineThumbs(gray, src, th, tw) else FloatArray(n * th * tw)
                val tTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(thumbData), longArrayOf(1, n.toLong(), 1, th.toLong(), tw.toLong()))
                tensors.add(tTensor)
                feed["thumbs"] = tTensor
                val hasImg = FloatArray(n) { if (gray != null) 1f else 0f }
                val hTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(hasImg), longArrayOf(1, n.toLong()))
                tensors.add(hTensor)
                feed["has_img"] = hTensor
            }
            order.run(feed).use { res ->
                val aTensor = res[0] as OnnxTensor
                val aArr = FloatArray(n * n)
                aTensor.floatBuffer.get(aArr)
                if (res.size() >= 3) {
                    val clsT = res[1] as OnnxTensor
                    val sameT = res[2] as OnnxTensor
                    val numCls = clsT.info.shape[2].toInt()
                    val clsArr = FloatArray(n * numCls)
                    clsT.floatBuffer.get(clsArr)
                    val sameArr = FloatArray(n * n)
                    sameT.floatBuffer.get(sameArr)
                    var tabArr: FloatArray? = null
                    if (res.size() >= 4) {
                        val tabT = res[3] as OnnxTensor
                        val tabShape = tabT.info.shape
                        val tabLen = tabShape.fold(1L) { acc, d -> acc * d }.toInt()
                        tabArr = FloatArray(tabLen)
                        tabT.floatBuffer.get(tabArr)
                    }
                    val ord = OrderPost.decodeBlocksOrder(aArr, sameArr, boxes, clsArr, n, numCls)
                    return OrderResult(ord, clsArr, sameArr, numCls, tabArr)
                }
                return OrderResult(OrderPost.decodeOrder(aArr, n), null, null, 0)
            }
        } finally {
            tensors.forEach { it.close() }
        }
    }

    private fun unrotateBox(box: FloatArray, degrees: Float, w: Float, h: Float): List<Float> {
        val rad = Math.toRadians((-degrees).toDouble())
        val cosA = cos(rad)
        val sinA = sin(rad)
        val cx = w / 2.0
        val cy = h / 2.0
        val xs = floatArrayOf(box[0], box[2], box[0], box[2])
        val ys = floatArrayOf(box[1], box[1], box[3], box[3])
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (i in 0..3) {
            val dx = xs[i] - cx
            val dy = ys[i] - cy
            val nx = (cx + dx * cosA + dy * sinA).toFloat().coerceIn(0f, w)
            val ny = (cy - dx * sinA + dy * cosA).toFloat().coerceIn(0f, h)
            minX = min(minX, nx)
            minY = min(minY, ny)
            maxX = max(maxX, nx)
            maxY = max(maxY, ny)
        }
        return listOf(minX, minY, maxX, maxY)
    }

    private fun recognizeGray(
        rawGray: GrayImage,
        pageNumber: Int,
        turn: Boolean,
        onStage: ((String) -> Unit)?,
    ): OcrPageResult {
        val timings = LinkedHashMap<String, Long>()

        onStage?.invoke("Checking orientation & skew…")
        val tOrient0 = System.nanoTime()
        val small = preview(rawGray)
        var skew = estimateSkew(small)
        val k = if (turn) {
            val orientTarget = if (abs(skew) >= DESKEW_MIN) ImageOps.rotateAngle(small, skew) else small
            orientation(orientTarget)
        } else 0
        val q = if (k == VERTICAL) 1 else ((4 - (k % 4)) % 4)
        var gray = when {
            k == VERTICAL -> ImageOps.rotate90CCW(rawGray, 1)
            k != 0 -> ImageOps.rotate90CCW(rawGray, 4 - (k % 4))
            else -> rawGray
        }
        if (k in listOf(1, 3, VERTICAL)) {
            skew = estimateSkew(ImageOps.rotate90CCW(small, q))
        }
        if (abs(skew) >= DESKEW_MIN) {
            gray = ImageOps.rotateAngle(gray, skew)
        } else {
            skew = 0f
        }
        timings["orient_ms"] = (System.nanoTime() - tOrient0) / 1_000_000L

        // Gentle contrast recovery for faint / low-contrast scans (no-op on full-range pages).
        gray = ScanPreproc.normalize(gray)

        onStage?.invoke("Detecting text lines…")
        val tDet0 = System.nanoTime()
        val (boxes, pictures) = detectAll(gray)
        timings["det_ms"] = (System.nanoTime() - tDet0) / 1_000_000L

        onStage?.invoke("Recognizing ${boxes.size} lines…")
        val tRec0 = System.nanoTime()
        val vertical = k == VERTICAL
        val recRes = recognizeLines(gray, boxes, vertical = vertical)
        timings["rec_ms"] = (System.nanoTime() - tRec0) / 1_000_000L

        onStage?.invoke("Ordering & formatting…")
        val tOrder0 = System.nanoTime()
        var letters = 0
        var nRtl = 0
        for (r in recRes) {
            for (c in r.text) {
                if (c.isLetter()) {
                    letters++
                    if (RtlBidi.isRtl(c)) nRtl++
                }
            }
        }
        pageRtl = nRtl > letters - nRtl
        val widthF = gray.width.toFloat()
        val heightF = gray.height.toFloat()

        fun geo(b: FloatArray): FloatArray = if (!pageRtl) b else floatArrayOf(widthF - b[2], b[1], widthF - b[0], b[3])

        val nb = ArrayList<FloatArray>()
        val nrec = ArrayList<LineRec>()
        val cuts = if (boxes.isNotEmpty()) gutterCuts(boxes, recRes) else emptyList()
        for (i in boxes.indices) {
            for ((bx, tx, tk) in splitLine(boxes[i], recRes[i].tokens, SPLIT_GAP, cuts[i])) {
                nb.add(bx)
                nrec.add(LineRec(tx, recRes[i].conf, tk))
            }
        }
        val (cleanBoxes, cleanRec) = tidyLines(nb, nrec, pageRtl)
        val texts = cleanRec.map { it.text }
        val ordRes = runCatching {
            readingOrder(cleanBoxes.map(::geo), texts, widthF, heightF, gray, cleanBoxes)
        }.getOrElse { OrderResult(OrderPost.orderXycut(cleanBoxes.map(::geo)), null, null, 0) }
        var finalOrder = ordRes.order
        var cls = ordRes.cls
        var same = ordRes.same
        val numCls = ordRes.numClasses

        if (vertical && cls != null && same != null) {
            val blks = OrderPost.xycutBlocks(cleanBoxes)
            finalOrder = blks.flatMap { it.toList() }.toIntArray()
            val n = cleanBoxes.size
            val newSame = FloatArray(n * n) { -1f }
            for (b in blks) {
                for (i in b) for (j in b) newSame[i * n + j] = 1f
            }
            val newCls = cls.copyOf()
            for (gLabel in OrderPost.GRID_LABELS) {
                val cid = OrderPost.BLOCK_CLASSES.indexOf(gLabel)
                if (cid >= 0) {
                    for (i in 0 until n) newCls[i * numCls + cid] = -1e4f
                }
            }
            cls = newCls
            same = newSame
        }
        timings["order_ms"] = (System.nanoTime() - tOrder0) / 1_000_000L
        timings["total_ms"] = timings.values.sum()

        val ocrLines = finalOrder.map { i ->
            val b = cleanBoxes[i]
            val mapped = if (skew != 0f) unrotateBox(b, skew, widthF, heightF) else b.toList()
            OcrLine(mapped, cleanRec[i].text, cleanRec[i].conf)
        }
        val blocks = if (cls != null && same != null) {
            LayoutPost.pageBlocks(cleanBoxes.map(::geo), texts, finalOrder, cls, same, cleanBoxes.size, numCls)
                .map { blk ->
                    val bArr = blk.bbox.toFloatArray()
                    val unMirrored = geo(bArr)
                    val finalB = if (skew != 0f) unrotateBox(unMirrored, skew, widthF, heightF) else unMirrored.toList()
                    blk.copy(bbox = finalB)
                }
        } else {
            emptyList()
        }
        val markdown = if (cls != null && same != null) {
            val cells = cleanBoxes.indices.associateWith { i ->
                splitLine(cleanBoxes[i], cleanRec[i].tokens, CELL_GAP).map { (bx, tx, _) -> geo(bx) to tx }
            }
            val pics = if (!vertical && pictures.isNotEmpty()) pictures.map(::geo) else null
            val tableOverrides = if (!vertical) {
                runCatching { nativeTables(gray, cleanBoxes, cleanRec, finalOrder, cls, same, cleanBoxes.size, numCls, pageRtl) }.getOrDefault(emptyMap())
            } else emptyMap()
            LayoutPost.pageMarkdown(
                boxes = cleanBoxes.map(::geo),
                texts = texts,
                order = finalOrder,
                clsLogits = cls,
                same = same,
                n = cleanBoxes.size,
                numClasses = numCls,
                keepFurniture = keepFurniture,
                cells = cells,
                pictures = pics,
                tableOverrides = tableOverrides,
            )
        } else {
            ocrLines.joinToString("\n") { it.text }
        }

        return OcrPageResult(
            pageNumber = pageNumber,
            lines = ocrLines,
            markdown = markdown,
            text = ocrLines.joinToString("\n") { it.text },
            blocks = blocks,
            rotationDeg = if (vertical) 0 else 90 * k,
            skewDeg = (skew * 100f).roundToInt() / 100f,
            vertical = vertical,
            timingsMs = timings,
            pageWidth = gray.width,
            pageHeight = gray.height,
        )
    }

    /** tsr_split.onnx separator maps for a table crop: (prob[3,vh,vw], mapPxPerPagePx, origin). */
    private fun splitMaps(gray: GrayImage, bbox: FloatArray, lineH: Float): TableRel.SplitMaps? {
        val ts = tsrSplit ?: return null
        val H = gray.height; val W = gray.width
        val m = 1.5f * lineH
        val x0 = max((bbox[0] - m).toInt(), 0); val y0 = max((bbox[1] - m).toInt(), 0)
        val x1 = min(ceil((bbox[2] + m).toDouble()).toInt(), W); val y1 = min(ceil((bbox[3] + m).toDouble()).toInt(), H)
        if (x1 <= x0 || y1 <= y0) return null
        val cw = x1 - x0; val ch = y1 - y0
        val cropPx = ByteArray(cw * ch)
        for (y in 0 until ch) System.arraycopy(gray.pixels, (y0 + y) * W + x0, cropPx, y * cw, cw)
        val crop = GrayImage(cw, ch, cropPx)
        var s = TableRel.SPLIT_TEXT_PX / max(lineH, 1f)
        if (max(ch, cw) * s > TableRel.SPLIT_MAX_SIDE) s = TableRel.SPLIT_MAX_SIDE.toFloat() / max(ch, cw)
        val nh = max(1, (ch * s).roundToInt()); val nw = max(1, (cw * s).roundToInt())
        if (min(nh, nw) < 16) return null
        val small = ImageOps.resize(crop, nw, nh, forceBilinear = s >= 1f)
        val ph = ((nh + TableRel.SPLIT_PAD_TO - 1) / TableRel.SPLIT_PAD_TO) * TableRel.SPLIT_PAD_TO
        val pw = ((nw + TableRel.SPLIT_PAD_TO - 1) / TableRel.SPLIT_PAD_TO) * TableRel.SPLIT_PAD_TO
        val x = FloatArray(ph * pw)
        for (y in 0 until nh) for (xx in 0 until nw) x[y * pw + xx] = 1f - (small.pixels[y * nw + xx].toInt() and 0xFF) / 255f
        OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, 1, ph.toLong(), pw.toLong())).use { xt ->
            ts.run(mapOf("x" to xt)).use { res ->
                val logits = (res[0] as OnnxTensor)
                val shape = logits.info.shape // [1,3,ph,pw]
                val lh = shape[2].toInt(); val lw = shape[3].toInt()
                val buf = logits.floatBuffer
                val vh = (nh + TableRel.SPLIT_STRIDE - 1) / TableRel.SPLIT_STRIDE
                val vw = (nw + TableRel.SPLIT_STRIDE - 1) / TableRel.SPLIT_STRIDE
                val prob = FloatArray(3 * vh * vw)
                for (k in 0 until 3) for (r in 0 until vh) for (c in 0 until vw) {
                    val lv = buf.get((k * lh + r) * lw + c)
                    prob[(k * vh + r) * vw + c] = (1.0 / (1.0 + kotlin.math.exp(-lv.toDouble()))).toFloat()
                }
                return TableRel.SplitMaps(prob, vh, vw, s / TableRel.SPLIT_STRIDE, x0.toFloat(), y0.toFloat())
            }
        }
    }

    private fun flipGray(gray: GrayImage): GrayImage {
        val out = ByteArray(gray.pixels.size)
        val W = gray.width
        for (y in 0 until gray.height) for (x in 0 until W)
            out[y * W + x] = gray.pixels[y * W + (W - 1 - x)]
        return GrayImage(W, gray.height, out)
    }

    /** Native table HTML from tsr_rel (+split/refine) for one block's lines [(image box, tokens)]. */
    private fun readTable(gray: GrayImage, lines: List<Pair<FloatArray, List<TableRel.Tok>>>, mirror: Boolean): String? {
        val rel = tsrRel ?: return null
        var words = TableRel.wordsOf(lines)
        if (words.size < 2) return null
        var g = gray
        if (mirror) {
            val W = gray.width.toFloat()
            g = flipGray(gray)
            for (w in words) {
                val x0 = w.box[0]; val x1 = w.box[2]
                w.box[0] = W - x1; w.box[2] = W - x0
            }
            words = words.sortedWith(compareBy({ it.line }, { it.box[0] }))
            val byLine = HashMap<Int, MutableList<TableRel.TWord>>()
            for (w in words) byLine.getOrPut(w.line) { ArrayList() }.add(w)
            for (ws in byLine.values) for ((k, w) in ws.withIndex()) { w.pos = k; w.n = ws.size }
        }
        val boxes = Array(words.size) { words[it].box }
        val bbox = floatArrayOf(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] })
        var feat = TableRel.wordFeatures(words, g, bbox)
        val nf = (rel.inputInfo["feat"]?.info as? ai.onnxruntime.TensorInfo)?.shape?.lastOrNull()?.toInt() ?: feat[0].size
        if (nf > TableRel.N_FEAT_BASE) {
            val lineH = TableRel.medianPublic(FloatArray(boxes.size) { boxes[it][3] - boxes[it][1] })
            val maps = splitMaps(g, bbox, lineH)
            val sf = TableRel.splitFeatures(boxes, maps)
            feat = Array(feat.size) { i -> feat[i] + sf[i] }
        }
        if (nf < feat[0].size) feat = Array(feat.size) { i -> feat[i].copyOf(nf) }
        val n = words.size
        val featFlat = FloatArray(n * nf)
        for (i in 0 until n) System.arraycopy(feat[i], 0, featFlat, i * nf, nf)
        val normBox = TableRel.normBoxes(boxes)
        val boxFlat = FloatArray(n * 4)
        for (i in 0 until n) System.arraycopy(normBox[i], 0, boxFlat, i * 4, 4)
        val tensors = ArrayList<OnnxTensor>()
        try {
            val ft = OnnxTensor.createTensor(env, FloatBuffer.wrap(featFlat), longArrayOf(1, n.toLong(), nf.toLong())); tensors.add(ft)
            val bt = OnnxTensor.createTensor(env, FloatBuffer.wrap(boxFlat), longArrayOf(1, n.toLong(), 4)); tensors.add(bt)
            val feed = HashMap<String, OnnxTensor>()
            feed["feat"] = ft; feed["box"] = bt
            if (tsrNVocab > 0) {
                val wid = TableRel.wordIds(words.map { it.text }, tsrNVocab)
                val wt = OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(wid), longArrayOf(1, n.toLong())); tensors.add(wt)
                feed["wid"] = wt
            }
            rel.run(feed).use { res ->
                val pairT = res[0] as OnnxTensor
                val pairShape = pairT.info.shape // [1,3,n,n]
                val pair = FloatArray(3 * n * n); pairT.floatBuffer.get(pair)
                val tagT = res[1] as OnnxTensor
                var tags = FloatArray(n * 2); tagT.floatBuffer.get(tags)
                val refine = tsrRefine
                if (refine != null) {
                    val tfeat = TableRel.refineTextFeatures(words.map { it.text })
                    val tfeatFlat = FloatArray(n * 13)
                    for (i in 0 until n) System.arraycopy(tfeat[i], 0, tfeatFlat, i * 13, 13)
                    val rt = ArrayList<OnnxTensor>()
                    try {
                        val pt = OnnxTensor.createTensor(env, FloatBuffer.wrap(pair), longArrayOf(1, 3, n.toLong(), n.toLong())); rt.add(pt)
                        val tt = OnnxTensor.createTensor(env, FloatBuffer.wrap(tags), longArrayOf(1, n.toLong(), 2)); rt.add(tt)
                        val rbt = OnnxTensor.createTensor(env, FloatBuffer.wrap(boxFlat), longArrayOf(1, n.toLong(), 4)); rt.add(rbt)
                        val rft = OnnxTensor.createTensor(env, FloatBuffer.wrap(featFlat), longArrayOf(1, n.toLong(), nf.toLong())); rt.add(rft)
                        val tft = OnnxTensor.createTensor(env, FloatBuffer.wrap(tfeatFlat), longArrayOf(1, n.toLong(), 13)); rt.add(tft)
                        refine.run(mapOf("pair" to pt, "tag" to tt, "box" to rbt, "feat" to rft, "tfeat" to tft), setOf("tag_out")).use { rres ->
                            val ot = rres["tag_out"].get() as OnnxTensor
                            tags = FloatArray(n * 2); ot.floatBuffer.get(tags)
                        }
                    } finally { rt.forEach { it.close() } }
                }
                val struct = TableRel.decode(pair, tags, boxes, tsrSpan, words.map { it.text }) ?: return null
                return TableRel.tableHtml(struct, words)
            }
        } finally { tensors.forEach { it.close() } }
    }

    /** Native HTML overrides keyed by block min-index, for blocks the layout classes as Table. */
    private fun nativeTables(
        gray: GrayImage,
        cleanBoxes: List<FloatArray>,
        cleanRec: List<LineRec>,
        order: IntArray,
        cls: FloatArray,
        same: FloatArray,
        n: Int,
        numCls: Int,
        mirror: Boolean,
    ): Map<Int, String> {
        if (tsrRel == null || n < 2) return emptyMap()
        val tableId = OrderPost.BLOCK_CLASSES.indexOf("Table")
        if (tableId < 0) return emptyMap()
        val out = HashMap<Int, String>()
        for (blk in LayoutPost.splitBlocks(order, same, n)) {
            if (blk.size < 2) continue
            val sums = FloatArray(numCls)
            for (i in blk) for (c in 0 until numCls) sums[c] += cls[i * numCls + c]
            val clsId = sums.indices.maxByOrNull { sums[it] } ?: 0
            if (clsId != tableId) continue
            val lines = blk.map { i -> cleanBoxes[i] to cleanRec[i].tokens.map { TableRel.Tok(it.text, it.x) } }
            val html = runCatching { readTable(gray, lines, mirror) }.getOrNull() ?: continue
            out[blk.min()] = html
        }
        return out
    }

    override fun close() {
        det.close()
        rec.close()
        order?.close()
        orient?.close()
        script?.close()
        groups.values.forEach { (s, _) -> s.close() }
        mathReader?.close()
        recHw?.close()
        hwCls?.close()
        tsrRel?.close()
        tsrSplit?.close()
        tsrRefine?.close()
        opts.close()
    }

    companion object {
        private const val ADAPTIVE_MIN_H = 9.0f
        private const val ADAPTIVE_TARGET_H = 12.0f
        private const val ADAPTIVE_MAX_SIDE = 2048
        private const val SPLIT_GAP = 3.0f
        private const val CELL_GAP = 1.8f
        private const val GUTTER_GAP = 1.6f
        private const val GUTTER_EDGES = 3
        private const val ORIENT_MIN = 0.95f
        private const val VERTICAL = 4
        private const val MIN_CONF = 0.5f
        private const val ROUTE_SURE = 0.95f
        private const val DESKEW_MIN = 0.3f
        private const val MARKER_GAP = 2.5f
        private val LEADER_CHARS = setOf('.', '·', '…', '‥', '_', '-', '–', '—', '=')
        private val DASHES = setOf('-', '–', '—')
        private val BULLETS = setOf('•', '◦', '▪', '▫', '●', '○', '■', '□', '‣', '⁃', '∙', '*')
        private val ENUMERATOR = Regex("""(\d{1,3}|[A-Za-z])[.)]|\((\d{1,3}|[A-Za-z]|[ivxlcIVXLC]{1,5})\)""")
    }
}

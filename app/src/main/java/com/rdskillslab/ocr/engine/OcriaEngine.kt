package com.rdskillslab.ocr.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * OCRia-nano-1 page engine: det → router → per-script CTC recognizers (decoded in-graph),
 * with sideways retry, flip vote, Latin rescue, gutter splitting and faint-token recovery.
 * Kotlin port of LiteParse `ocr/ocria/mod.rs` (run_page / read / sample_conf).
 */
class OcriaEngine(
    modelDir: File,
    threads: Int = 4,
    private val longSide: Int = OcriaDetPost.DEFAULT_LONG_SIDE,
    private val mergeGap: Float = OcriaDetPost.DEFAULT_MERGE_GAP,
) : AutoCloseable {

    data class Line(
        val quad: Quad,
        val text: String,
        val conf: Float,
        val faint: Boolean,
        val group: Int,
        val words: List<OcriaWordBox>,
    )

    data class PageReads(
        val lines: List<Line>,
        val sideways: Boolean,
        val flip: Boolean,
        val domGroup: Int,
        val timingsMs: Map<String, Long>,
    )

    private class Rec(
        val sess: OrtSession,
        val chars: List<String>,
        val visualRtl: Boolean,
        val stride: Int,
    )

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val opts: OrtSession.SessionOptions = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads.coerceIn(1, 4))
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setCPUArenaAllocator(false)
    }

    private val det: OrtSession
    private val router: OrtSession
    private val thresh: Float
    private val recs: List<Rec?>
    private val adaptive = AdaptiveConfig()
    private val faintCfg = FaintConfig()

    init {
        fun need(name: String): File {
            val f = File(modelDir, name)
            require(f.isFile && f.length() > 0L) { "Missing OCRia model: ${f.absolutePath}" }
            return f
        }
        val json = Json { ignoreUnknownKeys = true }
        det = env.createSession(need("det.onnx").absolutePath, opts)
        router = env.createSession(need("router.onnx").absolutePath, opts)
        thresh = File(modelDir, "det.meta.json").takeIf { it.isFile }?.let {
            runCatching {
                json.parseToJsonElement(it.readText()).jsonObject["thresh"]!!.jsonPrimitive.float
            }.getOrNull()
        } ?: OcriaDetPost.DEFAULT_THRESH

        val loaded = ArrayList<Rec?>(4)
        for ((gi, name) in OcriaRouter.GROUPS.withIndex()) {
            val modelF = File(modelDir, "rec_$name.onnx")
            val charsetF = File(modelDir, "rec_$name.charset.json")
            if (gi != 0) {
                require(modelF.isFile && charsetF.isFile) { "Missing OCRia recognizer: rec_$name" }
            } else {
                require(modelF.isFile && charsetF.isFile) { "Missing OCRia recognizer: rec_latin" }
            }
            val sess = env.createSession(modelF.absolutePath, opts)
            val chars = json.parseToJsonElement(charsetF.readText()).jsonArray.map { it.jsonPrimitive.content }
            val metaF = File(modelDir, "rec_$name.meta.json")
            val visualRtl = metaF.takeIf { it.isFile }?.let {
                runCatching {
                    json.parseToJsonElement(it.readText()).jsonObject["visual_rtl"]!!.jsonPrimitive.boolean
                }.getOrNull()
            } ?: false
            // stride probe: input width / output timesteps (4 or 8)
            val probe = FloatArray(OcriaRecPreproc.REC_H * 64) { 1f }
            val stride = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(probe), longArrayOf(1, 1, OcriaRecPreproc.REC_H.toLong(), 64),
            ).use { t ->
                sess.run(mapOf("x" to t)).use { res ->
                    val shape = (res.get("ids").get() as OnnxTensor).info.shape
                    64 / max(1, shape[1].toInt())
                }
            }
            loaded.add(Rec(sess, chars, visualRtl, stride))
        }
        recs = loaded
    }

    private fun recFor(group: Int): Rec = recs[group] ?: recs[0]!!

    // ------------------------------------------------------------------ detection

    private fun runDet(img: RgbImage, side: Int): Triple<List<Quad>, DetPrepared, List<Quad>> {
        val prep = OcriaDetPost.prepDetectorInput(img, side)
        val (prob, pw, ph) = OnnxTensor.createTensor(
            env, FloatBuffer.wrap(prep.tensor),
            longArrayOf(1, 3, prep.h.toLong(), prep.w.toLong()),
        ).use { t ->
            det.run(mapOf("x" to t)).use { res ->
                val out = res.get("prob").get() as OnnxTensor
                val shape = out.info.shape
                val oh = shape[2].toInt()
                val ow = shape[3].toInt()
                val arr = FloatArray(oh * ow)
                out.floatBuffer.position(0)
                out.floatBuffer.get(arr)
                Triple(arr, ow, oh)
            }
        }
        val (boxes, faint) = OcriaDetPost.decodeProbMap(
            prob, pw, ph, prep, img.w, img.h,
            thresh = thresh, mergeGap = mergeGap, faint = faintCfg,
        )
        return Triple(boxes, prep, faint)
    }

    private fun detectWithFaint(img: RgbImage): Pair<List<Quad>, List<Quad>> {
        val (boxes, prep, faint) = runDet(img, longSide)
        val adapt = OcriaDetPost.adaptiveSide(adaptive, longSide, boxes, prep.scale, img.w, img.h)
            ?: return Pair(boxes, faint)
        val (side, smallH) = adapt
        val (fine, _, fineFaint) = runDet(img, side)
        val merged = OcriaDetPost.sortReading(
            OcriaDetPost.mergeScales(boxes, fine, OcriaDetPost.DISPLAY_RATIO * smallH),
        )
        val keptFaint = fineFaint.filter { f ->
            val c = OcriaDetPost.centre(f)
            merged.none { OcriaDetPost.inside(it, c) }
        }
        return Pair(merged, keptFaint)
    }

    private fun detect(img: RgbImage): List<Quad> = detectWithFaint(img).first

    // ------------------------------------------------------------------ recognition

    private fun recRead(rec: Rec, crops: List<RgbImage>): List<OcriaRead> {
        if (crops.isEmpty()) return emptyList()
        val lines = crops.map { OcriaRecPreproc.prepLine(it) }
        val order = lines.indices.sortedBy { lines[it].w }
        val out = MutableList(lines.size) { OcriaRead("", 0f) }
        for (batch in order.chunked(OcriaRecPreproc.REC_BATCH)) {
            val maxw = batch.maxOf { lines[it].w }
            val w = ((maxw + OcriaRecPreproc.BUCKET_W - 1) / OcriaRecPreproc.BUCKET_W) * OcriaRecPreproc.BUCKET_W
            val idx = batch.toIntArray()
            val x = OcriaRecPreproc.packRecBatch(lines, idx, w)
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(x),
                longArrayOf(idx.size.toLong(), 1, OcriaRecPreproc.REC_H.toLong(), w.toLong()),
            ).use { t ->
                rec.sess.run(mapOf("x" to t)).use { res ->
                    val idsT = res.get("ids").get() as OnnxTensor
                    val confT = res.get("conf").get() as OnnxTensor
                    val tAll = idsT.info.shape[1].toInt()
                    val ids = LongArray(idx.size * tAll)
                    idsT.longBuffer.position(0)
                    idsT.longBuffer.get(ids)
                    val conf = FloatArray(idx.size * tAll)
                    confT.floatBuffer.position(0)
                    confT.floatBuffer.get(conf)
                    for (j in idx.indices) {
                        val i = idx[j]
                        out[i] = OcriaRecPreproc.decodeCtcLine(
                            ids, conf, j * tAll, tAll, lines[i].w, rec.stride, rec.chars, rec.visualRtl,
                        )
                    }
                }
            }
        }
        return out
    }

    private class ReadsResult(
        val reads: List<OcriaRead>,
        val flip: Boolean,
        val dom: Int,
    )

    private fun routerProbs(crops: List<RgbImage>): Pair<List<FloatArray>, FloatArray> {
        val gs = ArrayList<FloatArray>(crops.size)
        val fs = FloatArray(crops.size)
        var off = 0
        for (part in crops.chunked(OcriaRecPreproc.ROUTER_BATCH)) {
            val x = FloatArray(part.size * OcriaRecPreproc.REC_H * OcriaRecPreproc.ROUTER_W)
            for ((j, c) in part.withIndex()) {
                OcriaRecPreproc.prepRouterCrop(c).copyInto(x, j * OcriaRecPreproc.REC_H * OcriaRecPreproc.ROUTER_W)
            }
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(x),
                longArrayOf(part.size.toLong(), 1, OcriaRecPreproc.REC_H.toLong(), OcriaRecPreproc.ROUTER_W.toLong()),
            ).use { t ->
                router.run(mapOf("x" to t)).use { res ->
                    val gT = res.get("group").get() as OnnxTensor
                    val fT = res.get("flip").get() as OnnxTensor
                    val g = FloatArray(part.size * 4)
                    gT.floatBuffer.position(0)
                    gT.floatBuffer.get(g)
                    val f = FloatArray(part.size * 2)
                    fT.floatBuffer.position(0)
                    fT.floatBuffer.get(f)
                    for (j in part.indices) {
                        gs.add(OcriaRouter.softmax(g, j * 4, 4))
                        fs[off + j] = OcriaRouter.softmax(f, j * 2, 2)[1]
                    }
                }
            }
            off += part.size
        }
        return Pair(gs, fs)
    }

    private fun meanConf(reads: List<OcriaRead>, idx: List<Int>): Double {
        if (idx.isEmpty()) return Double.NaN
        var s = 0.0
        for (i in idx) s += reads[i].conf.toDouble()
        return s / idx.size
    }

    private fun read(img: RgbImage, boxes: List<Quad>, flipHint: Boolean?): ReadsResult {
        var crops = boxes.map { OcriaRecPreproc.cropQuad(img, it) }
        val tRouter0 = System.nanoTime()
        val (gp, fp) = routerProbs(crops)
        val widths = IntArray(crops.size) { crops[it].w }
        val heights = IntArray(crops.size) { crops[it].h }
        val route = OcriaRouter.routeFromProbs(gp, fp, widths, heights)
        routerMs += (System.nanoTime() - tRouter0) / 1_000_000L
        val flip = flipHint ?: route.flip
        if (flip) crops = crops.map { it.rot90(2) }
        val n = crops.size
        val groups = route.groups.copyOf()
        val share = route.share
        val out = MutableList(n) { OcriaRead("", 0f) }
        fun subset(idx: List<Int>): List<RgbImage> = idx.map { crops[it] }

        val tRec0 = System.nanoTime()
        for (gi in 0 until 4) {
            val idx = (0 until n).filter { groups[it] == gi }
            if (idx.isEmpty()) continue
            val res = recRead(recFor(gi), subset(idx))
            for ((k, i) in idx.withIndex()) out[i] = res[k]
        }
        var dom = OcriaRouter.majority(groups)
        val keepConf = 0.75f
        // page-level rescue: a whole non-Latin page misrouted to Latin
        if (dom == 0) {
            val rescueConf = 0.75
            val rescueMargin = 0.15
            val rescueShare = 0.2
            val lat = (0 until n).filter { groups[it] == 0 }
            if (lat.isNotEmpty() && (1 until 4).any { share[it] >= rescueShare }) {
                val latConf = meanConf(out, lat)
                if (latConf < rescueConf) {
                    val sample = lat.take(40)
                    var best = -1
                    var bestConf = latConf + rescueMargin
                    for (gi in 1 until 4) {
                        if (share[gi] < rescueShare) continue
                        val res = recRead(recFor(gi), subset(sample))
                        val c = res.sumOf { it.conf.toDouble() } / max(1, res.size)
                        if (c >= bestConf) {
                            best = gi
                            bestConf = c
                        }
                    }
                    if (best >= 0) {
                        val res = recRead(recFor(best), subset(lat))
                        for ((k, i) in lat.withIndex()) {
                            if (!(out[i].conf >= keepConf && out[i].conf >= res[k].conf)) {
                                out[i] = res[k]
                                groups[i] = best
                            }
                        }
                        dom = best
                    }
                }
            }
            // per-line rescue when the page stays Latin
            if (dom == 0) {
                val lineMargin = 0.1f
                val lineShare = 0.15
                val lineConf = 0.8f
                for (gi in 1 until 4) {
                    if (share[gi] < lineShare) continue
                    val weak = (0 until n).filter { groups[it] == 0 }
                    if (weak.isEmpty()) break
                    val res = recRead(recFor(gi), subset(weak))
                    for ((k, i) in weak.withIndex()) {
                        val r = res[k]
                        if (r.conf >= out[i].conf + lineMargin &&
                            r.conf >= lineConf &&
                            OcriaRouter.scriptChars(gi, r.text) >= 3 &&
                            OcriaRouter.scriptChars(gi, r.text) > OcriaRouter.latinLetters(r.text)
                        ) {
                            out[i] = r
                            groups[i] = gi
                        }
                    }
                }
            }
        }
        // off-script lines re-read with the page's recognizer
        val odd = (0 until n).filter { groups[it] != dom }
        if (odd.isNotEmpty()) {
            val res = recRead(recFor(dom), subset(odd))
            for ((k, i) in odd.withIndex()) {
                val routedOk = out[i].conf >= keepConf &&
                    OcriaRouter.scriptChars(groups[i], out[i].text) >= 2 &&
                    OcriaRouter.scriptChars(groups[i], out[i].text) > OcriaRouter.latinLetters(out[i].text)
                val replace = !routedOk &&
                    (out[i].conf < res[k].conf + 0.1f || OcriaRouter.scriptChars(groups[i], out[i].text) < 3)
                if (replace) out[i] = res[k]
            }
        }
        recMs += (System.nanoTime() - tRec0) / 1_000_000L
        for (i in 0 until n) {
            out[i] = out[i].copy(text = OcriaRouter.cleanLatin(out[i].text))
        }
        return ReadsResult(out, flip, dom)
    }

    /** Length-weighted mean confidence over the widest 24 boxes, plus that sample's flip vote. */
    private fun sampleConf(img: RgbImage, boxes: List<Quad>): Pair<Float, Boolean> {
        fun width(q: Quad): Float {
            val e = OcriaDetPost.extent(q)
            return e[2] - e[0]
        }
        val sample = boxes.sortedByDescending { width(it) }.take(24)
        if (sample.isEmpty()) return Pair(0f, false)
        val r = read(img, sample, null)
        var num = 0f
        var den = 0f
        for (read in r.reads) {
            val nChars = max(1, read.text.trim().length).toFloat()
            num += read.conf * nChars
            den += nChars
        }
        return Pair(if (den > 0f) num / den else 0f, r.flip)
    }

    // ------------------------------------------------------------------ page pipeline

    private var routerMs = 0L
    private var recMs = 0L

    fun recognize(
        img: RgbImage,
        orient: Boolean = true,
        gutter: Boolean = true,
        junkFilter: Boolean = true,
    ): PageReads {
        routerMs = 0L
        recMs = 0L
        val img0 = img.toRgb()
        val tDet0 = System.nanoTime()
        var (boxes, faint) = detectWithFaint(img0)
        var sideways = false
        var flipHint: Boolean? = null
        var workImg = img0
        val tall = OcriaRouter.mostlyTall(boxes)
        if (orient && (OcriaRouter.looksSideways(boxes) || tall)) {
            val turned = img0.rot90(1)
            val tboxes = detect(turned)
            val longer = OcriaRouter.longLines(tboxes) > 2 * OcriaRouter.longLines(boxes) + 5
            val margin = if (longer) 0.05f else 0.1f
            if (longer || tall) {
                val (confT, flipT) = sampleConf(turned, tboxes)
                if (confT > sampleConf(img0, boxes).first + margin) {
                    workImg = turned
                    boxes = tboxes
                    faint = emptyList()
                    sideways = true
                    flipHint = flipT
                }
            }
        }
        if (gutter) boxes = OcriaRouter.splitGutters(workImg, boxes)
        val detMs = (System.nanoTime() - tDet0) / 1_000_000L

        val readsResult = if (boxes.isEmpty()) ReadsResult(emptyList(), false, 0) else read(workImg, boxes, flipHint)
        val reads = readsResult.reads.toMutableList()
        val flip = readsResult.flip
        val dom = readsResult.dom
        val allBoxes = boxes.toMutableList()
        val faintFlags = MutableList(boxes.size) { false }
        val groupsArr = MutableList(boxes.size) { dom }

        if (faint.isNotEmpty() && !flip) {
            val crops = faint.map { OcriaRecPreproc.cropQuad(workImg, it) }
            val res = recRead(recFor(dom), crops)
            for (i in faint.indices) {
                val text = OcriaRouter.cleanLatin(res[i].text)
                if (res[i].conf >= FAINT_CONF && OcriaRouter.isShortToken(text)) {
                    allBoxes.add(faint[i])
                    reads.add(res[i].copy(text = text))
                    faintFlags.add(true)
                    groupsArr.add(dom)
                }
            }
        }

        val out = ArrayList<Line>(allBoxes.size)
        for (k in allBoxes.indices) {
            val (text, conf) = reads[k]
            if (text.isBlank() || (junkFilter && OcriaRouter.isJunk(text, conf))) continue
            val pts = if (orient) {
                OcriaRouter.readingFrame(allBoxes[k], flip, sideways, img0.w)
            } else {
                allBoxes[k]
            }
            val upright = !flip && !sideways &&
                pts[1][0] > pts[0][0] &&
                kotlin.math.abs(pts[1][1] - pts[0][1]) < 0.2f * (pts[1][0] - pts[0][0])
            val words = if (upright) OcriaRecPreproc.wordBoxes(text, reads[k].wordSpans, pts) else emptyList()
            out.add(Line(pts, text, conf, faintFlags[k], groupsArr[k], words))
        }
        val timings = linkedMapOf(
            "det_ms" to detMs,
            "router_ms" to routerMs,
            "rec_ms" to recMs,
        )
        timings["total_ms"] = timings.values.sum()
        return PageReads(out, sideways, flip, dom, timings)
    }

    override fun close() {
        det.close()
        router.close()
        recs.forEach { it?.sess?.close() }
        opts.close()
    }

    companion object {
        private const val FAINT_CONF = 0.9f
    }
}

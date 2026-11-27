package com.rdskillslab.ocr.engine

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
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Mode dispatcher for the OCR app.
 *
 * - HYBRID: Indra orient.onnx (372 KB) + Kotlin deskew → OCRia-nano-1 detection / routing /
 *   recognition. Phase 1 emits simple reading-order Markdown (TableNet layout lands in Phase 2,
 *   math gating + Indra fallback in Phase 3).
 * - OCRIA_ONLY: no Indra weights at all; OCRia sideways-retry + router flip handle orientation,
 *   Kotlin deskew still applies.
 * - INDRA_FULL: the unchanged legacy Indra pipeline.
 */
class HybridOcrEngine(
    private val ocriaDir: File? = null,
    indraDir: File? = null,
    val mode: EngineMode = EngineMode.HYBRID,
    threads: Int = 4,
    enableMath: Boolean = true,
    keepFurniture: Boolean = false,
    enableLayout: Boolean = true,
    indraFallback: Boolean = false,
) : PageOcrEngine {

    private val indra: IndraOcrEngine? =
        if (mode == EngineMode.INDRA_FULL) {
            IndraOcrEngine(requireNotNull(indraDir) { "Indra model dir required" }, threads, enableMath, keepFurniture)
        } else {
            null
        }

    private val ocria: OcriaEngine? =
        if (mode != EngineMode.INDRA_FULL) {
            OcriaEngine(requireNotNull(ocriaDir) { "OCRia model dir required" }, threads)
        } else {
            null
        }

    private val orientOpts: OrtSession.SessionOptions?
    private val orientSess: OrtSession?
    private val keepFurnitureFlag: Boolean = keepFurniture
    private val enableLayoutFlag: Boolean = enableLayout
    private val tableNetInit: kotlin.Result<TableNet?> = runCatching {
        if (mode != EngineMode.INDRA_FULL && enableLayout && ocriaDir != null &&
            File(ocriaDir, "tablenet.onnx").let { it.isFile && it.length() > 0L }
        ) {
            TableNet(ocriaDir, threads)
        } else {
            null
        }
    }
    private val tableNet: TableNet? = tableNetInit.getOrNull()

    // Phase 3: Indra math reader for Formula-class blocks (Hybrid / OCRia modes).
    private val mathReader: MathReader? = runCatching {
        if (enableMath && mode != EngineMode.INDRA_FULL && indraDir != null) {
            MathReader.load(
                OrtEnvironment.getEnvironment(), indraDir,
                OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(threads.coerceIn(1, 4)); setInterOpNumThreads(1)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                },
            )
        } else null
    }.getOrNull()

    // Phase 3: optional Indra base recognizer fallback for low-confidence OCRia lines.
    private val indraFallbackEnabled: Boolean = indraFallback
    private val fallback: IndraRecFallback? = runCatching {
        if (indraFallback && mode != EngineMode.INDRA_FULL && indraDir != null) {
            IndraRecFallback.load(
                OrtEnvironment.getEnvironment(), indraDir,
                OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(threads.coerceIn(1, 4)); setInterOpNumThreads(1)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                },
            )
        } else null
    }.getOrNull()

    init {
        val orientFile = indraDir?.let { File(it, "orient.onnx") }
        if (mode == EngineMode.HYBRID && orientFile != null && orientFile.isFile && orientFile.length() > 0L) {
            orientOpts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            orientSess = OrtEnvironment.getEnvironment().createSession(orientFile.absolutePath, orientOpts)
        } else {
            orientOpts = null
            orientSess = null
        }
    }

    override suspend fun recognizeBitmap(
        bitmap: Bitmap,
        pageNumber: Int,
        turn: Boolean,
        onStage: ((String) -> Unit)?,
    ): OcrPageResult = withContext(Dispatchers.Default) {
        val legacy = indra
        if (legacy != null) {
            legacy.recognizeBitmap(bitmap, pageNumber, turn, onStage)
        } else {
            val gray = ImageOps.bitmapToGray(bitmap)
            val rgb = RgbImage.fromBitmap(bitmap)
            recognizePage(gray, rgb, pageNumber, turn, onStage, dpi = 200f)
        }
    }

    override suspend fun recognizePdfPages(
        context: Context,
        uri: Uri,
        pagesZeroBased: List<Int>,
        dpi: Float,
        turn: Boolean,
        onProgress: ((done: Int, total: Int, stage: String) -> Unit)?,
    ): List<OcrPageResult> = withContext(Dispatchers.Default) {
        val legacy = indra
        if (legacy != null) {
            return@withContext legacy.recognizePdfPages(context, uri, pagesZeroBased, dpi, turn, onProgress)
        }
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
                val res = try {
                    val gray = ImageOps.bitmapToGray(bmp)
                    val rgb = RgbImage.fromBitmap(bmp)
                    recognizePage(gray, rgb, pageIdx + 1, turn, { stage ->
                        onProgress?.invoke(idx, total, "Page ${pageIdx + 1}: $stage")
                    }, dpi = dpi)
                } finally {
                    bmp.recycle()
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

    private fun recognizePage(
        rawGray: GrayImage,
        rawRgb: RgbImage,
        pageNumber: Int,
        turn: Boolean,
        onStage: ((String) -> Unit)?,
        dpi: Float = 200f,
    ): OcrPageResult {
        val timings = LinkedHashMap<String, Long>()
        onStage?.invoke("Checking orientation & skew…")
        val tOrient0 = System.nanoTime()
        val small = preview(rawGray)
        var skew = Deskew.estimateSkew(small)
        val sess = orientSess
        val k = if (turn && sess != null) {
            val target = if (abs(skew) >= Deskew.DESKEW_MIN) ImageOps.rotateAngle(small, skew) else small
            OrientClassifier.classify(OrtEnvironment.getEnvironment(), sess, target)
        } else {
            0
        }
        val q = if (k == OrientClassifier.VERTICAL) 1 else ((4 - (k % 4)) % 4)
        var workGray = if (q != 0) ImageOps.rotate90CCW(rawGray, q) else rawGray
        var workRgb = if (q != 0) rawRgb.rot90(q) else rawRgb
        if (k == 1 || k == 3 || k == OrientClassifier.VERTICAL) {
            skew = Deskew.estimateSkew(ImageOps.rotate90CCW(small, q))
        }
        if (abs(skew) >= Deskew.DESKEW_MIN) {
            workGray = ImageOps.rotateAngle(workGray, skew)
            // color carries no extra signal for OCRia after an arbitrary-angle warp; use the
            // deskewed luminance replicated to RGB so detector input stays consistent
            workRgb = RgbImage.fromGrayImage(workGray).toRgb()
        } else {
            skew = 0f
        }
        timings["orient_ms"] = (System.nanoTime() - tOrient0) / 1_000_000L

        onStage?.invoke("Detecting & recognizing text…")
        val reads = ocria!!.recognize(workRgb, orient = true)
        timings.putAll(reads.timingsMs.filterKeys { it != "total_ms" })

        // Phase 3: optionally re-recognize low-confidence OCRia lines with the Indra base rec.
        val fb = fallback
        val lines = if (fb != null) {
            val tFb0 = System.nanoTime()
            val r = applyIndraFallback(reads.lines, workGray, fb)
            timings["fallback_ms"] = (System.nanoTime() - tFb0) / 1_000_000L
            r
        } else {
            reads.lines
        }

        val tOrder0 = System.nanoTime()
        val wf = workGray.width.toFloat()
        val hf = workGray.height.toFloat()
        val mapped = lines.map { line ->
            var pts = line.quad
            if (skew != 0f) pts = Deskew.unrotateQuad(pts, skew, wf, hf)
            if (q != 0) pts = rotateQuadBack(pts, q, workGray.width, workGray.height)
            Triple(line, pts, OcriaDetPost.extent(pts))
        }
        // simple reading order: row band of 8 px, then left edge (Phase 1; TableNet in Phase 2)
        val ordered = mapped.sortedWith(
            compareBy<Triple<OcriaEngine.Line, Quad, FloatArray>> {
                Math.rint(it.third[1].toDouble() / 8.0)
            }.thenBy { it.third[0] },
        )
        val ocrLines = ordered.map { (line, _, e) ->
            OcrLine(listOf(e[0], e[1], e[2], e[3]), line.text, line.conf)
        }
        val text = ocrLines.joinToString("\n") { it.text }
        timings["order_ms"] = (System.nanoTime() - tOrder0) / 1_000_000L

        var markdown = text
        var blocks: List<OcrBlock> = emptyList()
        var layoutInfo = ""
        val net = tableNet
        if (net != null && lines.isNotEmpty()) {
            onStage?.invoke("Analyzing layout & tables…")
            val tLayout0 = System.nanoTime()
            val layoutRes = runCatching {
                TableLayout.analyze(lines, workGray, dpi, net, keepFurnitureFlag,
                    mathRead = mathReader?.let { mr -> { boxes: List<FloatArray> -> mr.read(workGray, boxes) } })
            }
            timings["layout_ms"] = (System.nanoTime() - tLayout0) / 1_000_000L
            layoutInfo = layoutRes.fold(
                onSuccess = { layout ->
                    if (layout.markdown.isNotEmpty()) {
                        markdown = layout.markdown
                        blocks = layout.blocks.map { blk ->
                            blk.copy(bbox = mapRectBack(blk.bbox, skew, q, workGray.width, workGray.height, wf, hf))
                        }
                    }
                    layout.stats
                },
                onFailure = { e -> "layout error: ${e.javaClass.simpleName}: ${e.message}" },
            )
        } else if (mode != EngineMode.INDRA_FULL) {
            layoutInfo = if (net == null) {
                val err = tableNetInit.exceptionOrNull()
                if (err != null) "layout load error: ${err.javaClass.simpleName}: ${err.message}"
                else "layout off (enableLayout=$enableLayoutFlag, tablenet.onnx ${if (ocriaDir != null && File(ocriaDir, "tablenet.onnx").isFile) "present" else "missing"})"
            } else "layout: no lines"
        }
        timings["total_ms"] = timings.values.sum()

        return OcrPageResult(
            pageNumber = pageNumber,
            lines = ocrLines,
            markdown = markdown,
            text = text,
            blocks = blocks,
            rotationDeg = if (q == 0) 0 else 90 * ((4 - q) % 4),
            skewDeg = (skew * 100f).roundToInt() / 100f,
            vertical = false,
            timingsMs = timings,
            pageWidth = rawGray.width,
            pageHeight = rawGray.height,
            engineLabel = if (mode == EngineMode.HYBRID) "Hybrid · OCRia-nano" else "OCRia-nano",
            layoutInfo = layoutInfo,
        )
    }

    /** Undo `rotCount` CCW quarter turns applied to the frame the quad lives in. */
    private fun rotateQuadBack(q: Quad, rotCount: Int, w: Int, h: Int): Quad {
        var pts = q
        var cw = w
        var ch = h
        repeat((4 - (rotCount % 4)) % 4) {
            val widthBefore = cw
            pts = Array(4) { i -> floatArrayOf(pts[i][1], widthBefore - 1f - pts[i][0]) }
            val t = cw; cw = ch; ch = t
        }
        return pts
    }

    private fun mapRectBack(bbox: List<Float>, skew: Float, q: Int, w: Int, h: Int, wf: Float, hf: Float): List<Float> {
        if (bbox.size < 4) return bbox
        var pts: Quad = arrayOf(
            floatArrayOf(bbox[0], bbox[1]),
            floatArrayOf(bbox[2], bbox[1]),
            floatArrayOf(bbox[2], bbox[3]),
            floatArrayOf(bbox[0], bbox[3]),
        )
        if (skew != 0f) pts = Deskew.unrotateQuad(pts, skew, wf, hf)
        if (q != 0) pts = rotateQuadBack(pts, q, w, h)
        val e = OcriaDetPost.extent(pts)
        return listOf(e[0], e[1], e[2], e[3])
    }

    /** Re-recognize low-confidence OCRia lines with Indra; keep the better result. */
    private fun applyIndraFallback(
        lines: List<OcriaEngine.Line>,
        gray: GrayImage,
        fb: IndraRecFallback,
    ): List<OcriaEngine.Line> {
        val lowIdx = lines.indices.filter { lines[it].conf < FALLBACK_MIN && lines[it].text.isNotBlank() }
        if (lowIdx.isEmpty()) return lines
        val boxes = lowIdx.map { OcriaDetPost.extent(lines[it].quad) }
        val res = runCatching { fb.recognize(gray, boxes) }.getOrNull() ?: return lines
        val out = lines.toMutableList()
        for (k in lowIdx.indices) {
            val i = lowIdx[k]
            val (text, conf) = res.getOrElse(k) { "" to 0f }
            val old = lines[i]
            if (text.isNotBlank() && conf >= FALLBACK_ACCEPT && conf > old.conf) {
                out[i] = old.copy(text = text, conf = conf, words = emptyList())
            }
        }
        return out
    }

    override fun close() {
        ocria?.close()
        indra?.close()
        tableNet?.close()
        mathReader?.close()
        fallback?.close()
        orientSess?.close()
        orientOpts?.close()
    }
}

private const val FALLBACK_MIN = 0.6f
private const val FALLBACK_ACCEPT = 0.5f

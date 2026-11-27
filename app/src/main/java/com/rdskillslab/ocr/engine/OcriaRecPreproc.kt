package com.rdskillslab.ocr.engine

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.rint

data class OcriaRead(
    val text: String,
    val conf: Float,
    val wordSpans: List<Pair<Float, Float>> = emptyList(),
)

data class OcriaWordBox(
    val text: String,
    val bbox: FloatArray, // [x0, y0, x1, y1]
)

/**
 * Pure-JVM OCRia-nano-1 recognizer & router preprocessing + in-graph CTC consumption.
 * Mirrors LiteParse `ocr/ocria/rec.rs` and `ocr/ocria/page.rs` (`crop`).
 */
object OcriaRecPreproc {

    const val REC_H: Int = 32
    const val MIN_STRIDE: Int = 4
    const val MAX_W: Int = 1280
    const val BUCKET_W: Int = 128
    const val REC_BATCH: Int = 32
    const val ROUTER_W: Int = 512
    const val ROUTER_BATCH: Int = 64

    private fun dist(a: FloatArray, b: FloatArray): Float =
        hypot((a[0] - b[0]).toDouble(), (a[1] - b[1]).toDouble()).toFloat()

    /** Perspective-crop a (possibly rotated) quad with bicubic Catmull-Rom interpolation. */
    fun cropQuad(img: RgbImage, q: Quad): RgbImage {
        val w = max(2, max(dist(q[0], q[1]), dist(q[2], q[3])).toInt())
        val h = max(2, max(dist(q[0], q[3]), dist(q[1], q[2])).toInt())
        val dst = arrayOf(
            floatArrayOf(0f, 0f),
            floatArrayOf(w.toFloat(), 0f),
            floatArrayOf(w.toFloat(), h.toFloat()),
            floatArrayOf(0f, h.toFloat()),
        )
        val m = OcriaImageOps.perspectiveTransform(q, dst)
        val warped = OcriaImageOps.warpPerspectiveCubic(img, m, w, h)
        return if (h.toDouble() / w.toDouble() >= 1.5) warped.rot90(1) else warped
    }

    /** Grayscale line image at height 32, width scaled preserving aspect ratio. */
    fun prepLine(crop: RgbImage, minW: Int = MIN_STRIDE * 2, maxW: Int = MAX_W): RgbImage {
        val g = crop.toGray()
        val nw = rint(g.w.toDouble() * REC_H.toDouble() / max(1, g.h).toDouble())
            .toInt()
            .coerceIn(minW, maxW)
        return if (g.h > REC_H) {
            OcriaImageOps.resizeArea(g, nw, REC_H)
        } else {
            OcriaImageOps.resizeLinear(g, nw, REC_H)
        }
    }

    /** Packs a batch of prepped grayscale lines into [N, 1, 32, paddedW] with 1.0f white right-padding. */
    fun packRecBatch(lines: List<RgbImage>, indices: IntArray, paddedW: Int): FloatArray {
        val out = FloatArray(indices.size * REC_H * paddedW) { 1.0f }
        for (j in indices.indices) {
            val l = lines[indices[j]]
            val baseJ = j * REC_H * paddedW
            for (y in 0 until REC_H) {
                val srcRow = y * l.w
                val dstRow = baseJ + y * paddedW
                for (x in 0 until l.w) {
                    out[dstRow + x] = ((l.data[srcRow + x].toInt() and 0xFF) / 127.5 - 1.0).toFloat()
                }
            }
        }
        return out
    }

    /** Packs a single crop into [32 * 512] float tensor for router.onnx (short lines tiled x % w). */
    fun prepRouterCrop(crop: RgbImage): FloatArray {
        val g = prepLine(crop, minW = 8, maxW = Int.MAX_VALUE)
        val out = FloatArray(REC_H * ROUTER_W)
        for (y in 0 until REC_H) {
            val srcRow = y * g.w
            val dstRow = y * ROUTER_W
            for (x in 0 until ROUTER_W) {
                val v = g.data[srcRow + (x % g.w)].toInt() and 0xFF
                out[dstRow + x] = v / 127.5f - 1.0f
            }
        }
        return out
    }

    /**
     * Decodes in-graph CTC output (`ids` i64 [tAll], `conf` f32 [tAll]) for one line of unpadded width `lineW`.
     * Charset index is `chars[id - 1]` (id 0 is blank).
     */
    fun decodeCtcLine(
        ids: LongArray,
        conf: FloatArray,
        rowOffset: Int,
        tAll: Int,
        lineW: Int,
        stride: Int,
        chars: List<String>,
        visualRtl: Boolean,
    ): OcriaRead {
        val t = min(lineW / max(1, stride), tAll)
        val sb = StringBuilder()
        var confSum = 0.0
        var confCount = 0
        var prev = 0L
        val spans = ArrayList<Pair<Int, Int>>()
        var inWord = false
        for (k in 0 until t) {
            val c = ids[rowOffset + k]
            if (c != 0L && c != prev) {
                val idx = (c - 1L).toInt()
                if (idx in chars.indices) {
                    val s = chars[idx]
                    sb.append(s)
                    if (s.trim().isEmpty()) {
                        inWord = false
                    } else if (inWord) {
                        val lastIdx = spans.size - 1
                        spans[lastIdx] = Pair(spans[lastIdx].first, k)
                    } else {
                        spans.add(Pair(k, k))
                        inWord = true
                    }
                }
                confSum += conf[rowOffset + k].toDouble()
                confCount++
            }
            prev = c
        }
        var text = sb.toString()
        val wordSpans: List<Pair<Float, Float>> = if (visualRtl && text.any { OcriaBidi.isRtlChar(it) }) {
            text = OcriaBidi.visualToLogical(text)
            emptyList()
        } else {
            val wl = max(1, lineW).toFloat()
            val px = stride.toFloat()
            spans.map { (a, b) ->
                val x0 = max(0f, a * px - px) / wl
                val x1 = min(wl, (b + 1) * px + px) / wl
                Pair(x0, x1)
            }
        }
        val meanConf = if (confCount == 0) 0f else (confSum / confCount).toFloat()
        return OcriaRead(text, meanConf, wordSpans)
    }

    fun wordBoxes(text: String, spans: List<Pair<Float, Float>>, pts: Quad): List<OcriaWordBox> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size < 2 || words.size != spans.size) return emptyList()
        fun at(a: FloatArray, b: FloatArray, f: Float) =
            floatArrayOf(a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f)
        return words.indices.map { i ->
            val (f0, f1) = spans[i]
            val q = arrayOf(
                at(pts[0], pts[1], f0),
                at(pts[0], pts[1], f1),
                at(pts[3], pts[2], f1),
                at(pts[3], pts[2], f0),
            )
            OcriaWordBox(words[i], OcriaDetPost.extent(q))
        }
    }
}

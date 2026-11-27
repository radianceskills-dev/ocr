package com.rdskillslab.ocr.engine

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.rint

/** Four corner points [TL, TR, BR, BL], each floatArrayOf(x, y). */
typealias Quad = Array<FloatArray>

data class FaintConfig(
    val thresh: Float = 0.1f,
    val max: Int = 24,
)

data class AdaptiveConfig(
    val minH: Float = 14f,
    val targetH: Float = 22f,
    val maxSide: Int = 3200,
    val quantile: Float = 0.25f,
    val minCover: Float = 0.003f,
)

data class DetPrepared(
    val tensor: FloatArray, // NCHW [1, 3, h, w] normalized to [-1, 1]
    val h: Int,
    val w: Int,
    val sx: Double,
    val sy: Double,
    val scale: Double,
)

/**
 * Pure-JVM OCRia-nano-1 detector preprocessing & postprocessing.
 * Mirrors LiteParse `ocr/ocria/det.rs`.
 */
object OcriaDetPost {

    const val SHRINK: Float = 0.3f
    const val DEFAULT_LONG_SIDE: Int = 1600
    const val DEFAULT_THRESH: Float = 0.55f
    const val DEFAULT_MIN_SCORE: Float = 0.6f
    const val DEFAULT_MERGE_GAP: Float = 0.6f
    const val ADAPTIVE_MIN_GAIN: Float = 1.15f
    const val ADAPTIVE_MIN_TEXT_H: Float = 6.0f
    const val DISPLAY_RATIO: Float = 3.0f

    fun prepDetectorInput(img: RgbImage, longSide: Int): DetPrepared {
        val rgb = img.toRgb()
        val bigH = rgb.h.toDouble()
        val bigW = rgb.w.toDouble()
        val s = min(longSide.toDouble() / max(bigH, bigW), 1.0)
        val h = max(32, rint(bigH * s / 32.0).toInt() * 32)
        val w = max(32, rint(bigW * s / 32.0).toInt() * 32)
        val sx = w.toDouble() / bigW
        val sy = h.toDouble() / bigH
        val small = OcriaImageOps.resizeArea(rgb, w, h)
        val hw = h * w
        val tensor = FloatArray(3 * hw)
        for (i in 0 until hw) {
            val si = i * 3
            tensor[i] = (small.data[si].toInt() and 0xFF) / 127.5f - 1.0f
            tensor[hw + i] = (small.data[si + 1].toInt() and 0xFF) / 127.5f - 1.0f
            tensor[2 * hw + i] = (small.data[si + 2].toInt() and 0xFF) / 127.5f - 1.0f
        }
        return DetPrepared(tensor, h, w, sx, sy, s)
    }

    /**
     * Decodes detector probability map [ph * pw] into ordered, optionally merged, reading-sorted quads,
     * plus optional faint candidate quads.
     */
    fun decodeProbMap(
        prob: FloatArray,
        pw: Int,
        ph: Int,
        prep: DetPrepared,
        imgW: Int,
        imgH: Int,
        thresh: Float = DEFAULT_THRESH,
        minScore: Float = DEFAULT_MIN_SCORE,
        mergeGap: Float = DEFAULT_MERGE_GAP,
        faint: FaintConfig? = FaintConfig(),
    ): Pair<List<Quad>, List<Quad>> {
        val stride = (prep.h / ph).toFloat()
        val mask = BooleanArray(prob.size) { prob[it] > thresh }
        val rawBoxes = ArrayList<Quad>()
        for (comp in OcriaImageOps.components4(mask, pw, ph)) {
            if (comp.pixels.size < 2) continue
            var sum = 0.0
            for (packed in comp.pixels) {
                val py = packed ushr 16
                val px = packed and 0xFFFF
                sum += prob[py * pw + px]
            }
            val mean = (sum / comp.pixels.size).toFloat()
            if (mean < minScore) continue

            val rows = comp.y1 - comp.y0 + 1
            val minXRow = IntArray(rows) { Int.MAX_VALUE }
            val maxXRow = IntArray(rows) { 0 }
            for (packed in comp.pixels) {
                val py = packed ushr 16
                val px = packed and 0xFFFF
                val ri = py - comp.y0
                if (px < minXRow[ri]) minXRow[ri] = px
                if (px > maxXRow[ri]) maxXRow[ri] = px
            }
            val pts = ArrayList<Pair<Float, Float>>(rows * 4)
            for (i in 0 until rows) {
                val x0 = minXRow[i]
                if (x0 == Int.MAX_VALUE) continue
                val x1 = maxXRow[i]
                val y = (comp.y0 + i).toFloat()
                pts.add(Pair(x0 * stride, y * stride))
                pts.add(Pair(x0 * stride, (y + 1f) * stride))
                pts.add(Pair((x1 + 1f) * stride, y * stride))
                pts.add(Pair((x1 + 1f) * stride, (y + 1f) * stride))
            }
            val r = OcriaImageOps.minAreaRect(pts)
            val rem = (((r.angleDeg + 90f) % 180f) + 180f) % 180f
            val wIsHorizontal = abs(rem - 90f) < 45f
            val kernelH = if (wIsHorizontal) r.h else r.w
            val lineH = kernelH / (1f - 2f * SHRINK)
            val d = SHRINK * lineH
            r.w += 2f * d
            r.h += 2f * d
            val quad = OcriaImageOps.boxPoints(r)
            for (p in quad) {
                p[0] = (p[0].toDouble() / prep.sx).toFloat().coerceIn(0f, imgW.toFloat())
                p[1] = (p[1].toDouble() / prep.sy).toFloat().coerceIn(0f, imgH.toFloat())
            }
            rawBoxes.add(orderQuad(quad))
        }
        var boxes: List<Quad> = if (mergeGap > 0f) mergeCollinear(rawBoxes, mergeGap) else rawBoxes
        boxes = sortReading(boxes)
        val faintQuads = if (faint != null) {
            faintBoxes(prob, mask, pw, ph, stride, prep.sx, prep.sy, boxes, faint, imgW, imgH)
        } else {
            emptyList()
        }
        return Pair(boxes, faintQuads)
    }

    fun faintBoxes(
        prob: FloatArray,
        mask: BooleanArray,
        pw: Int,
        ph: Int,
        stride: Float,
        sx: Double,
        sy: Double,
        boxes: List<Quad>,
        f: FaintConfig,
        imgW: Int,
        imgH: Int,
    ): List<Quad> {
        val pad = 0.35f
        val lines = boxes.map { extent(it) }
        val rows = ArrayList<FloatArray>()
        for (i in boxes.indices) {
            val q = boxes[i]
            val l = lines[i]
            if (abs(q[1][1] - q[0][1]) <= 0.1f * (l[2] - l[0])) {
                rows.add(l)
            }
        }
        if (rows.isEmpty()) return emptyList()

        val weak = BooleanArray(prob.size) { prob[it] > f.thresh }
        val cands = ArrayList<Pair<Float, Quad>>()
        for (comp in OcriaImageOps.components4(weak, pw, ph)) {
            var touches = false
            for (packed in comp.pixels) {
                val py = packed ushr 16
                val px = packed and 0xFFFF
                if (mask[py * pw + px]) {
                    touches = true
                    break
                }
            }
            if (touches) continue

            val x0 = ((comp.x0 * stride).toDouble() / sx).toFloat()
            val y0 = ((comp.y0 * stride).toDouble() / sy).toFloat()
            val x1 = (((comp.x1 + 1) * stride).toDouble() / sx).toFloat()
            val y1 = (((comp.y1 + 1) * stride).toDouble() / sy).toFloat()
            val cy = (y0 + y1) * 0.5f

            var bestRow: FloatArray? = null
            var bestDist = Float.POSITIVE_INFINITY
            for (r in rows) {
                val h = r[3] - r[1]
                if (cy >= r[1] + 0.25f * h && cy <= r[3] - 0.25f * h) {
                    val dist = abs(r[1] + r[3] - 2f * cy)
                    if (dist < bestDist) {
                        bestDist = dist
                        bestRow = r
                    }
                }
            }
            if (bestRow == null) continue
            val ry0 = bestRow[1]
            val ry1 = bestRow[3]
            val h = ry1 - ry0
            if (y1 - y0 > 0.8f * h || x1 - x0 > 1.5f * h) continue

            val bx0 = max(0f, x0 - pad * h)
            val bx1 = min(imgW.toFloat(), x1 + pad * h)
            val by0 = max(0f, ry0)
            val by1 = min(imgH.toFloat(), ry1)
            val area = (bx1 - bx0) * (by1 - by0)
            var covered = false
            for (l in lines) {
                val ix = max(0f, min(bx1, l[2]) - max(bx0, l[0]))
                val iy = max(0f, min(by1, l[3]) - max(by0, l[1]))
                if (ix * iy > 0.2f * area) {
                    covered = true
                    break
                }
            }
            if (covered) continue

            var peak = 0f
            for (packed in comp.pixels) {
                val py = packed ushr 16
                val px = packed and 0xFFFF
                val p = prob[py * pw + px]
                if (p > peak) peak = p
            }
            cands.add(
                Pair(
                    peak,
                    arrayOf(
                        floatArrayOf(bx0, by0),
                        floatArrayOf(bx1, by0),
                        floatArrayOf(bx1, by1),
                        floatArrayOf(bx0, by1),
                    ),
                ),
            )
        }
        cands.sortByDescending { it.first }
        return cands.take(f.max).map { it.second }
    }

    /** Computes adaptive second-pass long side and small-print height in image pixels, or null. */
    fun adaptiveSide(
        cfg: AdaptiveConfig,
        longSide: Int,
        boxes: List<Quad>,
        scale: Double,
        imgW: Int,
        imgH: Int,
    ): Pair<Int, Float>? {
        if (boxes.size < 8) return null
        val hs = ArrayList<Pair<Float, Float>>()
        for (q in boxes) {
            val hq = quadH(q) * scale.toFloat()
            if (hq >= ADAPTIVE_MIN_TEXT_H) {
                val len = hypot((q[1][0] - q[0][0]).toDouble(), (q[1][1] - q[0][1]).toDouble()).toFloat()
                hs.add(Pair(hq, len))
            }
        }
        if (hs.isEmpty()) return null
        hs.sortBy { it.first }
        val total = hs.sumOf { it.second.toDouble() }.toFloat()
        var acc = 0f
        var h = hs.last().first
        val targetAcc = cfg.quantile.coerceIn(0f, 1f) * total
        for ((hk, len) in hs) {
            acc += len
            if (acc >= targetAcc) {
                h = hk
                break
            }
        }
        if (h >= cfg.minH) return null

        var coverArea = 0f
        for (q in boxes) {
            val hq = quadH(q) * scale.toFloat()
            if (hq >= ADAPTIVE_MIN_TEXT_H && hq < cfg.minH) {
                val e = extent(q)
                coverArea += (e[2] - e[0]) * (e[3] - e[1])
            }
        }
        val cover = coverArea / max(1, imgW * imgH).toFloat()
        if (cover < cfg.minCover) return null

        val rawSide = min((longSide * cfg.targetH / h).toInt(), cfg.maxSide) / 32 * 32
        val side = min(rawSide, max(imgW, imgH))
        return if (side >= longSide * ADAPTIVE_MIN_GAIN) {
            Pair(side, h / scale.toFloat())
        } else {
            null
        }
    }

    fun mergeScales(coarse: List<Quad>, fine: List<Quad>, displayH: Float): List<Quad> {
        val sameLineH = 0.6f
        val missed = 0.2f
        val blob = 0.4f
        val whole = 0.8f
        val dropFine = BooleanArray(fine.size)
        val kept = ArrayList<Quad>()
        for (b in coarse) {
            if (quadH(b) < displayH) continue
            val be = extent(b)
            val area = max(1f, (be[2] - be[0]) * (be[3] - be[1]))
            var covered = 0f
            for (f in fine) {
                val fe = extent(f)
                covered += max(0f, min(fe[2], be[2]) - max(fe[0], be[0])) *
                    max(0f, min(fe[3], be[3]) - max(fe[1], be[1]))
            }
            if (covered < missed * area) {
                kept.add(b)
                continue
            }
            val pieces = ArrayList<Int>()
            var lowerArea = 0f
            val bh = quadH(b)
            for (i in fine.indices) {
                if (dropFine[i]) continue
                if (!inside(b, centre(fine[i]))) continue
                if (quadH(fine[i]) >= sameLineH * bh) {
                    pieces.add(i)
                } else {
                    val fe = extent(fine[i])
                    lowerArea += (fe[2] - fe[0]) * (fe[3] - fe[1])
                }
            }
            if (pieces.isEmpty() || lowerArea >= blob * area) continue
            var maxSpan = 0f
            for (i in pieces) {
                val fe = extent(fine[i])
                val sp = fe[2] - fe[0]
                if (sp > maxSpan) maxSpan = sp
            }
            if (pieces.size >= 2 || maxSpan < whole * (be[2] - be[0])) {
                kept.add(b)
                for (i in pieces) dropFine[i] = true
            }
        }
        for (i in fine.indices) {
            if (!dropFine[i]) kept.add(fine[i])
        }
        return kept
    }

    fun sortReading(boxes: List<Quad>): List<Quad> =
        boxes.sortedWith(
            compareBy<Quad> { rint(minY(it).toDouble() / 8.0) }.thenBy { minX(it) },
        )

    fun quadH(q: Quad): Float =
        hypot((q[3][0] - q[0][0]).toDouble(), (q[3][1] - q[0][1]).toDouble()).toFloat()

    fun centre(q: Quad): FloatArray = floatArrayOf(
        (q[0][0] + q[1][0] + q[2][0] + q[3][0]) * 0.25f,
        (q[0][1] + q[1][1] + q[2][1] + q[3][1]) * 0.25f,
    )

    /** Returns floatArrayOf(x0, y0, x1, y1). */
    fun extent(q: Quad): FloatArray {
        var x0 = Float.POSITIVE_INFINITY
        var y0 = Float.POSITIVE_INFINITY
        var x1 = Float.NEGATIVE_INFINITY
        var y1 = Float.NEGATIVE_INFINITY
        for (p in q) {
            if (p[0] < x0) x0 = p[0]
            if (p[1] < y0) y0 = p[1]
            if (p[0] > x1) x1 = p[0]
            if (p[1] > y1) y1 = p[1]
        }
        return floatArrayOf(x0, y0, x1, y1)
    }

    fun inside(q: Quad, p: FloatArray): Boolean {
        val e = extent(q)
        return p[0] >= e[0] && p[0] <= e[2] && p[1] >= e[1] && p[1] <= e[3]
    }

    private fun minY(q: Quad): Float = min(min(q[0][1], q[1][1]), min(q[2][1], q[3][1]))
    private fun minX(q: Quad): Float = min(min(q[0][0], q[1][0]), min(q[2][0], q[3][0]))

    private fun norm(dx: Float, dy: Float): Float = hypot(dx.toDouble(), dy.toDouble()).toFloat()

    fun orderQuad(q: Quad): Quad {
        val cx = (q[0][0] + q[1][0] + q[2][0] + q[3][0]) * 0.25f
        val cy = (q[0][1] + q[1][1] + q[2][1] + q[3][1]) * 0.25f
        val e1x = q[1][0] - q[0][0]
        val e1y = q[1][1] - q[0][1]
        val e2x = q[2][0] - q[1][0]
        val e2y = q[2][1] - q[1][1]
        var ux: Float
        var uy: Float
        if (norm(e1x, e1y) >= norm(e2x, e2y)) {
            ux = e1x; uy = e1y
        } else {
            ux = e2x; uy = e2y
        }
        val n = norm(ux, uy) + 1e-6f
        ux /= n; uy /= n
        if (ux < 0f) {
            ux = -ux; uy = -uy
        }
        val vx = -uy
        val vy = ux
        val a = FloatArray(4) { i -> (q[i][0] - cx) * ux + (q[i][1] - cy) * uy }
        val b = FloatArray(4) { i -> (q[i][0] - cx) * vx + (q[i][1] - cy) * vy }
        fun pick(fn: (Int) -> Float, pickMax: Boolean): Int {
            var best = 0
            for (i in 1 until 4) {
                if ((pickMax && fn(i) > fn(best)) || (!pickMax && fn(i) < fn(best))) best = i
            }
            return best
        }
        val tl = pick({ a[it] + b[it] }, false)
        val tr = pick({ a[it] - b[it] }, true)
        val br = pick({ a[it] + b[it] }, true)
        val bl = pick({ a[it] - b[it] }, false)
        return arrayOf(q[tl].copyOf(), q[tr].copyOf(), q[br].copyOf(), q[bl].copyOf())
    }

    fun mergeCollinear(boxes: List<Quad>, gap: Float): List<Quad> {
        val maxTilt = 0.35f
        val maxPerp = 0.35f
        val minHRatio = 0.6f
        val maxDangle = 0.07f
        val n = boxes.size
        if (n < 2) return boxes

        val c = Array(n) { centre(boxes[it]) }
        val ux = FloatArray(n)
        val uy = FloatArray(n)
        val len = FloatArray(n)
        val hgt = FloatArray(n)
        for (i in 0 until n) {
            val q = boxes[i]
            val dx = q[1][0] - q[0][0]
            val dy = q[1][1] - q[0][1]
            val l = max(1e-3f, norm(dx, dy))
            ux[i] = dx / l
            uy[i] = dy / l
            len[i] = l
            hgt[i] = max(1e-3f, norm(q[3][0] - q[0][0], q[3][1] - q[0][1]))
        }
        val vx = FloatArray(n) { -uy[it] }
        val vy = FloatArray(n) { ux[it] }
        val flat = BooleanArray(n) { abs(uy[it]) <= maxTilt && len[it] >= 0.5f * hgt[it] }
        val cosMin = 1f - maxDangle * maxDangle / 2f

        val right = IntArray(n) { -1 }
        val leftBestG = FloatArray(n) { Float.POSITIVE_INFINITY }
        val leftBestA = IntArray(n) { -1 }

        for (a in 0 until n) {
            var bestG = Float.POSITIVE_INFINITY
            var bestB = -1
            if (flat[a]) {
                for (b in 0 until n) {
                    if (a == b || !flat[b]) continue
                    val dx = c[b][0] - c[a][0]
                    val dy = c[b][1] - c[a][1]
                    val along = dx * ux[a] + dy * uy[a]
                    val perp = abs(dx * vx[a] + dy * vy[a])
                    val hm = (hgt[a] + hgt[b]) * 0.5f
                    val g = along - (len[a] + len[b]) * 0.5f
                    val ok = along > 0f &&
                        min(hgt[a], hgt[b]) / max(hgt[a], hgt[b]) >= minHRatio &&
                        abs(ux[a] * ux[b] + uy[a] * uy[b]) >= cosMin &&
                        perp <= maxPerp * hm &&
                        g <= gap * hm &&
                        g >= -0.5f * min(len[a], len[b])
                    if (ok) {
                        if (g < bestG) {
                            bestG = g
                            bestB = b
                        }
                        if (g < leftBestG[b]) {
                            leftBestG[b] = g
                            leftBestA[b] = a
                        }
                    }
                }
            }
            right[a] = bestB
        }

        val nxt = IntArray(n) { -1 }
        val hasPrev = BooleanArray(n)
        for (a in 0 until n) {
            val b = right[a]
            if (b >= 0 && leftBestA[b] == a) {
                nxt[a] = b
                hasPrev[b] = true
            }
        }

        val out = ArrayList<Quad>(n)
        val seen = BooleanArray(n)
        for (a in 0 until n) {
            if (hasPrev[a] || seen[a]) continue
            val chain = ArrayList<Int>()
            var cur = a
            while (cur >= 0 && !seen[cur]) {
                seen[cur] = true
                chain.add(cur)
                cur = nxt[cur]
            }
            if (chain.size == 1) {
                out.add(boxes[a])
                continue
            }
            var k = chain[0]
            for (idx in 1 until chain.size) {
                if (len[chain[idx]] > len[k]) k = chain[idx]
            }
            val pts = ArrayList<FloatArray>(chain.size * 4)
            for (idx in chain) {
                for (p in boxes[idx]) pts.add(p)
            }
            var cx = 0f
            var cy = 0f
            for (p in pts) {
                cx += p[0]; cy += p[1]
            }
            cx /= pts.size
            cy /= pts.size
            val uak = ux[k]; val uay = uy[k]
            val vak = vx[k]; val vay = vy[k]
            var a0 = Float.POSITIVE_INFINITY
            var a1 = Float.NEGATIVE_INFINITY
            var b0 = Float.POSITIVE_INFINITY
            var b1 = Float.NEGATIVE_INFINITY
            for (p in pts) {
                val dx = p[0] - cx
                val dy = p[1] - cy
                val pa = dx * uak + dy * uay
                val pb = dx * vak + dy * vay
                if (pa < a0) a0 = pa
                if (pa > a1) a1 = pa
                if (pb < b0) b0 = pb
                if (pb > b1) b1 = pb
            }
            fun at(s: Float, t: Float) = floatArrayOf(cx + uak * s + vak * t, cy + uay * s + vay * t)
            out.add(orderQuad(arrayOf(at(a0, b0), at(a1, b0), at(a1, b1), at(a0, b1))))
        }
        for (i in 0 until n) {
            if (!seen[i]) out.add(boxes[i])
        }
        return out
    }
}

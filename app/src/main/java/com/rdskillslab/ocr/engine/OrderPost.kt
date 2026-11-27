package com.rdskillslab.ocr.engine

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object OrderPost {
    const val N_GEOM = 10
    const val N_TEXT = 6
    const val N_FEATS = N_GEOM + N_TEXT
    private const val SENTENCE_END = ".!?:;。！？：；．"

    val BLOCK_CLASSES = listOf(
        "Text",
        "Section-Header",
        "Page-Header",
        "Page-Footer",
        "List-Group",
        "Table",
        "Caption",
        "Footnote",
        "Table-Of-Contents",
        "Form",
    )
    val GRID_LABELS = setOf("Table", "Form", "Table-Of-Contents")
    private val CLASS_ID = BLOCK_CLASSES.withIndex().associate { (i, c) -> c to i }

    fun displayLen(t: String): Int {
        var total = 0
        var i = 0
        while (i < t.length) {
            val cp = t.codePointAt(i)
            val ea = isEastAsianWide(cp)
            total += if (ea) 2 else 1
            i += Character.charCount(cp)
        }
        return total
    }

    private fun isEastAsianWide(cp: Int): Boolean {
        return (cp in 0x1100..0x115F) ||
            (cp in 0x2E80..0x303E) ||
            (cp in 0x3040..0xA4CF) ||
            (cp in 0xAC00..0xD7A3) ||
            (cp in 0xF900..0xFAFF) ||
            (cp in 0xFE10..0xFE6F) ||
            (cp in 0xFF00..0xFF60) ||
            (cp in 0xFFE0..0xFFE6) ||
            (cp in 0x20000..0x2FFFD) ||
            (cp in 0x30000..0x3FFFD)
    }

    /**
     * Line thumbnails for order.onnx v1.2.0 (`thumbs` input [N,1,th,tw]): each line box grown by
     * [ctx] line heights above/below, scaled to [th] rows keeping aspect (cut at [tw]), ink = 1.
     * Bilinear resize (meta `order_thumbs_interp = linear`). Port of pipeline.line_thumbs.
     */
    fun lineThumbs(
        gray: GrayImage,
        boxes: List<FloatArray>,
        th: Int,
        tw: Int,
        ctx: Float = 0.25f,
    ): FloatArray {
        val out = FloatArray(boxes.size * th * tw)
        val H = gray.height
        val W = gray.width
        for (i in boxes.indices) {
            val b = boxes[i]
            val h = max(2.0f, b[3] - b[1])
            val a = max(0, (b[1] - ctx * h).toInt())
            val z = min(H, (b[3] + ctx * h).toInt())
            val c = max(0, b[0].toInt())
            val d = min(W, b[2].toInt())
            if (z - a < 2 || d - c < 1) continue
            val cw = d - c
            val ch = z - a
            val cropPixels = ByteArray(cw * ch)
            for (y in 0 until ch) {
                System.arraycopy(gray.pixels, (a + y) * W + c, cropPixels, y * cw, cw)
            }
            val crop = GrayImage(cw, ch, cropPixels)
            val w = max(1, min(tw, (cw.toDouble() * th / ch).roundToInt()))
            val r = ImageOps.resize(crop, w, th, forceBilinear = true)
            val base = i * th * tw
            for (y in 0 until th) {
                for (x in 0 until w) {
                    out[base + y * tw + x] = (255 - (r.pixels[y * w + x].toInt() and 0xFF)) / 255.0f
                }
            }
        }
        return out
    }

    fun median(values: FloatArray): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sortedArray()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else 0.5f * (sorted[mid - 1] + sorted[mid])
    }

    fun lineFeatures(
        boxes: List<FloatArray>,
        pageW: Float,
        pageH: Float,
        texts: List<String>?,
    ): FloatArray {
        val n = boxes.size
        if (n == 0) return FloatArray(0)
        val hs = FloatArray(n) { max(boxes[it][3] - boxes[it][1], 1e-3f) }
        val medH = median(hs)
        val out = FloatArray(n * N_FEATS)
        for (i in 0 until n) {
            val b = boxes[i]
            val w = max(b[2] - b[0], 1e-3f)
            val h = hs[i]
            val off = i * N_FEATS
            out[off + 0] = b[0] / pageW
            out[off + 1] = b[1] / pageH
            out[off + 2] = b[2] / pageW
            out[off + 3] = b[3] / pageH
            out[off + 4] = (b[0] + b[2]) / (2f * pageW)
            out[off + 5] = (b[1] + b[3]) / (2f * pageH)
            out[off + 6] = w / pageW
            out[off + 7] = ln(h / medH)
            out[off + 8] = ln(w / h) / 4.0f
            out[off + 9] = medH / pageH * 20.0f

            val rawT = texts?.getOrNull(i)?.trim().orEmpty()
            if (rawT.isNotEmpty()) {
                out[off + 10] = ln(1.0 + displayLen(rawT)).toFloat() / 5.0f
                out[off + 11] = rawT.count { it.isDigit() }.toFloat() / rawT.length
                val prefix = rawT.take(3).trimEnd('.', ')')
                val bulletOrNum = rawT[0] in "•-–▪◦*·→" ||
                    (prefix.isNotEmpty() && prefix.all { it.isDigit() } && rawT.length > 3)
                out[off + 12] = if (bulletOrNum) 1.0f else 0.0f
                out[off + 13] = if (rawT.endsWith('-')) 1.0f else 0.0f
                out[off + 14] = if (rawT.last() in SENTENCE_END) 1.0f else 0.0f
                out[off + 15] = if (rawT[0].isUpperCase()) 1.0f else 0.0f
            }
        }
        return out
    }

    private fun negLogAddExpZeroNeg(a: Float): Double {
        // -log(1 + exp(-a))
        return if (a >= 0f) {
            -kotlin.math.ln(1.0 + exp(-a.toDouble()))
        } else {
            a.toDouble() - kotlin.math.ln(1.0 + exp(a.toDouble()))
        }
    }

    fun decodeOrder(a: FloatArray, n: Int, sweeps: Int = 4): IntArray {
        if (n <= 1) return IntArray(n) { it }
        val lp = DoubleArray(n * n) { negLogAddExpZeroNeg(a[it]) }
        val rowSum = DoubleArray(n)
        val colSum = DoubleArray(n)
        for (i in 0 until n) {
            var rs = 0.0
            for (j in 0 until n) {
                val v = lp[i * n + j]
                rs += v
                colSum[j] += v
            }
            rowSum[i] = rs
        }
        val order = (0 until n).sortedBy { -rowSum[it] + colSum[it] }.toMutableList()
        for (sweep in 0 until sweeps) {
            var improved = false
            val snapshot = order.toList()
            for (x in snapshot) {
                val curIdx = order.indexOf(x)
                val rest = order.filter { it != x }
                val m = rest.size
                val beforeCum = DoubleArray(m + 1)
                for (k in 0 until m) {
                    beforeCum[k + 1] = beforeCum[k] + lp[rest[k] * n + x]
                }
                val afterCum = DoubleArray(m + 1)
                for (k in m - 1 downTo 0) {
                    afterCum[k] = afterCum[k + 1] + lp[x * n + rest[k]]
                }
                var bestK = 0
                var bestGain = Double.NEGATIVE_INFINITY
                for (k in 0..m) {
                    val g = beforeCum[k] + afterCum[k]
                    if (g > bestGain) {
                        bestGain = g
                        bestK = k
                    }
                }
                val curGain = beforeCum[curIdx] + afterCum[curIdx]
                if (bestGain > curGain + 1e-6) {
                    order.removeAt(curIdx)
                    order.add(bestK, x)
                    improved = true
                }
            }
            if (!improved) break
        }
        return order.toIntArray()
    }

    fun orderTopDown(boxes: List<FloatArray>): IntArray {
        if (boxes.isEmpty()) return IntArray(0)
        val cy = FloatArray(boxes.size) { 0.5f * (boxes[it][1] + boxes[it][3]) }
        val h = median(FloatArray(boxes.size) { boxes[it][3] - boxes[it][1] })
        val step = max(h * 0.5f, 1e-3f)
        return boxes.indices.sortedWith(
            compareBy<Int>({ (cy[it] / step).roundToInt() }, { boxes[it][0] })
        ).toIntArray()
    }

    fun orderXycut(boxes: List<FloatArray>): IntArray {
        fun bestCut(ids: List<Int>, axis: Int): Triple<Float, Int, List<Int>> {
            val loIdx = if (axis == 1) 1 else 0
            val hiIdx = if (axis == 1) 3 else 2
            val o = ids.sortedBy { boxes[it][loIdx] }
            var end = boxes[o[0]][hiIdx]
            var bestGap = 0f
            var bestK = -1
            for (k in 1 until o.size) {
                val gap = boxes[o[k]][loIdx] - end
                if (gap > bestGap) {
                    bestGap = gap
                    bestK = k
                }
                end = max(end, boxes[o[k]][hiIdx])
            }
            return Triple(bestGap, bestK, o)
        }

        fun rec(ids: List<Int>): List<Int> {
            if (ids.size <= 1) return ids
            val (gy, ky, oy) = bestCut(ids, 1)
            val (gx, kx, ox) = bestCut(ids, 0)
            if (ky < 0 && kx < 0) {
                val sub = ids.map { boxes[it] }
                return orderTopDown(sub).map { ids[it] }
            }
            val (k, o) = if (gy >= gx) ky to oy else kx to ox
            return rec(o.subList(0, k)) + rec(o.subList(k, o.size))
        }
        return rec(boxes.indices.toList()).toIntArray()
    }

    fun xycutBlocks(boxes: List<FloatArray>, minGap: Float = 1.0f): List<IntArray> {
        if (boxes.isEmpty()) return emptyList()
        val h = median(FloatArray(boxes.size) { boxes[it][3] - boxes[it][1] })

        fun bestCut(ids: List<Int>, axis: Int): Triple<Float, Int, List<Int>> {
            val loIdx = if (axis == 1) 1 else 0
            val hiIdx = if (axis == 1) 3 else 2
            val o = ids.sortedBy { boxes[it][loIdx] }
            var end = boxes[o[0]][hiIdx]
            var bestGap = 0f
            var bestK = -1
            for (k in 1 until o.size) {
                val gap = boxes[o[k]][loIdx] - end
                if (gap > bestGap) {
                    bestGap = gap
                    bestK = k
                }
                end = max(end, boxes[o[k]][hiIdx])
            }
            return Triple(bestGap, bestK, o)
        }

        fun rec(ids: List<Int>): List<IntArray> {
            if (ids.size > 1) {
                val (gy, ky, oy) = bestCut(ids, 1)
                val (gx, kx, ox) = bestCut(ids, 0)
                val (gap, k, o) = if (gy >= gx) Triple(gy, ky, oy) else Triple(gx, kx, ox)
                if (k >= 0 && gap >= minGap * h) {
                    return rec(o.subList(0, k)) + rec(o.subList(k, o.size))
                }
            }
            val sub = ids.map { boxes[it] }
            val ordered = orderXycut(sub).map { ids[it] }.toIntArray()
            return listOf(ordered)
        }
        return rec(boxes.indices.toList())
    }

    fun cluster(logits: FloatArray, n: Int): List<IntArray> {
        if (n == 0) return emptyList()
        val s = Array(n) { r -> DoubleArray(n) { c -> if (r == c) 0.0 else logits[r * n + c].toDouble() } }
        val size = DoubleArray(n) { 1.0 }
        val alive = BooleanArray(n) { true }
        val members = Array(n) { mutableListOf(it) }
        val m = Array(n) { r ->
            DoubleArray(n) { c -> if (r == c) Double.NEGATIVE_INFINITY else s[r][c] }
        }
        val best = IntArray(n)
        val bestV = DoubleArray(n)
        for (i in 0 until n) {
            var bi = 0
            var bv = Double.NEGATIVE_INFINITY
            for (j in 0 until n) {
                if (m[i][j] > bv) { bv = m[i][j]; bi = j }
            }
            best[i] = bi
            bestV[i] = bv
        }
        for (step in 0 until n - 1) {
            var a = -1
            var av = Double.NEGATIVE_INFINITY
            for (i in 0 until n) {
                if (alive[i] && bestV[i] > av) { av = bestV[i]; a = i }
            }
            if (a < 0 || av <= 0.0) break
            var b = best[a]
            if (a > b) { val tmp = a; a = b; b = tmp }
            for (j in 0 until n) {
                s[a][j] += s[b][j]
                s[j][a] += s[j][b]
            }
            s[a][a] = 0.0
            size[a] += size[b]
            alive[b] = false
            members[a].addAll(members[b])

            var bestA = 0
            var bestAV = Double.NEGATIVE_INFINITY
            for (j in 0 until n) {
                if (!alive[j] || j == a) {
                    m[a][j] = Double.NEGATIVE_INFINITY
                    m[j][a] = Double.NEGATIVE_INFINITY
                } else {
                    val v = s[a][j] / (size[a] * size[j])
                    m[a][j] = v
                    m[j][a] = v
                    if (v > bestAV) { bestAV = v; bestA = j }
                }
                m[b][j] = Double.NEGATIVE_INFINITY
                m[j][b] = Double.NEGATIVE_INFINITY
            }
            bestV[b] = Double.NEGATIVE_INFINITY
            best[a] = bestA
            bestV[a] = bestAV

            for (j in 0 until n) {
                if (!alive[j] || j == a) continue
                if (best[j] == a || best[j] == b) {
                    var bj = 0
                    var bvj = Double.NEGATIVE_INFINITY
                    for (c in 0 until n) {
                        if (m[j][c] > bvj) { bvj = m[j][c]; bj = c }
                    }
                    best[j] = bj
                    bestV[j] = bvj
                } else if (m[a][j] > bestV[j]) {
                    best[j] = a
                    bestV[j] = m[a][j]
                }
            }
        }
        return (0 until n).filter { alive[it] }.map { members[it].sorted().toIntArray() }
    }

    fun decodeBlocksOrder(
        a: FloatArray,
        same: FloatArray,
        boxes: List<FloatArray>,
        cls: FloatArray?,
        n: Int,
        numClasses: Int,
    ): IntArray {
        if (n <= 1) return IntArray(n) { it }
        val blocks = cluster(same, n)
        val gridIds = GRID_LABELS.mapNotNull { CLASS_ID[it] }.toSet()
        val inner = blocks.map { b ->
            val bx = b.map { boxes[it] }
            val isGrid = if (cls != null) {
                val sums = FloatArray(numClasses)
                for (lineIdx in b) {
                    val off = lineIdx * numClasses
                    for (c in 0 until numClasses) sums[c] += cls[off + c]
                }
                val topCls = sums.indices.maxByOrNull { sums[it] } ?: 0
                topCls in gridIds
            } else false
            val local = if (isGrid) orderTopDown(bx) else orderXycut(bx)
            local.map { b[it] }.toIntArray()
        }
        val m = blocks.size
        val g = Array(m) { DoubleArray(n) }
        for (k in blocks.indices) {
            val w = 1.0 / blocks[k].size
            for (idx in blocks[k]) g[k][idx] = w
        }
        // Compute G * A * G^T
        val ga = Array(m) { DoubleArray(n) }
        for (k in 0 until m) {
            for (j in 0 until n) {
                var sum = 0.0
                for (i in 0 until n) {
                    if (g[k][i] != 0.0) sum += g[k][i] * a[i * n + j]
                }
                ga[k][j] = sum
            }
        }
        val ab = FloatArray(m * m)
        for (p in 0 until m) {
            for (q in p + 1 until m) {
                var sum = 0.0
                for (j in 0 until n) {
                    if (g[q][j] != 0.0) sum += ga[p][j] * g[q][j]
                }
                ab[p * m + q] = sum.toFloat()
                ab[q * m + p] = (-sum).toFloat()
            }
        }
        val blockOrder = decodeOrder(ab, m)
        val out = ArrayList<Int>(n)
        for (k in blockOrder) {
            for (lineIdx in inner[k]) out.add(lineIdx)
        }
        return out.toIntArray()
    }
}

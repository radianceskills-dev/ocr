package com.rdskillslab.ocr.engine

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.cos

/** Projection signals for one unit (approximated for OCR pages by row/column clustering). */
data class TProj(
    val featText: String? = null,
    val flow: Float = 0f,
    val lc: Float = 0f,
    val rc: Float = 0f,
    val cc: Float = 0f,
    val snap: Char = ' ',
    val block: Float = -1f,
    val leaf: Float = -1f,
)

/** A text unit for the table model. Boxes in page points, top-left origin. */
data class FUnit(
    val bx: FloatArray,
    val pbox: FloatArray,
    val text: String,
    val h: Float,
    val bold: Boolean? = null,
    val proj: TProj? = null,
)

/** Ruling lines in page points: horizontal [y, x0, x1], vertical [x, y0, y1]. */
class Rules(
    val h: MutableList<FloatArray> = ArrayList(),
    val v: MutableList<FloatArray> = ArrayList(),
)

/** Grey page for the image branch: longest side [IMG_SIDE], k = pixels per point. */
class TPageImage(val w: Int, val h: Int, val px: ByteArray, val k: Float) {
    fun canvas(): FloatArray {
        val side = TableFeatures.IMG_SIDE
        val out = FloatArray(side * side)
        for (y in 0 until min(h, side)) {
            for (x in 0 until min(w, side)) {
                out[y * side + x] = (255f - (px[y * w + x].toInt() and 0xFF)) / 255f
            }
        }
        return out
    }

    fun boxes(pboxes: List<FloatArray>): FloatArray {
        val side = TableFeatures.IMG_SIDE
        val f = k / side
        val out = FloatArray(pboxes.size * 4)
        for (i in pboxes.indices) {
            val b = pboxes[i]
            for (k4 in 0 until 4) out[i * 4 + k4] = (b[k4] * f).coerceIn(0f, 1f)
        }
        return out
    }

    fun valid(): FloatArray = floatArrayOf(w.toFloat() / TableFeatures.IMG_SIDE, h.toFloat() / TableFeatures.IMG_SIDE)
}

/**
 * TableNet unit features & ruling-line inputs.
 * Kotlin port of LiteParse `table_model/features.rs` (tn_core.unit_features / rules.py).
 * Feature layout [N, 68]: 21 geometry/text/style + 32 Fourier + 8 projection + 5 rule flags + 2 ids.
 */
object TableFeatures {

    const val N_FOURIER = 8
    const val FEAT_DIM = 21 + 4 * N_FOURIER + 8 + 5 + 2
    const val IMG_SIDE = 1024
    const val DARK = 170

    private fun medianF(v: FloatArray): Float {
        if (v.isEmpty()) return 0f
        val s = v.copyOf()
        s.sort()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2f
    }

    private fun isDigitChar(c: Char): Boolean =
        c in '0'..'9' || c == '²' || c == '³' || c == '¹' || c in '⁰'..'⁹' || c in '₀'..'₉'

    /** tn_core._NUM: optional leading symbols, digits body, optional tail. */
    fun isNumericText(t: String): Boolean {
        val cs = t.toCharArray()
        fun lead(c: Char) = Character.isWhitespace(c) || "([\$€£¥+-–−±<>≤≥~".contains(c)
        fun body(c: Char) = c in '0'..'9' || c == '.' || c == ','
        fun tail(c: Char) = "%)]*†‡§".contains(c) || (c in 'a'..'z') || (c in 'A'..'Z')
        var i = 0
        while (i < cs.size && lead(cs[i]) && !body(cs[i])) i++
        val start = i
        while (i < cs.size && body(cs[i])) i++
        if (i == start) return false
        while (i < cs.size) {
            if (!tail(cs[i])) return false
            i++
        }
        return true
    }

    /** [N, 4]: horizontal rule just above/below, vertical rule just left/right. */
    fun unitRuleFeatures(boxes: List<FloatArray>, rules: Rules, h: FloatArray): Array<FloatArray> {
        val out = Array(boxes.size) { FloatArray(4) }
        for (i in boxes.indices) {
            val b = boxes[i]
            val hh = max(h[i], 0.5f)
            for (r in rules.h) {
                if (min(b[2], r[2]) - max(b[0], r[1]) <= 0f) continue
                val above = b[1] - r[0]
                val below = r[0] - b[3]
                if (above >= -0.3f * hh && above < 1.5f * hh) out[i][0] = 1f
                if (below >= -0.3f * hh && below < 1.5f * hh) out[i][1] = 1f
            }
            for (r in rules.v) {
                if (min(b[3], r[2]) - max(b[1], r[1]) <= 0f) continue
                val left = b[0] - r[0]
                val right = r[0] - b[2]
                if (left >= -0.3f * hh && left < 2f * hh) out[i][2] = 1f
                if (right >= -0.3f * hh && right < 2f * hh) out[i][3] = 1f
            }
        }
        return out
    }

    /** [N, N, 2]: rules strictly between two units (spanning both), counts capped at 3, scaled. */
    fun pairRuleFeatures(boxes: List<FloatArray>, rules: Rules): FloatArray {
        val n = boxes.size
        val out = FloatArray(n * n * 2)
        val cap = 3f
        val cy = FloatArray(n) { (boxes[it][1] + boxes[it][3]) / 2f }
        val cx = FloatArray(n) { (boxes[it][0] + boxes[it][2]) / 2f }
        val hcov = Array(n) { i -> BooleanArray(rules.h.size) { r -> rules.h[r][1] <= boxes[i][2] && rules.h[r][2] >= boxes[i][0] } }
        val vcov = Array(n) { i -> BooleanArray(rules.v.size) { r -> rules.v[r][1] <= boxes[i][3] && rules.v[r][2] >= boxes[i][1] } }
        for (i in 0 until n) {
            for (j in 0 until n) {
                if (rules.h.isNotEmpty()) {
                    val lo = min(cy[i], cy[j]); val hi = max(cy[i], cy[j])
                    var c = 0
                    for (r in rules.h.indices) {
                        val y = rules.h[r][0]
                        if (y > lo && y < hi && hcov[i][r] && hcov[j][r]) c++
                    }
                    out[(i * n + j) * 2] = min(c.toFloat(), cap) / cap
                }
                if (rules.v.isNotEmpty()) {
                    val lo = min(cx[i], cx[j]); val hi = max(cx[i], cx[j])
                    var c = 0
                    for (r in rules.v.indices) {
                        val x = rules.v[r][0]
                        if (x > lo && x < hi && vcov[i][r] && vcov[j][r]) c++
                    }
                    out[(i * n + j) * 2 + 1] = min(c.toFloat(), cap) / cap
                }
            }
        }
        return out
    }

    /** [N, FEAT_DIM] row-major unit features. */
    fun unitFeatures(units: List<FUnit>, wh: Pair<Float, Float>, rules: Rules?): FloatArray {
        val (wPg, hPg) = wh
        val n = units.size
        val f = FloatArray(n * FEAT_DIM)
        if (n == 0) return f
        val b = units.map { it.bx }
        val h = FloatArray(n) { max(units[it].h, 0.5f) }
        val hm = medianF(h)
        val mid = FloatArray(n) { (b[it][1] + b[it][3]) / 2f }
        val ruleF = rules?.let {
            unitRuleFeatures(units.map { u -> u.pbox }, it, FloatArray(n) { i -> units[i].h })
        }
        for (i in 0 until n) {
            var nRow = 0f
            var gapL = 20f; var gapR = 20f
            var lmax = Float.NEGATIVE_INFINITY; var rmin = Float.POSITIVE_INFINITY
            var hasL = false; var hasR = false
            for (j in 0 until n) {
                val same = kotlin.math.abs(mid[j] - mid[i]) < 0.5f * max(h[j], h[i])
                if (!same) continue
                nRow += 1f
                if (j == i) continue
                if (b[j][2] <= b[i][0] + 0.5f * h[i]) {
                    hasL = true
                    lmax = max(lmax, b[j][2])
                }
                if (b[j][0] >= b[i][2] - 0.5f * h[i]) {
                    hasR = true
                    rmin = min(rmin, b[j][0])
                }
            }
            if (hasL) gapL = min(20f, (b[i][0] - lmax) / hm)
            if (hasR) gapR = min(20f, (rmin - b[i][2]) / hm)
            val cx = (b[i][0] + b[i][2]) / 2f / wPg
            val cy = (b[i][1] + b[i][3]) / 2f / hPg
            val t = units[i].proj?.featText ?: units[i].text
            val chars = t.toCharArray()
            val len = chars.size.toFloat()
            val nAlpha = chars.count { Character.isLetter(it) }.toFloat()
            val dig = chars.count { isDigitChar(it) } / max(1f, len)
            val alpha = nAlpha / max(1f, len)
            val upper = chars.count { Character.isUpperCase(it) } / max(1f, nAlpha)
            val words = t.trim().split(Regex("\\s+")).count { it.isNotEmpty() }.toFloat()
            val numeric = if (isNumericText(t)) 1f else 0f
            val tr = t.trimEnd()
            val endp = if (tr.endsWith(".") || tr.endsWith(":") || tr.endsWith(";") || tr.endsWith(",")) 1f else 0f
            val off = i * FEAT_DIM
            f[off] = cx
            f[off + 1] = cy
            f[off + 2] = (b[i][2] - b[i][0]) / wPg
            f[off + 3] = (b[i][3] - b[i][1]) / hPg
            f[off + 4] = b[i][0] / wPg
            f[off + 5] = b[i][2] / wPg
            f[off + 6] = b[i][1] / hPg
            f[off + 7] = b[i][3] / hPg
            f[off + 8] = h[i] / hm
            f[off + 9] = ln(1f + len) / 5f
            f[off + 10] = ln(1f + words) / 3f
            f[off + 11] = dig
            f[off + 12] = alpha
            f[off + 13] = upper
            f[off + 14] = numeric
            f[off + 15] = endp
            f[off + 16] = ln(1f + nRow) / 3f
            f[off + 17] = gapL / 20f
            f[off + 18] = gapR / 20f
            f[off + 19] = if (units[i].bold == true) 1f else 0f
            f[off + 20] = if (units[i].bold == null) 0f else 1f
            var k = 21
            for (q in 0 until N_FOURIER) {
                val fr = 2f.pow(q) * Math.PI.toFloat()
                f[off + k] = sin(fr * cx)
                f[off + k + 1] = cos(fr * cx)
                f[off + k + 2] = sin(fr * cy)
                f[off + k + 3] = cos(fr * cy)
                k += 4
            }
            val p = units[i].proj
            if (p != null) {
                f[off + k] = 1f
                f[off + k + 1] = p.flow
                f[off + k + 2] = ln(1f + p.lc) / 3f
                f[off + k + 3] = ln(1f + p.rc) / 3f
                f[off + k + 4] = ln(1f + p.cc) / 3f
                f[off + k + 5] = if (p.snap == 'L') 1f else 0f
                f[off + k + 6] = if (p.snap == 'R') 1f else 0f
                f[off + k + 7] = if (p.snap == 'C') 1f else 0f
            }
            k += 8
            if (ruleF != null) {
                for (q in 0 until 4) f[off + k + q] = ruleF[i][q]
                f[off + k + 4] = 1f
            }
            k += 5
            f[off + k] = p?.block ?: -1f
            f[off + k + 1] = p?.leaf ?: -1f
        }
        return f
    }

    /** Ruling lines from a grayscale render: dark runs >= 3% of the side, thickness <= 2.5 pt. */
    fun detectRules(gray: ByteArray, w: Int, h: Int, scale: Float): Rules {
        val lh = max(15, (w * 0.03f).toInt())
        val lv = max(15, (h * 0.03f).toInt())
        val hruns = Array(h) { ArrayList<IntArray>() }
        val vruns = Array(w) { ArrayList<IntArray>() }
        val open = IntArray(w) { -1 }
        for (y in 0 until h) {
            val rowOff = y * w
            var start = -1
            for (x in 0 until w) {
                val d = (gray[rowOff + x].toInt() and 0xFF) < DARK
                if (d) {
                    if (start == -1) start = x
                    if (open[x] == -1) open[x] = y
                } else {
                    if (start != -1) {
                        if (x - start >= lh) hruns[y].add(intArrayOf(start, x - 1))
                        start = -1
                    }
                    val o = open[x]
                    if (o != -1) {
                        if (y - o >= lv) vruns[x].add(intArrayOf(o, y - 1))
                        open[x] = -1
                    }
                }
            }
            if (start != -1 && w - start >= lh) hruns[y].add(intArrayOf(start, w - 1))
        }
        for (x in 0 until w) {
            val o = open[x]
            if (o != -1 && h - o >= lv) vruns[x].add(intArrayOf(o, h - 1))
        }
        val out = Rules()
        for (axis in 0..1) {
            val runs = if (axis == 0) hruns else vruns
            val ids = ArrayList<IntArray>()
            val first = IntArray(runs.size + 1)
            for (line in runs.indices) {
                first[line] = ids.size
                for (se in runs[line]) ids.add(intArrayOf(line, se[0], se[1]))
            }
            first[runs.size] = ids.size
            val parent = IntArray(ids.size) { it }
            fun root(k0: Int): Int {
                var k = k0
                while (parent[k] != k) {
                    parent[k] = parent[parent[k]]
                    k = parent[k]
                }
                return k
            }
            for (line in 1 until runs.size) {
                for (a in first[line - 1] until first[line]) {
                    for (bb in first[line] until first[line + 1]) {
                        val s0 = ids[a][1]; val e0 = ids[a][2]
                        val s1 = ids[bb][1]; val e1 = ids[bb][2]
                        if (s1 <= e0 + 1 && e1 + 1 >= s0) {
                            val ra = root(a); val rb = root(bb)
                            if (ra != rb) parent[ra] = rb
                        }
                    }
                }
            }
            val comp = Array(ids.size) { IntArray(4) { if (it == 0 || it == 2) Int.MAX_VALUE else 0 } }
            val seen = BooleanArray(ids.size)
            for (k in ids.indices) {
                val r = root(k)
                seen[r] = true
                val line = ids[k][0]; val s = ids[k][1]; val e = ids[k][2]
                val c = comp[r]
                c[0] = min(c[0], line); c[1] = max(c[1], line)
                c[2] = min(c[2], s); c[3] = max(c[3], e)
            }
            fun round1(v: Float) = (v * 10f).roundToInt() / 10f
            for (r in comp.indices) {
                if (!seen[r]) continue
                val (l0, l1, s, e) = comp[r].let { listOf(it[0], it[1], it[2], it[3]) }
                val thick = (l1 - l0 + 1).toFloat()
                if (thick > 2.5f * scale) continue
                val along = (e - s + 1).toFloat()
                val mid = (l0 + thick / 2f) / scale
                val a0 = s / scale
                val a1 = (s + along) / scale
                val arr = floatArrayOf(round1(mid), round1(a0), round1(a1))
                if (axis == 0) out.h.add(arr) else out.v.add(arr)
            }
        }
        return out
    }

    /** Area-average resample (separable box filter with fractional coverage). */
    fun resampleArea(g: ByteArray, w: Int, h: Int, tw: Int, th: Int): ByteArray {
        fun weights(nIn: Int, nOut: Int): Pair<IntArray, ArrayList<Pair<Int, Float>>> {
            val f = nIn.toFloat() / nOut
            val at = ArrayList<Int>(nOut + 1)
            val taps = ArrayList<Pair<Int, Float>>()
            at.add(0)
            for (o in 0 until nOut) {
                val a = o * f
                val b = (o + 1) * f
                var i = kotlin.math.floor(a).toInt()
                while (i < b && i < nIn) {
                    val cov = max(0f, min(b, i + 1f) - max(a, i.toFloat()))
                    if (cov > 0f) taps.add(Pair(i, cov / f))
                    i++
                }
                at.add(taps.size)
            }
            return Pair(at.toIntArray(), taps)
        }
        val (ax, wx) = weights(w, tw)
        val (ay, wy) = weights(h, th)
        val tmp = FloatArray(h * tw)
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until tw) {
                var s = 0f
                for (t in ax[x] until ax[x + 1]) {
                    val (i, c) = wx[t]
                    s += (g[rowOff + i].toInt() and 0xFF) * c
                }
                tmp[y * tw + x] = s
            }
        }
        val out = ByteArray(th * tw)
        val acc = FloatArray(tw)
        for (y in 0 until th) {
            acc.fill(0f)
            for (t in ay[y] until ay[y + 1]) {
                val (i, c) = wy[t]
                val srcOff = i * tw
                for (x in 0 until tw) acc[x] += tmp[srcOff + x] * c
            }
            for (x in 0 until tw) {
                out[y * tw + x] = acc[x].roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    /** Ruling lines + image-branch input from a grey render at `scale` pixels per point. */
    fun processRaster(gray: ByteArray, w: Int, h: Int, scale: Float, withRules: Boolean, withImg: Boolean): Pair<Rules?, TPageImage?> {
        if (w == 0 || h == 0) return Pair(if (withRules) Rules() else null, null)
        val img = if (withImg) {
            val s = IMG_SIDE.toFloat() / max(w, h)
            val tw = max(8, (w * s).roundToInt())
            val th = max(8, (h * s).roundToInt())
            TPageImage(tw, th, resampleArea(gray, w, h, tw, th), scale * s)
        } else null
        val rules = if (withRules) detectRules(gray, w, h, scale) else null
        return Pair(rules, img)
    }
}

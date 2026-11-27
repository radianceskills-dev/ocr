package com.rdskillslab.ocr.engine

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

data class RouterResult(
    val groups: IntArray,
    val flip: Boolean,
    val share: DoubleArray, // length 4: latin, cjk, rtl, world
)

/**
 * Pure-JVM OCRia-nano-1 script routing, orientation heuristics, column-gutter splitting,
 * homoglyph cleanup, and junk filtering.
 * Mirrors LiteParse `ocr/ocria/rec.rs` (`Router`) and `ocr/ocria/page.rs`.
 */
object OcriaRouter {

    val GROUPS = arrayOf("latin", "cjk", "rtl", "world")

    private const val OVERRIDE = 0.9f
    private const val MIN_ASPECT = 4.0
    private const val FLIP_MIN_LINES = 3
    private const val FLIP_VOTE = 0.7
    private const val OTHER_SHARE = 0.65
    private const val GUTTER_MIN = 0.4

    fun softmax(logits: FloatArray, offset: Int, len: Int): FloatArray {
        var m = Float.NEGATIVE_INFINITY
        for (i in 0 until len) {
            val v = logits[offset + i]
            if (v > m) m = v
        }
        val out = FloatArray(len)
        var s = 0f
        for (i in 0 until len) {
            val e = exp((logits[offset + i] - m).toDouble()).toFloat()
            out[i] = e
            s += e
        }
        if (s > 0f) {
            for (i in 0 until len) out[i] /= s
        }
        return out
    }

    fun argmax(v: DoubleArray): Int {
        var best = 0
        for (i in 1 until v.size) {
            if (v[i] > v[best]) best = i
        }
        return best
    }

    fun argmaxFloat(v: FloatArray): Int {
        var best = 0
        for (i in 1 until v.size) {
            if (v[i] > v[best]) best = i
        }
        return best
    }

    /**
     * Computes page-level routing from per-crop group probabilities [N][4] and flip probabilities [N].
     */
    fun routeFromProbs(
        groupProbs: List<FloatArray>,
        flipProbs: FloatArray,
        cropWidths: IntArray,
        cropHeights: IntArray,
    ): RouterResult {
        val n = groupProbs.size
        if (n == 0) return RouterResult(IntArray(0), false, DoubleArray(4))
        var wsum = 0.0
        val share = DoubleArray(4)
        for (i in 0 until n) {
            val wi = cropWidths[i].toDouble()
            wsum += wi
            val p = groupProbs[i]
            for (k in 0 until 4) share[k] += p[k].toDouble() * wi
        }
        if (wsum > 0.0) {
            for (k in 0 until 4) share[k] /= wsum
        }
        var dom = argmax(share)
        if (dom != 0 && share[dom] <= OTHER_SHARE) dom = 0

        val groups = IntArray(n) { i ->
            val p = groupProbs[i]
            val own = argmaxFloat(p)
            val pmax = p[own]
            if (own != dom && pmax > OVERRIDE && cropWidths[i].toDouble() >= MIN_ASPECT * cropHeights[i].toDouble()) {
                own
            } else {
                dom
            }
        }
        var vote = 0.0
        for (i in 0 until n) vote += flipProbs[i].toDouble() * cropWidths[i].toDouble()
        val flip = n >= FLIP_MIN_LINES && vote > FLIP_VOTE * wsum
        return RouterResult(groups, flip, share)
    }

    fun majority(groups: IntArray): Int {
        val counts = IntArray(4)
        for (g in groups) {
            if (g in 0..3) counts[g]++
        }
        var best = 0
        for (i in 1 until 4) {
            if (counts[i] > counts[best]) best = i
        }
        return best
    }

    fun longLines(boxes: List<Quad>): Int {
        var count = 0
        for (q in boxes) {
            val e = OcriaDetPost.extent(q)
            val dx = e[2] - e[0]
            val dy = e[3] - e[1]
            if (dx >= 30f && dx >= 3f * dy) count++
        }
        return count
    }

    fun looksSideways(boxes: List<Quad>): Boolean =
        boxes.size >= 15 && longLines(boxes).toDouble() < 0.25 * boxes.size.toDouble()

    fun mostlyTall(boxes: List<Quad>): Boolean {
        var tall = 0
        for (q in boxes) {
            val e = OcriaDetPost.extent(q)
            val w = e[2] - e[0]
            val h = e[3] - e[1]
            if (h > 1.5f * w) tall++
        }
        return boxes.size >= 4 && tall * 10 >= boxes.size * 4
    }

    fun readingFrame(q: Quad, flip: Boolean, sideways: Boolean, w0: Int): Quad {
        val p = if (flip) {
            arrayOf(q[2].copyOf(), q[3].copyOf(), q[0].copyOf(), q[1].copyOf())
        } else {
            arrayOf(q[0].copyOf(), q[1].copyOf(), q[2].copyOf(), q[3].copyOf())
        }
        if (sideways) {
            for (pt in p) {
                val nx = (w0.toDouble() - 1.0 - pt[1].toDouble()).toFloat()
                val ny = pt[0]
                pt[0] = nx
                pt[1] = ny
            }
        }
        return p
    }

    /** Cut near-horizontal boxes at blank vertical runs aligned with neighboring boxes. */
    fun splitGutters(img: RgbImage, boxes: List<Quad>): List<Quad> {
        if (boxes.size < 3) return boxes
        val gray = img.meanGray()
        val gw = gray.w
        val gh = gray.h
        fun px(x: Int, y: Int): Int = gray.data[y * gw + x].toInt() and 0xFF
        val ext = boxes.map { OcriaDetPost.extent(it) }
        val out = ArrayList<Quad>(boxes.size)

        for (i in boxes.indices) {
            val q = boxes[i]
            val e = ext[i]
            val x0 = e[0].toDouble(); val y0 = e[1].toDouble()
            val x1 = e[2].toDouble(); val y1 = e[3].toDouble()
            val h = y1 - y0
            val tilt = abs(q[1][1].toDouble() - q[0][1].toDouble())
            if (h < 6.0 || x1 - x0 < 4.0 * h || tilt > 0.25 * h) {
                out.add(q)
                continue
            }
            val ya = (y0 + 0.15 * h).toInt().coerceIn(0, gh)
            val yb = ceil(y1 - 0.15 * h).toInt().coerceIn(0, gh)
            val xa = max(0, x0.toInt())
            val xb = min(gw, ceil(x1).toInt())
            if (yb <= ya || xb <= xa) {
                out.add(q)
                continue
            }
            var lo = 255
            var hi = 0
            for (y in ya until yb) {
                for (x in xa until xb) {
                    val v = px(x, y)
                    if (v < lo) lo = v
                    if (v > hi) hi = v
                }
            }
            if (hi - lo < 60) {
                out.add(q)
                continue
            }
            val thr = OcriaImageOps.otsuRect(gray, xa, ya, xb, yb)
            val rule = ruleColumns(gray, xa, xb, y0, y1, thr)
            val idx = ArrayList<Int>()
            for (x in xa until xb) {
                if (rule.contains(x)) continue
                var inked = false
                for (y in ya until yb) {
                    if (px(x, y) < thr) {
                        inked = true
                        break
                    }
                }
                if (inked) idx.add(x - xa)
            }
            if (idx.size < 2) {
                out.add(q)
                continue
            }
            val cy = (y0 + y1) * 0.5
            val tol = 0.6 * h
            val cuts = ArrayList<Pair<Double, Double>>()
            for (g in 0 until idx.size - 1) {
                if ((idx[g + 1] - idx[g]).toDouble() <= GUTTER_MIN * h) continue
                val a = (xa + idx[g] + 1).toDouble()
                val b = (xa + idx[g + 1]).toDouble()
                var left = 0
                var right = 0
                for (j in ext.indices) {
                    if (j == i) continue
                    val ej = ext[j]
                    val eh = ej[3] - ej[1]
                    val ecy = (ej[1] + ej[3]) * 0.5
                    if (abs(ecy - cy) < 25.0 * h && 0.5 * h < eh && eh < 2.0 * h) {
                        if (abs(ej[0] - b) < tol) left++
                        if (abs(ej[2] - a) < tol) right++
                    }
                }
                if (left < 1 || right < 1 || left + right < 3 || a - x0 < 3.0 * h) continue

                val m = max(1, ((b - a) * 0.25).toInt()).toDouble()
                val sa = (a + m).toInt()
                val sb = (b - m).toInt()
                if (sb <= sa) continue

                var ok = 0
                var bad = 0
                for (j in ext.indices) {
                    if (j == i) continue
                    val ej = ext[j]
                    val eh = (ej[3] - ej[1]).toDouble()
                    val ecy = (ej[1] + ej[3]) * 0.5
                    if (abs(ecy - cy) > 4.0 * h || !(0.5 * h < eh && eh < 2.0 * h)) continue
                    if (ej[2] <= sa || ej[0] >= sb) {
                        ok++
                        continue
                    }
                    val ra = (ej[1] + 0.15 * eh).toInt().coerceIn(0, gh)
                    val rb = ceil(ej[3] - 0.15 * eh).toInt().coerceIn(0, gh)
                    val ca = sa.coerceIn(0, gw)
                    val cb = sb.coerceIn(0, gw)
                    var inked = false
                    outer@ for (y in ra until rb) {
                        for (x in ca until cb) {
                            if (!rule.contains(x) && px(x, y) < thr) {
                                inked = true
                                break@outer
                            }
                        }
                    }
                    if (inked) bad++ else ok++
                }
                if (ok >= 2 && (bad == 0 || (bad == 1 && ok >= 3))) {
                    cuts.add(Pair(a, b))
                }
            }
            if (cuts.isEmpty()) {
                out.add(q)
                continue
            }
            val pad = 0.15 * h
            val edges = ArrayList<Double>(cuts.size * 2 + 2)
            edges.add(x0)
            for ((a, b) in cuts) {
                edges.add(a + pad)
                edges.add(b - pad)
            }
            edges.add(x1)
            var idxE = 0
            while (idxE + 1 < edges.size) {
                val s = edges[idxE]
                val en = edges[idxE + 1]
                idxE += 2
                if (en - s > 0.5 * h) {
                    val sf = s.toFloat(); val ef = en.toFloat()
                    val yaf = y0.toFloat(); val ybf = y1.toFloat()
                    out.add(
                        arrayOf(
                            floatArrayOf(sf, yaf),
                            floatArrayOf(ef, yaf),
                            floatArrayOf(ef, ybf),
                            floatArrayOf(sf, ybf),
                        ),
                    )
                }
            }
        }
        return out
    }

    private fun ruleColumns(
        gray: RgbImage,
        xa: Int,
        xb: Int,
        y0: Double,
        y1: Double,
        thr: Int,
    ): HashSet<Int> {
        val gw = gray.w
        val gh = gray.h
        val h = y1 - y0
        val band = ceil(0.35 * h).toInt()
        val top = y0.toInt()
        val bot = ceil(y1).toInt()
        fun inkedShare(x: Int, ya0: Int, yb0: Int): Double {
            val ya = ya0.coerceIn(0, gh)
            val yb = yb0.coerceIn(0, gh)
            if (yb <= ya || x < 0 || x >= gw) return 0.0
            var c = 0
            for (y in ya until yb) {
                if ((gray.data[y * gw + x].toInt() and 0xFF) < thr) c++
            }
            return c.toDouble() / (yb - ya).toDouble()
        }
        val len = xb - xa
        val solid = BooleanArray(len) { k ->
            val x = xa + k
            inkedShare(x, top, bot) >= 0.9 &&
                inkedShare(x, top - band, top) >= 0.8 &&
                inkedShare(x, bot, bot + band) >= 0.8
        }
        val maxW = max(3, ceil(0.15 * h).toInt())
        val flank = max(3, ceil(0.25 * h).toInt())
        val pad = max(2, ceil(0.06 * h).toInt())
        fun blankSide(from: Int, to: Int): Boolean {
            var cnt = 0
            for (x in from until to) {
                if (inkedShare(x, top, bot) < 0.1) cnt++
            }
            return cnt * 2 >= (to - from)
        }
        val out = HashSet<Int>()
        var i = 0
        while (i < len) {
            if (!solid[i]) {
                i++; continue
            }
            val start = i
            while (i < len && solid[i]) i++
            val rs = xa + start
            val re = xa + i
            if (i - start <= maxW && blankSide(rs - flank, rs) && blankSide(re, re + flank)) {
                for (x in (rs - pad) until (re + pad)) out.add(x)
            }
        }
        return out
    }

    fun scriptChars(group: Int, text: String): Int {
        var count = 0
        for (c in text) {
            val u = c.code
            val hit = when (group) {
                0 -> (c in 'A'..'Z') || (c in 'a'..'z') || (u in 0x00C0..0x024F) || (u in 0x0370..0x04FF)
                1 -> (u in 0x3040..0x30FF) || (u in 0x3400..0x9FFF) || (u in 0xAC00..0xD7AF) || (u in 0xF900..0xFAFF)
                2 -> (u in 0x0590..0x08FF) || (u in 0xFB1D..0xFDFF) || (u in 0xFE70..0xFEFF)
                else -> (u in 0x0900..0x0DFF) || (u in 0x0E00..0x0EFF) || (u in 0x0F00..0x109F) ||
                    (u in 0x10A0..0x10FF) || (u in 0x0530..0x058F) || (u in 0x1200..0x139F) || (u in 0x1780..0x17FF)
            }
            if (hit) count++
        }
        return count
    }

    private const val HOMO_FROM = "аеорсухкіјѕԁԛԝАВЕКМНОРСТХІЈЅΑΒΕΖΗΙΚΜΝΟΡΤΥΧοαν"
    private const val HOMO_TO = "aeopcyxkijsdqwABEKMHOPCTXIJSABEZHIKMNOPTYXoav"
    private const val HOMO_EXTRA_FROM = "ՍսՕօոհցզաԼՏนทรอบ๐ບນຣ໐၀ဝ"
    private const val HOMO_EXTRA_TO = "UuOonhgqwLSunsououusooo"
    private const val CYR_FROM = "aceopxyiABCEHKMOPTXYIΑΒΓΕΗΚΜΟΠΡΤΧαο"
    private const val CYR_TO = "асеорхуіАВСЕНКМОРТХУІАВГЕНКМОПРТХао"

    private val DIGIT_ZEROS = intArrayOf(
        0x0660, 0x06F0, 0x0966, 0x09E6, 0x0A66, 0x0AE6, 0x0B66, 0x0BE6, 0x0C66,
        0x0CE6, 0x0D66, 0x0DE6, 0x0E50, 0x0ED0, 0x0F20, 0x1040, 0x1090, 0x17E0,
    )

    private val homoMap: Map<Char, Char> = buildMap {
        for (i in HOMO_FROM.indices) put(HOMO_FROM[i], HOMO_TO[i])
        for (i in HOMO_EXTRA_FROM.indices) put(HOMO_EXTRA_FROM[i], HOMO_EXTRA_TO[i])
    }

    private val cyrMap: Map<Char, Char> = buildMap {
        for (i in CYR_FROM.indices) put(CYR_FROM[i], CYR_TO[i])
    }

    private fun isLatinLetter(c: Char): Boolean =
        (c in 'A'..'Z') || (c in 'a'..'z') || (Character.isLetter(c) && c.code in 0x00C0..0x024F)

    fun latinLetters(text: String): Int = text.count { isLatinLetter(it) }

    private fun latinLookalike(c: Char, upper: Boolean): Char? =
        homoMap[c] ?: when (c) {
            'т' -> if (upper) 'T' else 't'
            'н' -> if (upper) 'H' else 'h'
            'м' -> if (upper) 'M' else 'm'
            'п', 'л' -> 'n'
            'г' -> 'r'
            else -> null
        }

    /** Clean homoglyph / foreign-digit noise in Latin lines (and vice versa for Cyrillic). */
    fun cleanLatin(text: String): String {
        val lat = latinLetters(text)
        val oth = text.count { Character.isLetter(it) && !isLatinLetter(it) }
        val latinLine = lat > 0 && lat >= 2 * oth
        val cyrLine = text.count { it.code in 0x0400..0x04FF } > lat

        val words = ArrayList<String>()
        var start = 0
        for (i in text.indices) {
            if (Character.isWhitespace(text[i])) {
                words.add(text.substring(start, i))
                start = i + 1
            }
        }
        words.add(text.substring(start))

        val out = StringBuilder(text.length)
        for ((k, word) in words.withIndex()) {
            if (k > 0) out.append(' ')
            val wl = latinLetters(word)
            val wo = word.count { Character.isLetter(it) && !isLatinLetter(it) }
            val upper = word.count { Character.isUpperCase(it) } > word.count { Character.isLowerCase(it) }
            val allLookalike = wo > 0 && word.all { c ->
                !Character.isLetter(c) || isLatinLetter(c) ||
                    (latinLookalike(c, upper) != null && c.code !in 0x0370..0x03FF)
            }
            val cg = word.count { it.code in 0x0370..0x04FF }
            val foldCg = cg > 0 && wl >= cg
            val fold = latinLine && wo > 0 && (wl >= wo || allLookalike)

            val cyr = word.count { it.code in 0x0400..0x04FF }
            val lookalikesOnly = word
                .filter { Character.isLetter(it) && it.code !in 0x0400..0x04FF }
                .all { it in cyrMap }
            val toCyr = (cyr >= 2 && cyr > wl + (cg - cyr)) || (cyr >= 1 && cyrLine && lookalikesOnly)

            for (ch in word) {
                val c = when {
                    toCyr -> cyrMap[ch] ?: ch
                    fold || (foldCg && ch.code in 0x0370..0x04FF) -> latinLookalike(ch, upper) ?: ch
                    else -> ch
                }
                val u = c.code
                var mappedDigit: Char? = null
                if (latinLine) {
                    for (z in DIGIT_ZEROS) {
                        if (u in z until (z + 10)) {
                            mappedDigit = ('0'.code + (u - z)).toChar()
                            break
                        }
                    }
                }
                out.append(mappedDigit ?: c)
            }
        }
        return out.toString()
    }

    fun isShortToken(text: String): Boolean {
        val t = text.trim()
        return t.isNotEmpty() &&
            t.length <= 6 &&
            t.none { Character.isWhitespace(it) } &&
            t.any { Character.isLetterOrDigit(it) }
    }

    fun isJunk(text: String, conf: Float): Boolean {
        val word = text.count { Character.isLetterOrDigit(it) }
        return word == 0 || (word <= 2 && conf < 0.8f)
    }
}

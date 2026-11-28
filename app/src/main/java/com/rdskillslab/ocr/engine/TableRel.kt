package com.rdskillslab.ocr.engine

import java.text.Normalizer
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Native Indra v1.2.0 table structure (port of `table_rel.py`). Pure JVM: word features,
 * separator-map features, sparse average-linkage clustering, span decoding and HTML rendering.
 * The ONNX calls (tsr_rel / tsr_split / tsr_refine) live in the engine runner.
 */
object TableRel {
    const val SAME_CELL = 0
    const val SAME_ROW = 1
    const val SAME_COL = 2
    const val TAG_HEAD = 0
    const val TAG_OUT = 1
    const val N_FEAT_BASE = 33
    const val N_SPLIT = 8

    const val SPLIT_TEXT_PX = 12.0f
    const val SPLIT_MAX_SIDE = 1024
    const val SPLIT_PAD_TO = 32
    const val SPLIT_STRIDE = 2

    class Tok(val text: String, val x: Float)
    class TWord(val box: FloatArray, val text: String, val line: Int, var pos: Int = 0, var n: Int = 1)
    data class SplitMaps(val prob: FloatArray, val vh: Int, val vw: Int, val s: Float, val ox: Float, val oy: Float)

    fun medianPublic(v: FloatArray): Float = median(v)

    data class Cell(val r0: Int, val r1: Int, val c0: Int, val c1: Int, val words: List<Int>)
    data class Struct(val cells: List<Cell>, val nHead: Int, val outside: List<Int>, val nRows: Int, val nCols: Int)

    private fun isSpace(t: String): Boolean = t.isEmpty() || t.all { it.isWhitespace() }

    /** Words from lines [(box, tokens)]; a word groups non-space tokens, box padded 0.35h. */
    fun wordsOf(lines: List<Pair<FloatArray, List<Tok>>>): List<TWord> {
        val out = ArrayList<TWord>()
        for ((li, line) in lines.withIndex()) {
            val box = line.first
            val h = max(1.0f, box[3] - box[1])
            val groups = ArrayList<MutableList<Tok>>()
            var cur = ArrayList<Tok>()
            for (tk in line.second) {
                if (isSpace(tk.text)) {
                    if (cur.isNotEmpty()) { groups.add(cur); cur = ArrayList() }
                } else cur.add(tk)
            }
            if (cur.isNotEmpty()) groups.add(cur)
            val ws = ArrayList<TWord>()
            for (w in groups) {
                val xs = w.map { it.x }
                val text = w.joinToString("") { it.text }.trim()
                if (text.isEmpty()) continue
                var x0 = max(box[0], xs.min() - 0.35f * h)
                var x1 = min(box[2], xs.max() + 0.35f * h)
                if (x1 <= x0) { x0 = xs.min() - 0.3f * h; x1 = xs.max() + 0.3f * h }
                ws.add(TWord(floatArrayOf(x0, box[1], x1, box[3]), text, li))
            }
            for ((k, w) in ws.withIndex()) { w.pos = k; w.n = ws.size }
            out.addAll(ws)
        }
        return out
    }

    private fun charClass(c: Char): BooleanArray {
        val digit = c.isDigit()
        val alpha = c.isLetter()
        val upper = c.isUpperCase()
        val type = Character.getType(c)
        val punct = type == Character.CONNECTOR_PUNCTUATION.toInt() || type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() || type == Character.END_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() || type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt()
        val symbol = type == Character.MATH_SYMBOL.toInt() || type == Character.CURRENCY_SYMBOL.toInt() ||
            type == Character.MODIFIER_SYMBOL.toInt() || type == Character.OTHER_SYMBOL.toInt()
        val wide = c.code > 0x2E7F
        return booleanArrayOf(digit, alpha, upper, punct, symbol, wide)
    }

    /** [N,6]: digit, alpha, upper, punctuation, symbol shares + any wide-script char. */
    fun textFeatures(texts: List<String>): Array<FloatArray> {
        val out = Array(texts.size) { FloatArray(6) }
        for ((i, t) in texts.withIndex()) {
            if (t.isEmpty()) continue
            var wide = false
            val counts = IntArray(5)
            for (c in t) {
                val cc = charClass(c)
                for (k in 0 until 5) if (cc[k]) counts[k]++
                if (cc[5]) wide = true
            }
            for (k in 0 until 5) out[i][k] = counts[k].toFloat() / t.length
            out[i][5] = if (wide) 1f else 0f
        }
        return out
    }

    private fun median(v: FloatArray): Float {
        if (v.isEmpty()) return 0f
        val s = v.sortedArray()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else 0.5f * (s[m - 1] + s[m])
    }

    /** Horizontal ink rule covering >=70% of [x0,x1) in rows [y0,y1): (left,right) page px or null. */
    private fun rule(ink: ByteArray, iw: Int, ih: Int, ox: Int, oy: Int, x0: Float, x1: Float, y0: Float, y1: Float): FloatArray? {
        val r0 = max(y0.toInt() - oy, 0)
        val r1 = min(ceil(y1.toDouble()).toInt() - oy, ih)
        val c0 = max(x0.toInt() - ox, 0)
        val c1 = min(ceil(x1.toDouble()).toInt() - ox, iw)
        if (r1 <= r0 || c1 - c0 < 2) return null
        var bestJ = -1; var bestCover = -1f
        for (r in r0 until r1) {
            var cnt = 0
            for (c in c0 until c1) if (ink[r * iw + c].toInt() != 0) cnt++
            val cover = cnt.toFloat() / (c1 - c0)
            if (cover > bestCover) { bestCover = cover; bestJ = r }
        }
        if (bestCover < 0.7f) return null
        val band = BooleanArray(iw)
        for (r in max(r0 + bestJ - 1, 0) until min(r0 + bestJ + 2, ih))
            for (c in 0 until iw) if (ink[r * iw + c].toInt() != 0) band[c] = true
        val mid = (c0 + c1) / 2
        if (!band[mid]) return null
        var a = 0
        for (c in mid - 1 downTo 0) if (!band[c]) { a = c + 1; break }
        var b = iw
        for (c in mid + 1 until iw) if (!band[c]) { b = c; break }
        return floatArrayOf((a + ox).toFloat(), (b + ox).toFloat())
    }

    /** [N,33] geometric/text/ink features (port of word_features base). */
    fun wordFeatures(words: List<TWord>, gray: GrayImage, bbox: FloatArray): Array<FloatArray> {
        val n = words.size
        val f = Array(n) { FloatArray(N_FEAT_BASE) }
        val tx0 = bbox[0]; val ty0 = bbox[1]; val tx1 = bbox[2]; val ty1 = bbox[3]
        val tw = max(tx1 - tx0, 1f); val th = max(ty1 - ty0, 1f)
        val hs = FloatArray(n) { max(words[it].box[3] - words[it].box[1], 1f) }
        val hm = max(median(hs), 1f)
        val x0 = FloatArray(n) { words[it].box[0] }
        val y0 = FloatArray(n) { words[it].box[1] }
        val x1 = FloatArray(n) { words[it].box[2] }
        val y1 = FloatArray(n) { words[it].box[3] }
        for (i in 0 until n) {
            val w = words[i]
            f[i][0] = (x0[i] - tx0) / tw
            f[i][1] = (y0[i] - ty0) / th
            f[i][2] = (x1[i] - tx0) / tw
            f[i][3] = (y1[i] - ty0) / th
            f[i][4] = (x1[i] - x0[i]) / tw
            f[i][5] = hs[i] / hm
            f[i][6] = ln(1f + (x1[i] - x0[i]) / hm) / 3f
            f[i][7] = ((x0[i] + x1[i]) / 2 - tx0) / tw
            f[i][8] = ((y0[i] + y1[i]) / 2 - ty0) / th
            val s = Normalizer.normalize(w.text, Normalizer.Form.NFKC).trim()
            f[i][15] = if (s.endsWith(":")) 1f else 0f
            f[i][16] = w.pos.toFloat() / max(w.n - 1, 1)
            f[i][17] = if (w.pos == 0) 1f else 0f
            f[i][18] = if (w.pos == w.n - 1) 1f else 0f
        }
        val tf = textFeatures(words.map { it.text })
        for (i in 0 until n) {
            for (k in 0 until 5) f[i][9 + k] = tf[i][k]
            f[i][25] = tf[i][5]
        }
        val byLine = HashMap<Int, MutableList<Int>>()
        for (i in 0 until n) byLine.getOrPut(words[i].line) { ArrayList() }.add(i)
        for (line in byLine.values) {
            for ((k, i) in line.withIndex()) {
                val h = hs[i]
                f[i][19] = if (k > 0) min((x0[i] - x1[line[k - 1]]) / h, 10f) / 10f else 1f
                f[i][20] = if (k + 1 < line.size) min((x0[line[k + 1]] - x1[i]) / h, 10f) / 10f else 1f
            }
        }
        // Ink strips + rules via integral image of the table region.
        val H = gray.height; val W = gray.width
        val m = hs.max()
        val ox = max((tx0 - m).toInt(), 0); val oy = max((ty0 - m).toInt(), 0)
        val ex = min(ceil((tx1 + m).toDouble()).toInt(), W); val ey = min(ceil((ty1 + m).toDouble()).toInt(), H)
        if (ex > ox && ey > oy) {
            val rw = ex - ox; val rh = ey - oy
            val ink = ByteArray(rw * rh)
            for (y in 0 until rh) for (x in 0 until rw) {
                val v = gray.pixels[(oy + y) * W + (ox + x)].toInt() and 0xFF
                ink[y * rw + x] = if (v < 128) 1 else 0
            }
            val ii = IntArray((rh + 1) * (rw + 1))
            for (y in 0 until rh) {
                var rowSum = 0
                for (x in 0 until rw) {
                    rowSum += ink[y * rw + x].toInt()
                    ii[(y + 1) * (rw + 1) + (x + 1)] = ii[y * (rw + 1) + (x + 1)] + rowSum
                }
            }
            fun strip(a0: FloatArray, b0: FloatArray, a1: FloatArray, b1: FloatArray, idx: Int) {
                for (i in 0 until n) {
                    val c0 = floor((a0[i] - ox).toDouble()).toInt().coerceIn(0, rw)
                    val r0 = floor((b0[i] - oy).toDouble()).toInt().coerceIn(0, rh)
                    val c1 = ceil((a1[i] - ox).toDouble()).toInt().coerceIn(0, rw)
                    val r1 = ceil((b1[i] - oy).toDouble()).toInt().coerceIn(0, rh)
                    val area = (c1 - c0) * (r1 - r0)
                    if (area > 0) {
                        val tot = ii[r1 * (rw + 1) + c1] - ii[r0 * (rw + 1) + c1] - ii[r1 * (rw + 1) + c0] + ii[r0 * (rw + 1) + c0]
                        f[i][idx] = tot.toFloat() / area
                    }
                }
            }
            val above0 = FloatArray(n) { y0[it] - 0.45f * hs[it] }
            val above1 = FloatArray(n) { y0[it] - 0.1f * hs[it] }
            val below0 = FloatArray(n) { y1[it] + 0.1f * hs[it] }
            val below1 = FloatArray(n) { y1[it] + 0.45f * hs[it] }
            val left0 = FloatArray(n) { x0[it] - 0.5f * hs[it] }
            val left1 = FloatArray(n) { x0[it] - 0.1f * hs[it] }
            val right0 = FloatArray(n) { x1[it] + 0.1f * hs[it] }
            val right1 = FloatArray(n) { x1[it] + 0.5f * hs[it] }
            strip(x0, above0, x1, above1, 21)
            strip(x0, below0, x1, below1, 22)
            strip(left0, y0, left1, y1, 23)
            strip(right0, y0, right1, y1, 24)
            for (i in 0 until n) f[i][32] = 1f
            for ((k, band) in listOf(
                floatArrayOf(0.05f, 0.8f) to true,   // below
                floatArrayOf(-0.8f, -0.05f) to false, // above
            ).withIndex()) {
                val below = band.second
                for (i in 0 until n) {
                    val lo = if (below) y1[i] + 0.05f * hs[i] else y0[i] - 0.8f * hs[i]
                    val hi = if (below) y1[i] + 0.8f * hs[i] else y0[i] - 0.05f * hs[i]
                    val r = rule(ink, rw, rh, ox, oy, x0[i], x1[i], lo, hi) ?: continue
                    f[i][26 + 3 * k] = 1f
                    f[i][27 + 3 * k] = min((x0[i] - r[0]) / tw, 1f)
                    f[i][28 + 3 * k] = min((r[1] - x1[i]) / tw, 1f)
                }
            }
        }
        return f
    }

    /** Per word: highest mean of P[h,w] over cols [lo,hi) on k rows spread over [a,b]. */
    private fun band(P: FloatArray, ph: Int, pw: Int, a: FloatArray, b: FloatArray, lo: FloatArray, hi: FloatArray, k: Int = 8): FloatArray {
        val n = a.size
        val cs = FloatArray(ph * (pw + 1))
        for (r in 0 until ph) {
            var acc = 0f
            for (c in 0 until pw) { acc += P[r * pw + c]; cs[r * (pw + 1) + c + 1] = acc }
        }
        val out = FloatArray(n)
        for (i in 0 until n) {
            val c0 = floor(lo[i].toDouble()).toInt().coerceIn(0, pw)
            var c1 = ceil(hi[i].toDouble()).toInt().coerceIn(0, pw)
            c1 = max(c1, min(c0 + 1, pw))
            if (c1 <= c0) continue
            var best = 0f
            for (j in 0 until k) {
                val t = (j + 0.5f) / k
                val r = floor((a[i] + (b[i] - a[i]) * t).toDouble()).toInt()
                if (r < 0 || r >= ph) continue
                val v = (cs[r * (pw + 1) + c1] - cs[r * (pw + 1) + c0]) / max(c1 - c0, 1)
                if (v > best) best = v
            }
            out[i] = best
        }
        return out
    }

    /** [N,8] separator-map features from tsr_split maps (or zeros when absent). */
    fun splitFeatures(boxes: Array<FloatArray>, maps: SplitMaps?): Array<FloatArray> {
        val n = boxes.size
        val f = Array(n) { FloatArray(N_SPLIT) }
        if (maps == null || n == 0) return f
        val prob = maps.prob; val ph = maps.vh; val pw = maps.vw; val s = maps.s; val ox = maps.ox; val oy = maps.oy
        val x0 = FloatArray(n) { (boxes[it][0] - ox) * s }
        val x1 = FloatArray(n) { (boxes[it][2] - ox) * s }
        val y0 = FloatArray(n) { (boxes[it][1] - oy) * s }
        val y1 = FloatArray(n) { (boxes[it][3] - oy) * s }
        val h = FloatArray(n) { max(y1[it] - y0[it], 1f) }
        val plane = ph * pw
        val pr = FloatArray(plane) { prob[it] }
        val pc = FloatArray(plane) { prob[plane + it] }
        val phd = FloatArray(plane) { prob[2 * plane + it] }
        // pc transposed
        val pcT = FloatArray(plane)
        for (r in 0 until ph) for (c in 0 until pw) pcT[c * ph + r] = pc[r * pw + c]
        fun b(P: FloatArray, hh: Int, ww: Int, a: FloatArray, bb: FloatArray, lo: FloatArray, hi: FloatArray) = band(P, hh, ww, a, bb, lo, hi)
        val r0 = b(pr, ph, pw, FloatArray(n) { y1[it] - 0.1f * h[it] }, FloatArray(n) { y1[it] + 0.8f * h[it] }, x0, x1)
        val r1 = b(pr, ph, pw, FloatArray(n) { y0[it] - 0.8f * h[it] }, FloatArray(n) { y0[it] + 0.1f * h[it] }, x0, x1)
        val c0 = b(pcT, pw, ph, FloatArray(n) { x0[it] - 2f * h[it] }, FloatArray(n) { x0[it] + 0.1f * h[it] }, y0, y1)
        val c1 = b(pcT, pw, ph, FloatArray(n) { x1[it] - 0.1f * h[it] }, FloatArray(n) { x1[it] + 2f * h[it] }, y0, y1)
        val rth = b(pr, ph, pw, FloatArray(n) { y0[it] + 0.3f * h[it] }, FloatArray(n) { y1[it] - 0.3f * h[it] }, x0, x1)
        val cth = b(pcT, pw, ph, FloatArray(n) { x0[it] + 0.2f * h[it] }, FloatArray(n) { x1[it] - 0.2f * h[it] }, y0, y1)
        val hd = b(phd, ph, pw, y0, y1, x0, x1)
        for (i in 0 until n) {
            f[i][0] = r0[i]; f[i][1] = r1[i]; f[i][2] = c0[i]; f[i][3] = c1[i]
            f[i][4] = rth[i]; f[i][5] = cth[i]; f[i][6] = hd[i]; f[i][7] = 1f
        }
        return f
    }

    fun normBoxes(boxes: Array<FloatArray>): Array<FloatArray> {
        if (boxes.isEmpty()) return boxes
        val hm = max(median(FloatArray(boxes.size) { boxes[it][3] - boxes[it][1] }), 1f)
        val minX = boxes.minOf { it[0] }; val minY = boxes.minOf { it[1] }
        return Array(boxes.size) { i ->
            floatArrayOf((boxes[i][0] - minX) / hm, (boxes[i][1] - minY) / hm, (boxes[i][2] - minX) / hm, (boxes[i][3] - minY) / hm)
        }
    }

    private val REF_NUM = Regex("^[\\[(]?[-+−–]?[$€£¥]?[\\[(]?\\d[\\d,.\\s]*[%)]*\\*{0,3}$")
    private val REF_DASH = setOf("-", "–", "—", "−", "n/a", "na", "nd", "n.a.", "nr", "…", "...", "·")
    private val REF_MARK = setOf("*", "**", "***", "†", "‡", "§", "¶", "#")

    fun wordIds(texts: List<String>, nVocab: Int): LongArray {
        val out = LongArray(texts.size)
        for ((i, t) in texts.withIndex()) {
            val s = Normalizer.normalize(t, Normalizer.Form.NFKC).lowercase().replace(Regex("\\d"), "0")
            var nonLatin = false
            for (c in s) {
                if (c.isLetter()) {
                    val name = try { Character.UnicodeScript.of(c.code) } catch (_: Exception) { null }
                    if (name != Character.UnicodeScript.LATIN && name != Character.UnicodeScript.COMMON) { nonLatin = true; break }
                }
            }
            if (nonLatin) continue
            val crc = CRC32(); crc.update(s.toByteArray(Charsets.UTF_8))
            out[i] = (crc.value % (nVocab - 1)) + 1
        }
        return out
    }

    fun refineTextFeatures(texts: List<String>): Array<FloatArray> {
        val out = Array(texts.size) { FloatArray(13) }
        for ((i, t) in texts.withIndex()) {
            val s = Normalizer.normalize(t, Normalizer.Form.NFKC).trim()
            if (s.isEmpty()) continue
            val n = s.length
            val nd = s.count { it.isDigit() }
            val na = s.count { it.isLetter() }
            val letters = s.filter { it.isLetter() }
            out[i][0] = if (nd > 0) 1f else 0f
            out[i][1] = nd.toFloat() / n
            out[i][2] = na.toFloat() / n
            out[i][3] = if (REF_NUM.matches(s)) 1f else 0f
            out[i][4] = if (letters.isNotEmpty() && letters[0].isUpperCase()) 1f else 0f
            out[i][5] = if (letters.length >= 2 && letters.all { it.isUpperCase() }) 1f else 0f
            out[i][6] = ln(1f + n) / 3f
            out[i][7] = if (s.endsWith(":")) 1f else 0f
            out[i][8] = if ('%' in s) 1f else 0f
            out[i][9] = if (s.any { it in "$€£¥" }) 1f else 0f
            out[i][10] = if (s.any { it in "()[]" }) 1f else 0f
            out[i][11] = if (s.lowercase() in REF_DASH) 1f else 0f
            out[i][12] = if (s in REF_MARK || (n == 1 && s[0].isLetter() && s[0].isLowerCase())) 1f else 0f
        }
        return out
    }

    /** Average linkage on a dense logit matrix: merge while mean logit > 0. */
    private fun cluster(L: Array<FloatArray>): List<List<Int>> {
        val n = L.size
        var groups = (0 until n).map { mutableListOf(it) }.toMutableList()
        while (groups.size > 1) {
            val ml = meanLogitGroups(L, groups)
            var bi = -1; var bj = -1; var best = 0f
            for (i in groups.indices) for (j in i + 1 until groups.size) {
                if (ml[i][j] > best) { best = ml[i][j]; bi = i; bj = j }
            }
            if (bi < 0) break
            groups[bi].addAll(groups[bj])
            groups.removeAt(bj)
        }
        return groups.map { it.sorted() }
    }

    /** Mean logit between every two groups (dense). */
    private fun meanLogitGroups(L: Array<FloatArray>, groups: List<List<Int>>): Array<FloatArray> {
        val g = groups.size
        val out = Array(g) { FloatArray(g) }
        for (i in 0 until g) for (j in i + 1 until g) {
            var sum = 0.0
            for (a in groups[i]) for (b in groups[j]) sum += L[a][b]
            val v = (sum / (groups[i].size * groups[j].size)).toFloat()
            out[i][j] = v; out[j][i] = v
        }
        return out
    }

    /** Sparse average linkage: cluster within connected components of positive pairs. */
    fun clusterSparse(L: Array<FloatArray>): List<List<Int>> {
        val n = L.size
        val edges = ArrayList<Pair<Int, Int>>()
        for (i in 0 until n) for (j in i + 1 until n) if (L[i][j] > 0) edges.add(i to j)
        val lab = IntArray(n) { it }
        if (edges.isNotEmpty()) {
            while (true) {
                val new = lab.copyOf()
                for ((i, j) in edges) {
                    new[i] = min(new[i], lab[j])
                    new[j] = min(new[j], lab[i])
                }
                var changed = false
                for (i in 0 until n) if (new[i] != lab[i]) { changed = true; break }
                if (!changed) break
                for (i in 0 until n) lab[i] = new[i]
            }
        }
        val comps = LinkedHashMap<Int, MutableList<Int>>()
        for (i in 0 until n) comps.getOrPut(lab[i]) { ArrayList() }.add(i)
        val out = ArrayList<List<Int>>()
        for (members in comps.values) {
            if (members.size <= 2) { out.add(members); continue }
            val sub = Array(members.size) { a -> FloatArray(members.size) { b -> L[members[a]][members[b]] } }
            for (g in cluster(sub)) out.add(g.map { members[it] })
        }
        return out
    }

    /** Mean logit between cell groups for a channel matrix [N,N]. */
    private fun meanLogitCells(pairChannel: Array<FloatArray>, cells: List<List<Int>>): Array<FloatArray> {
        val g = cells.size
        val out = Array(g) { FloatArray(g) }
        for (i in 0 until g) for (j in i + 1 until g) {
            var sum = 0.0
            for (a in cells[i]) for (b in cells[j]) sum += pairChannel[a][b]
            val v = (sum / (cells[i].size * cells[j].size)).toFloat()
            out[i][j] = v; out[j][i] = v
        }
        return out
    }

    private fun channel(pair: FloatArray, k: Int, n: Int): Array<FloatArray> =
        Array(n) { i -> FloatArray(n) { j -> pair[(k * n + i) * n + j] } }

    /** Decode cells/rows/cols from tsr_rel pair[3,N,N] + tags[N,2]. colSpans "rel2". */
    fun decode(pair: FloatArray, tags: FloatArray, boxes: Array<FloatArray>, colSpans: String, texts: List<String>?): Struct? {
        val n = boxes.size
        if (n == 0) return null
        val outside = (0 until n).filter { tags[it * 2 + TAG_OUT] > 0 }
        val keep = (0 until n).filter { tags[it * 2 + TAG_OUT] <= 0 }
        if (keep.size < 2) return null
        val cellCh = channel(pair, SAME_CELL, n)
        val sub = Array(keep.size) { a -> FloatArray(keep.size) { b -> cellCh[keep[a]][keep[b]] } }
        val cells = clusterSparse(sub).map { g -> g.map { keep[it] } }
        val m = cells.size
        val cb = Array(m) { c ->
            floatArrayOf(
                cells[c].minOf { boxes[it][0] }, cells[c].minOf { boxes[it][1] },
                cells[c].maxOf { boxes[it][2] }, cells[c].maxOf { boxes[it][3] },
            )
        }
        val rowCh = channel(pair, SAME_ROW, n)
        val colCh = channel(pair, SAME_COL, n)
        val rows = clusterSparse(meanLogitCells(rowCh, cells)).sortedBy { g -> median(FloatArray(g.size) { (cb[g[it]][1] + cb[g[it]][3]) / 2 }) }
        val cols = clusterSparse(meanLogitCells(colCh, cells)).sortedBy { g -> median(FloatArray(g.size) { (cb[g[it]][0] + cb[g[it]][2]) / 2 }) }
        val rband = rows.map { g -> median(FloatArray(g.size) { cb[g[it]][1] }) to median(FloatArray(g.size) { cb[g[it]][3] }) }
        val cband = cols.map { g -> median(FloatArray(g.size) { cb[g[it]][0] }) to median(FloatArray(g.size) { cb[g[it]][2] }) }
        val rowOf = HashMap<Int, Int>(); val colOf = HashMap<Int, Int>()
        for ((r, g) in rows.withIndex()) for (c in g) rowOf[c] = r
        for ((k, g) in cols.withIndex()) for (c in g) colOf[c] = k

        fun span(lo: Float, hi: Float, bands: List<Pair<Float, Float>>, own: Int): Pair<Int, Int> {
            val hit = bands.indices.filter { k -> min(hi, bands[k].second) - max(lo, bands[k].first) > 0.5f * (bands[k].second - bands[k].first) }.toMutableSet()
            hit.add(own)
            return hit.min() to hit.max()
        }
        fun positive(ml: Array<FloatArray>, groups: List<List<Int>>): Array<BooleanArray> =
            Array(m) { c -> BooleanArray(groups.size) { gi -> groups[gi].sumOf { ml[c][it].toDouble() } / groups[gi].size > 0 } }
        val pc = if (colSpans == "rel" || colSpans == "rel2") positive(meanLogitCells(colCh, cells), cols) else null
        val pr = if (colSpans == "rel2") positive(meanLogitCells(rowCh, cells), rows) else null
        fun relSpan(c: Int, own: Int, P: Array<BooleanArray>): Pair<Int, Int> {
            val pos = P[c].copyOf(); pos[own] = true
            var lo = own; var hi = own
            while (lo > 0 && pos[lo - 1]) lo--
            while (hi + 1 < pos.size && pos[hi + 1]) hi++
            return lo to hi
        }
        val out = ArrayList<Cell>()
        for (c in 0 until m) {
            val (r0, r1) = if (colSpans == "rel2") relSpan(c, rowOf[c]!!, pr!!) else span(cb[c][1], cb[c][3], rband, rowOf[c]!!)
            val (c0, c1) = if (colSpans == "rel" || colSpans == "rel2") relSpan(c, colOf[c]!!, pc!!) else span(cb[c][0], cb[c][2], cband, colOf[c]!!)
            out.add(Cell(r0, r1, c0, c1, cells[c]))
        }
        val head = FloatArray(rows.size)
        for (cell in out) {
            val mean = cell.words.sumOf { tags[it * 2 + TAG_HEAD].toDouble() } / cell.words.size
            head[cell.r0] = max(head[cell.r0], mean.toFloat())
        }
        var nHead = 0
        while (nHead < rows.size - 1 && head[nHead] > 0) nHead++
        val C = cols.size
        val inRow = HashMap<Int, MutableList<Int>>()
        for ((k, cell) in out.withIndex()) for (r in cell.r0..cell.r1) inRow.getOrPut(r) { ArrayList() }.add(k)
        val outMutable = out.toMutableList()
        for ((r, ks) in inRow) {
            if (r < nHead || ks.size != 1 || C < 3) continue
            val cell = outMutable[ks[0]]
            if (cell.r0 == cell.r1 && cell.c0 > 0 && (texts == null || cell.words.any { i -> texts[i].any { it.isLetter() } })) {
                outMutable[ks[0]] = Cell(cell.r0, cell.r1, 0, C - 1, cell.words)
            }
        }
        return Struct(outMutable, nHead, outside, rows.size, cols.size)
    }

    private val LEADER_DOTS = Regex("(\\s+[.·…]+)+$")

    private fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** HTML for a decoded table; outside words come before it as text. */
    fun tableHtml(struct: Struct, words: List<TWord>): String? {
        val R = struct.nRows; val C = struct.nCols
        if (R < 2 && C < 2) return null
        val occ = Array(R) { IntArray(C) { -1 } }
        val anchors = LinkedHashMap<Int, Triple<Pair<Int, Int>, Pair<Int, Int>, MutableList<Int>>>()
        for ((k, cell) in struct.cells.withIndex()) {
            var r1 = cell.r1; var c1 = cell.c1
            var overlap = false
            for (r in cell.r0..r1) for (c in cell.c0..c1) if (occ[r][c] >= 0) overlap = true
            if (overlap) {
                r1 = cell.r0; c1 = cell.c0
                if (occ[cell.r0][cell.c0] >= 0) {
                    anchors[occ[cell.r0][cell.c0]]!!.third.addAll(cell.words)
                    continue
                }
            }
            for (r in cell.r0..r1) for (c in cell.c0..c1) occ[r][c] = k
            anchors[k] = Triple(cell.r0 to cell.c0, (r1 - cell.r0 + 1) to (c1 - cell.c0 + 1), cell.words.toMutableList())
        }
        fun text(ws: List<Int>): String {
            val sorted = ws.sortedWith(compareBy({ words[it].line }, { words[it].box[0] }))
            val t = sorted.joinToString(" ") { words[it].text }
            return LEADER_DOTS.replace(t, "").ifEmpty { t }
        }
        val bySlot = HashMap<Pair<Int, Int>, Pair<Int, Triple<Pair<Int, Int>, Pair<Int, Int>, MutableList<Int>>>>()
        for ((k, a) in anchors) bySlot[a.first] = k to a
        val sb = StringBuilder("<table>")
        for (r in 0 until R) {
            val tag = if (r < struct.nHead) "th" else "td"
            sb.append("<tr>")
            for (c in 0 until C) {
                val slot = bySlot[r to c]
                if (slot != null) {
                    val (_, rs, cs) = slot.second.let { Triple(it.first, it.second.first, it.second.second) }
                    val ws = slot.second.third
                    val attr = (if (rs > 1) " rowspan=\"$rs\"" else "") + (if (cs > 1) " colspan=\"$cs\"" else "")
                    sb.append("<$tag$attr>${esc(text(ws))}</$tag>")
                } else if (occ[r][c] < 0) {
                    sb.append("<$tag></$tag>")
                }
            }
            sb.append("</tr>")
        }
        sb.append("</table>")
        val pre = if (struct.outside.isNotEmpty()) text(struct.outside) else ""
        return (if (pre.isNotEmpty()) "$pre\n\n" else "") + sb.toString()
    }
}

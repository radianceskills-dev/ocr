package com.rdskillslab.ocr.engine

import kotlin.math.max
import kotlin.math.min

/** A text unit as the decoder sees it: box in page points, top-left origin. */
data class DUnit(val bx: DoubleArray, val text: String, val h: Double)

data class DecodeOptions(
    val tableThresh: Float = 0f,
    val headBand: Boolean = true,
    val forcedLink: Boolean = true,
    val squeeze: Boolean = true,
    val foldWraps: Boolean = true,
)

data class GridCell(
    var r0: Int,
    var c0: Int,
    var r1: Int,
    var c1: Int,
    var text: String,
    var bx: DoubleArray,
)

class Grid(
    var cells: MutableList<GridCell>,
    var headRows: MutableList<Int>,
    var nRows: Int,
    var nCols: Int,
)

/** TableNet output logits: node [N,2], pair [5,N,N], cls [N,13]. */
class TLogits(
    val n: Int,
    val node: FloatArray,
    val pair: FloatArray,
    val cls: FloatArray?,
    val nPair: Int,
    val nCls: Int,
) {
    fun node(i: Int, k: Int): Float = node[i * 2 + k]
    fun pair(k: Int, i: Int, j: Int): Float = pair[(k * n + i) * n + j]
}

/**
 * Decoding TableNet logits into tables.
 * Kotlin port of LiteParse `table_model/decode.rs` (tn_core.py): average linkage, span linkage,
 * header bands, grid placement, lattice refinement and wrapped-row folding.
 */
object TableDecode {

    const val CELL_MARGIN = 1.5f
    const val STACK_GAP = 0.8
    const val STACK_GAP_HDR = 0.8
    const val GATE = 3.0

    fun median(v: MutableList<Double>): Double {
        if (v.isEmpty()) return Double.NaN
        v.sort()
        val n = v.size
        return if (n % 2 == 1) v[n / 2] else (v[n / 2 - 1] + v[n / 2]) / 2.0
    }

    fun medianH(units: List<DUnit>, idx: Collection<Int>): Double {
        val hs = idx.map { units[it].h }.toMutableList()
        val m = median(hs)
        return if (m == 0.0 || m.isNaN()) 1.0 else m
    }

    /** Average-linkage clusters of an n x n matrix: merge while the mean logit > thresh. */
    fun avgLink(p: DoubleArray, n: Int, thresh: Double): List<List<Int>> {
        val groups = Array(n) { i -> mutableListOf(i) }
        val s = p.copyOf()
        val cnt = DoubleArray(n * n) { 1.0 }
        val alive = MutableList(n) { it }
        fun rowBest(g: Int): Pair<Double, Int> {
            var bestV = Double.NEGATIVE_INFINITY
            var bestH = -1
            for (h in alive) {
                if (h != g) {
                    val v = s[g * n + h] / cnt[g * n + h]
                    if (v > bestV) {
                        bestV = v; bestH = h
                    }
                }
            }
            return Pair(bestV, bestH)
        }
        val best = Array(n) { g -> rowBest(g) }
        while (alive.size > 1) {
            var ba = 0
            for (a in 1 until alive.size) {
                if (best[alive[a]].first > best[alive[ba]].first) ba = a
            }
            val (v, gb) = best[alive[ba]]
            if (v <= thresh) break
            val ga = alive[ba]
            val bb = alive.indexOf(gb)
            groups[ga].addAll(groups[gb])
            groups[gb].clear()
            for (k in 0 until n) {
                s[ga * n + k] += s[gb * n + k]
                cnt[ga * n + k] += cnt[gb * n + k]
            }
            for (k in 0 until n) {
                s[k * n + ga] += s[k * n + gb]
                cnt[k * n + ga] += cnt[k * n + gb]
            }
            alive.removeAt(bb)
            best[ga] = rowBest(ga)
            for (r in alive) {
                if (r == ga) continue
                val (bv, bc) = best[r]
                if (bc == ga || bc == gb) {
                    best[r] = rowBest(r)
                } else {
                    val c = s[r * n + ga] / cnt[r * n + ga]
                    if (c > bv || (c == bv && ga < bc)) best[r] = Pair(c, ga)
                }
            }
        }
        return alive.map { g -> groups[g].sorted() }
    }

    private fun bridges(p: DoubleArray, n: Int): List<Int> {
        val neg = -1.0
        val frac = 0.3
        val out = ArrayList<Int>()
        for (i in 0 until n) {
            val nb = (0 until n).filter { it != i && p[i * n + it] > 0.0 }
            if (nb.size < 2) continue
            var tot = 0
            var negc = 0
            for (a in nb.indices) {
                for (b in a + 1 until nb.size) {
                    tot++
                    if (p[nb[a] * n + nb[b]] < neg) negc++
                }
            }
            if (tot > 0 && negc.toDouble() / tot > frac) out.add(i)
        }
        return out
    }

    fun spanLink(p: DoubleArray, n: Int): List<List<Int>> {
        val br = bridges(p, n).toHashSet()
        val core = (0 until n).filter { it !in br }
        if (core.isEmpty()) return avgLink(p, n, 0.0)
        val m = core.size
        val sub = DoubleArray(m * m)
        for (a in 0 until m) for (b in 0 until m) sub[a * m + b] = p[core[a] * n + core[b]]
        val groups = avgLink(sub, m, 0.0).map { g -> g.map { core[it] }.toMutableList() }.toMutableList()
        for (i in br) {
            val means = groups.map { g -> g.sumOf { p[i * n + it] } / g.size }
            var hit = groups.indices.filter { means[it] > 0.0 }.toMutableList()
            if (hit.isEmpty()) {
                var best = 0
                for (k in 1 until means.size) if (means[k] > means[best]) best = k
                hit = mutableListOf(best)
            }
            for (k in hit) groups[k].add(i)
        }
        return groups.map { it.sorted() }
    }

    /** Box indices in reading order: lines by vertical overlap, top to bottom, left to right. */
    fun readingOrder(boxes: List<DoubleArray>): List<Int> {
        val order = boxes.indices.sortedBy { boxes[it][1] }
        val lineY0 = ArrayList<Double>()
        val lineY1 = ArrayList<Double>()
        val lineKs = ArrayList<MutableList<Int>>()
        for (k in order) {
            val b = boxes[k]
            var placed = false
            for (li in lineY0.indices) {
                val ov = min(lineY1[li], b[3]) - max(lineY0[li], b[1])
                if (ov > 0.5 * min(lineY1[li] - lineY0[li], b[3] - b[1])) {
                    lineKs[li].add(k)
                    lineY0[li] = min(lineY0[li], b[1])
                    lineY1[li] = max(lineY1[li], b[3])
                    placed = true
                    break
                }
            }
            if (!placed) {
                lineY0.add(b[1]); lineY1.add(b[3]); lineKs.add(mutableListOf(k))
            }
        }
        val idxs = lineY0.indices.sortedBy { lineY0[it] }
        val out = ArrayList<Int>(boxes.size)
        for (li in idxs) out.addAll(lineKs[li].sortedBy { boxes[it][0] })
        return out
    }

    fun bboxOf(units: List<DUnit>, g: Collection<Int>): DoubleArray {
        val b = doubleArrayOf(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY)
        for (i in g) {
            val u = units[i].bx
            b[0] = min(b[0], u[0]); b[1] = min(b[1], u[1])
            b[2] = max(b[2], u[2]); b[3] = max(b[3], u[3])
        }
        return b
    }

    fun isCaption(text: String): Boolean {
        val t = text.trimStart().lowercase().toCharArray()
        fun word(c: Char) = Character.isLetterOrDigit(c) || c == '_'
        fun boundary(pos: Int): Boolean {
            val prev = if (pos > 0) word(t[pos - 1]) else false
            val next = if (pos < t.size) word(t[pos]) else false
            return prev != next
        }
        for (w in listOf("table", "tab.", "figure", "fig.", "exhibit", "chart", "source", "note")) {
            val wc = w.toCharArray()
            if (t.size < wc.size || !t.copyOfRange(0, wc.size).contentEquals(wc)) continue
            val end = wc.size
            if (end < t.size && t[end] == 's' && boundary(end + 1)) return true
            if (boundary(end)) return true
        }
        return false
    }

    private fun headBand(units: List<DUnit>, l: TLogits, groups: MutableList<MutableList<Int>>, taken: BooleanArray) {
        val hm = medianH(units, units.indices)
        for (g in groups) {
            repeat(3) {
                val b = bboxOf(units, g)
                val (x0, y0, x1) = Triple(b[0], b[1], b[2])
                val above = units.indices.filter { i ->
                    val u = units[i].bx
                    !taken[i] && l.node(i, 0) > -8f && u[3] <= y0 + 0.2 * hm && y0 - u[3] < 4.0 * 1.4 * hm
                }
                if (above.isEmpty()) return@repeat
                var low = above[0]
                for (i in above) if (units[i].bx[3] > units[low].bx[3]) low = i
                val lb = units[low].bx
                val line = above.filter { i ->
                    min(units[i].bx[3], lb[3]) - max(units[i].bx[1], lb[1]) > 0.3 * hm
                }
                if (line.isEmpty()) return@repeat
                val w = x1 - x0
                var ok = line.all { units[it].bx[0] >= x0 - 0.05 * w && units[it].bx[2] <= x1 + 0.05 * w }
                val near = y0 - line.maxOf { units[it].bx[3] } < 1.5 * 1.4 * hm
                val strong = line.all { l.node(it, 0) > -1.5f }
                val over = line.all { i -> g.any { j -> min(units[i].bx[2], units[j].bx[2]) - max(units[i].bx[0], units[j].bx[0]) > 0.0 } }
                ok = ok && (strong || (near && over && line.all { l.node(it, 0) > -4f }))
                ok = ok && line.none { isCaption(units[it].text) }
                val hdr = line.count { l.node(it, 1) > 0f }.toDouble() / max(1, line.size)
                ok = ok && line.size >= 2 && hdr > 0.5
                ok = ok && line.none { i ->
                    val t = units[i].text
                    t.trim().split(Regex("\\s+")).count { it.isNotEmpty() } > 6 ||
                        t.trimEnd().endsWith(".") || t.trimEnd().endsWith(":")
                }
                if (!ok) return@repeat
                for (i in line) {
                    g.add(i)
                    taken[i] = true
                }
            }
            g.sort()
        }
    }

    /** Tables as lists of unit indices. */
    fun decodeTables(units: List<DUnit>, l: TLogits, opt: DecodeOptions): List<List<Int>> {
        val n = units.size
        val on = (0 until n).filter { l.node(it, 0) > opt.tableThresh }
        if (on.size < 2) return emptyList()
        val m = on.size
        val p = DoubleArray(m * m)
        for (a in 0 until m) for (b in 0 until m) p[a * m + b] = l.pair(0, on[a], on[b]).toDouble()
        val groups = avgLink(p, m, 0.0).filter { it.size >= 2 }.map { g -> g.map { on[it] }.toMutableList() }.toMutableList()
        if (groups.size > 1) {
            val hm = medianH(units, units.indices)
            while (true) {
                val ext = groups.map { bboxOf(units, it) }
                var merged: Pair<Int, Int>? = null
                outer@ for (a in groups.indices) {
                    for (b in groups.indices) {
                        if (a == b) continue
                        val aa = ext[a]; val bb = ext[b]
                        val gap = bb[1] - aa[3]
                        val ov = min(aa[2], bb[2]) - max(aa[0], bb[0])
                        if (gap >= 0.0 && gap < 3.0 * 1.4 * hm && ov > 0.7 * min(aa[2] - aa[0], bb[2] - bb[0])) {
                            merged = Pair(a, b)
                            break@outer
                        }
                    }
                }
                if (merged == null) break
                val (a, b) = merged
                groups[a].addAll(groups[b])
                groups[a].sort()
                groups.removeAt(b)
            }
        }
        if (groups.size > 1) {
            val hm = medianH(units, units.indices)
            while (true) {
                groups.sortByDescending { it.size }
                val ext = groups.map { g ->
                    val b = bboxOf(units, g)
                    doubleArrayOf(b[0] - 1.4 * hm, b[1] - 1.4 * hm, b[2] + 1.4 * hm, b[3] + 1.4 * hm)
                }
                var merged: Pair<Int, Int>? = null
                outer@ for (sIdx in groups.size - 1 downTo 1) {
                    val sb = bboxOf(units, groups[sIdx])
                    val area = max(1e-6, (sb[2] - sb[0]) * (sb[3] - sb[1]))
                    for (b in 0 until sIdx) {
                        if (groups[sIdx].size > 0.5 * groups[b].size) continue
                        val e = ext[b]
                        val ov = max(0.0, min(sb[2], e[2]) - max(sb[0], e[0])) *
                            max(0.0, min(sb[3], e[3]) - max(sb[1], e[1]))
                        if (ov >= 0.5 * area) {
                            merged = Pair(sIdx, b)
                            break@outer
                        }
                    }
                }
                if (merged == null) break
                val (sIdx, b) = merged
                groups[b].addAll(groups[sIdx])
                groups[b].sort()
                groups.removeAt(sIdx)
            }
        }
        if (groups.isNotEmpty()) {
            val taken = BooleanArray(n)
            for (g in groups) for (i in g) taken[i] = true
            for (g in groups) {
                val b = bboxOf(units, g)
                for (i in 0 until n) {
                    if (taken[i] || l.node(i, 0) < -8f) continue
                    val u = units[i].bx
                    val cx = (u[0] + u[2]) / 2.0
                    val cy = (u[1] + u[3]) / 2.0
                    if (cx in b[0]..b[2] && cy in b[1]..b[3]) {
                        g.add(i)
                        taken[i] = true
                    }
                }
                g.sort()
            }
            if (opt.headBand) headBand(units, l, groups, taken)
        }
        return groups
    }

    // ------------------------------------------------------------------ grid decoding

    fun decodeGrid(units: List<DUnit>, idx: List<Int>, l: TLogits, opt: DecodeOptions): Grid {
        val m = idx.size
        if (m == 0) return Grid(ArrayList(), ArrayList(), 0, 0)
        val bxs = idx.map { i ->
            val b = units[i].bx
            floatArrayOf(b[0].toFloat(), b[1].toFloat(), b[2].toFloat(), b[3].toFloat())
        }
        val hh = bxs.map { max(1e-3f, it[3] - it[1]) }
        fun pr(k: Int, a: Int, b: Int) = l.pair(k, idx[a], idx[b])
        val cellP = DoubleArray(m * m)
        val forced = BooleanArray(m * m)
        for (a in 0 until m) {
            for (b in 0 until m) {
                val vgap = max(bxs[b][1] - bxs[a][3], bxs[a][1] - bxs[b][3])
                val xov = min(bxs[a][2], bxs[b][2]) - max(bxs[a][0], bxs[b][0])
                val bothHdr = l.node(idx[a], 1) > 0f && l.node(idx[b], 1) > 0f
                val lim = (if (bothHdr) STACK_GAP_HDR else STACK_GAP) * min(hh[a], hh[b])
                val stacked = vgap < lim && vgap > -0.5f * hh[a] && xov > 0f
                val f = if (stacked) min(pr(1, a, b), pr(2, a, b)) - CELL_MARGIN else Float.NEGATIVE_INFINITY
                forced[a * m + b] = f > 0f
                cellP[a * m + b] = max(pr(3, a, b), f).toDouble()
            }
        }
        var cells = avgLink(cellP, m, 0.0)
        if (opt.forcedLink && cells.size > 1) {
            val of = IntArray(m)
            for ((k, g) in cells.withIndex()) for (i in g) of[i] = k
            val parent = IntArray(cells.size) { it }
            fun root(k0: Int): Int {
                var k = k0
                while (parent[k] != k) {
                    parent[k] = parent[parent[k]]
                    k = parent[k]
                }
                return k
            }
            for (a in 0 until m) for (b in 0 until m) {
                if (forced[a * m + b]) {
                    val ra = root(of[a]); val rb = root(of[b])
                    if (ra != rb) parent[ra] = rb
                }
            }
            val keys = ArrayList<Int>()
            val merged = ArrayList<MutableList<Int>>()
            for ((k, g) in cells.withIndex()) {
                val r = root(k)
                val p = keys.indexOf(r)
                if (p >= 0) merged[p].addAll(g) else {
                    keys.add(r); merged.add(g.toMutableList())
                }
            }
            cells = merged.map { it.sorted() }
        }
        val nc = cells.size
        val cb = cells.map { g -> bboxOf(units, g.map { idx[it] }) }
        fun cellLogits(k: Int, lo: Int, hi: Int): DoubleArray {
            val out = DoubleArray(nc * nc)
            for (a in 0 until nc) {
                for (b in a + 1 until nc) {
                    var s = 0.0
                    for (i in cells[a]) for (j in cells[b]) s += pr(k, i, j)
                    var v = s / (cells[a].size * cells[b].size)
                    if (min(cb[a][hi], cb[b][hi]) - max(cb[a][lo], cb[b][lo]) <= 0.0) v -= GATE
                    out[a * nc + b] = v
                    out[b * nc + a] = v
                }
            }
            return out
        }
        val rows: List<List<Int>>
        val cols: List<List<Int>>
        if (nc > 1) {
            rows = spanLink(cellLogits(1, 1, 3), nc)
            cols = spanLink(cellLogits(2, 0, 2), nc)
        } else {
            rows = listOf(listOf(0)); cols = listOf(listOf(0))
        }
        fun ycen(k: Int) = (cb[k][1] + cb[k][3]) / 2.0
        fun xcen(k: Int) = (cb[k][0] + cb[k][2]) / 2.0
        val rowsSorted = rows.sortedBy { g -> g.sumOf { ycen(it) } / g.size }
        val colsSorted = cols.sortedBy { g -> g.sumOf { xcen(it) } / g.size }
        val rIn = Array(nc) { ArrayList<Int>() }
        val cIn = Array(nc) { ArrayList<Int>() }
        for ((k, g) in rowsSorted.withIndex()) for (c in g) rIn[c].add(k)
        for ((k, g) in colsSorted.withIndex()) for (c in g) cIn[c].add(k)
        val nRows0 = rowsSorted.size
        val nCols0 = colsSorted.size
        val placed = ArrayList<GridCell>()
        val owner = IntArray(nRows0 * nCols0) { Int.MAX_VALUE }
        val order = (0 until nc).sortedWith(compareBy({ rIn[it].min() }, { cIn[it].min() }))
        for (c in order) {
            var r0 = rIn[c].min(); var r1 = rIn[c].max()
            var c0 = cIn[c].min(); var c1 = cIn[c].max()
            val boxes = cells[c].map { units[idx[it]].bx }
            val text = readingOrder(boxes).joinToString(" ") { units[idx[cells[c][it]]].text }
            var conflict = false
            var freeSlot: Pair<Int, Int>? = null
            for (r in r0..r1) {
                for (q in c0..c1) {
                    if (owner[r * nCols0 + q] != Int.MAX_VALUE) conflict = true
                    if (freeSlot == null && owner[r * nCols0 + q] == Int.MAX_VALUE) freeSlot = Pair(r, q)
                }
            }
            if (conflict) {
                if (freeSlot != null) {
                    r0 = freeSlot.first; r1 = freeSlot.first
                    c0 = freeSlot.second; c1 = freeSlot.second
                } else {
                    val o = owner[r0 * nCols0 + c0]
                    placed[o].text = placed[o].text + " " + text
                    continue
                }
            }
            val pi = placed.size
            placed.add(GridCell(r0, c0, r1, c1, text, cb[c]))
            for (r in r0..r1) for (q in c0..c1) owner[r * nCols0 + q] = pi
        }
        val headRows = ArrayList<Int>()
        for ((k, g) in rowsSorted.withIndex()) {
            val us = g.flatMap { cells[it] }
            val pos = us.count { l.node(idx[it], 1) > 0f }.toDouble()
            if (pos / us.size > 0.5) headRows.add(k)
        }
        var nCols = nCols0
        if (opt.squeeze) {
            nCols = squeezeCols(placed, headRows, nCols, medianH(units, idx))
        }
        var nRows = nRows0
        if (opt.foldWraps) {
            val hw = IntRef(nRows)
            foldWrappedRows(placed, headRows, hw)
            foldLeadWraps(placed, headRows, hw)
            foldHeaderWraps(placed, headRows, hw)
            nRows = hw.value
        }
        return Grid(placed, headRows, nRows, nCols)
    }

    private class IntRef(var value: Int)

    fun isNumber(t: String): Boolean {
        val s = t.trim().trimEnd('%').replace(",", "").replace(" ", "")
        return s.isNotEmpty() && s.any { it in '0'..'9' } && s.all { it in '0'..'9' || "+-.()$€£".contains(it) }
    }

    fun startsItem(t: String): Boolean {
        val s = t.trimStart()
        val first = s.split(Regex("\\s+")).firstOrNull { it.isNotEmpty() } ?: return false
        if (first.length == 1 && "•·▪◦‣-–—*●○■□".contains(first)) return true
        val core = first.trimStart('(').trimEnd(')', '.', ':')
        val enumerator = core.isNotEmpty() &&
            ((core.split('.').all { p -> p.isNotEmpty() && p.all { it in '0'..'9' } }) ||
                (core.length == 1 && core[0].isLetter() && first != core))
        return enumerator && first != s
    }

    fun continues(above: String, below: String): Boolean {
        val a = above.trim()
        val b = below.trim()
        val opens = b.isNotEmpty() && (Character.isLowerCase(b[0].code) || "([{".contains(b[0]))
        val openBrackets = a.count { it == '(' } > a.count { it == ')' }
        val lastWord = a.split(Regex("\\s+")).lastOrNull()?.lowercase() ?: ""
        val breaks = (a.isNotEmpty() && "-/,,(&".contains(a.last())) || openBrackets ||
            lastWord in listOf("and", "of", "the", "for", "to", "in", "on", "or", "per", "by", "with", "from")
        return opens || breaks
    }

    private fun squeezeCols(cells: MutableList<GridCell>, head: List<Int>, nCols0: Int, hh: Double): Int {
        var nCols = nCols0
        var changed = true
        while (changed && nCols >= 3) {
            changed = false
            for (q in 0 until nCols) {
                val col = cells.indices.filter { cells[it].c0 == q && cells[it].c1 == q && cells[it].text.isNotEmpty() }
                if (col.count { cells[it].r0 !in head } > 1) continue
                val boxes = col.map { cells[it].bx }
                var best: Pair<Double, Int>? = null
                for (t in listOf(q - 1, q + 1)) {
                    if (t < 0 || t >= nCols) continue
                    val nb = cells.filter { it.c0 <= t && t <= it.c1 && it.c0 == it.c1 && it.text.isNotEmpty() }.map { it.bx }
                    if (boxes.isEmpty() || nb.isEmpty()) continue
                    var gap = Double.POSITIVE_INFINITY
                    for (b in boxes) for (nn in nb) {
                        gap = min(gap, max(0.0, max(b[0] - nn[2], nn[0] - b[2])))
                    }
                    if (gap < 1.5 * hh && (best == null || gap < best!!.first)) best = Pair(gap, t)
                }
                if (best != null) {
                    foldCol(cells, q, best!!.second)
                    nCols--
                    changed = true
                    break
                }
            }
        }
        return nCols
    }

    private fun foldCol(cells: MutableList<GridCell>, k: Int, t: Int) {
        val movers = cells.indices.filter { cells[it].c0 == k && cells[it].c1 == k }
        val remove = ArrayList<Int>()
        for (xi in movers) {
            val r = cells[xi].r0
            val tgt = cells.indices.firstOrNull { j ->
                cells[j].r0 <= r && r <= cells[j].r1 && cells[j].c0 <= t && t <= cells[j].c1
            }
            if (tgt != null && tgt != xi) {
                if (cells[xi].text.isNotEmpty()) {
                    val joined = if (t < k) cells[tgt].text + " " + cells[xi].text else cells[xi].text + " " + cells[tgt].text
                    cells[tgt].text = joined.trim()
                }
                remove.add(xi)
            } else {
                cells[xi].c0 = t
                cells[xi].c1 = t
            }
        }
        remove.sort()
        for (i in remove.reversed()) cells.removeAt(i)
        for (x in cells) {
            if (x.c0 <= k && k <= x.c1 && x.c0 < x.c1) {
                x.c1--
            } else if (x.c0 > k) {
                x.c0--; x.c1--
            }
        }
    }

    private fun removeRow(cells: MutableList<GridCell>, head: MutableList<Int>, nRows: IntRef, r: Int) {
        cells.removeAll { it.r0 == r && it.r1 == r }
        for (c in cells) {
            if (c.r0 > r) {
                c.r0--; c.r1--
            } else if (c.r1 >= r) {
                c.r1--
            }
        }
        head.removeAll { it == r }
        for (i in head.indices) if (head[i] > r) head[i] = head[i] - 1
        nRows.value--
    }

    private fun foldWrappedRows(cells: MutableList<GridCell>, head: MutableList<Int>, nRows: IntRef) {
        fun filled(r: Int) = cells.indices.filter { cells[it].r0 == r && cells[it].r1 == r && cells[it].text.trim().isNotEmpty() }
        fun top(ks: List<Int>) = ks.minOfOrNull { cells[it].bx[1] } ?: Double.POSITIVE_INFINITY
        val pitches = ArrayList<Double>()
        for (r in 1 until nRows.value) {
            val a = filled(r - 1); val b = filled(r)
            if (a.size >= 2 && b.size >= 2) pitches.add(top(b) - top(a))
        }
        if (pitches.size < 2) return
        val pitch = median(pitches)
        var r = 1
        while (r < nRows.value) {
            val above = filled(r - 1); val here = filled(r)
            val sameKind = (r in head) == (r - 1 in head)
            val targets = ArrayList<Int>()
            val spanStarts = cells.any { it.r0 == r && it.r1 > r }
            val ok = sameKind && !spanStarts && here.isNotEmpty() && here.size < above.size &&
                here.all { k ->
                    val c = cells[k]
                    val j = cells.indices.firstOrNull { j ->
                        cells[j].r0 < r && r - 1 <= cells[j].r1 && cells[j].c0 <= c.c0 && c.c1 <= cells[j].c1
                    }
                    if (j != null && cells[j].text.trim().isNotEmpty() && !isNumber(c.text) && !startsItem(c.text)) {
                        val good = c.bx[1] - cells[j].bx[1] < 0.8 * pitch && c.bx[1] - cells[j].bx[3] < 0.5 * pitch
                        targets.add(j)
                        good
                    } else false
                }
            if (!ok) {
                r++
                continue
            }
            for ((idx2, k) in here.withIndex()) {
                val j = targets[idx2]
                val t = cells[k].text.trim()
                val b = cells[k].bx
                val c = cells[j]
                c.text = c.text.trim() + " " + t
                c.bx = doubleArrayOf(min(c.bx[0], b[0]), min(c.bx[1], b[1]), max(c.bx[2], b[2]), max(c.bx[3], b[3]))
            }
            removeRow(cells, head, nRows, r)
        }
    }

    private fun foldLeadWraps(cells: MutableList<GridCell>, head: MutableList<Int>, nRows: IntRef) {
        val hs = cells.filter { it.text.trim().isNotEmpty() }.map { it.bx[3] - it.bx[1] }.toMutableList()
        if (hs.isEmpty()) return
        val lh = median(hs)
        var r = nRows.value - 1
        while (r > 0) {
            r--
            if (r in head || r + 1 in head) continue
            if (cells.any { it.r0 != it.r1 && it.r0 <= r + 1 && r <= it.r1 }) continue
            fun row(rr: Int) = cells.indices.filter { cells[it].r0 == rr && cells[it].text.trim().isNotEmpty() }
            val here = row(r); val below = row(r + 1)
            if (here.isEmpty() || here.any { isNumber(cells[it].text) } || below.none { isNumber(cells[it].text) }) continue
            val pairs = ArrayList<Pair<Int, Int>>()
            val ok = here.all { k ->
                val a = cells[k]
                val j = below.firstOrNull { cells[it].c0 == a.c0 && cells[it].c1 == a.c1 } ?: return@all false
                val b = cells[j]
                val lineH = max(b.bx[3] - b.bx[1], lh)
                pairs.add(Pair(k, j))
                val bracketed = (b.text.trimStart().let { it.isNotEmpty() && "([{".contains(it[0]) }) &&
                    a.text.count { it == '(' } <= a.text.count { it == ')' }
                !isNumber(b.text) && !startsItem(b.text) && !bracketed &&
                    continues(a.text, b.text) && lineH > 0.0 && b.bx[1] - a.bx[3] < 0.6 * lineH
            }
            if (!ok) continue
            for ((k, j) in pairs) {
                val t = cells[k].text.trim()
                val bx = cells[k].bx
                val c = cells[j]
                c.text = t + " " + c.text.trim()
                c.bx = doubleArrayOf(min(c.bx[0], bx[0]), min(c.bx[1], bx[1]), max(c.bx[2], bx[2]), max(c.bx[3], bx[3]))
                cells[k].text = ""
            }
            removeRow(cells, head, nRows, r)
        }
    }

    private fun foldHeaderWraps(cells: MutableList<GridCell>, head: MutableList<Int>, nRows: IntRef) {
        fun filled(r: Int) = cells.indices.filter { cells[it].r0 == r && cells[it].r1 == r && cells[it].text.trim().isNotEmpty() }
        fun zone(): Int {
            var marked = 0
            while (marked < nRows.value && marked in head) marked++
            var z = 0
            while (z < min(nRows.value, 4)) {
                val f = filled(z)
                if (f.isEmpty() || f.any { isNumber(cells[it].text) }) break
                z++
            }
            return min(max(z, marked), 4)
        }
        var r = 1
        while (r < zone()) {
            val here = filled(r)
            val spanStarts = cells.any { it.r0 == r && it.r1 > r }
            val pairs = ArrayList<Pair<Int, Int>>()
            val nCols = (cells.maxOfOrNull { it.c1 + 1 } ?: 0)
            val ok = (here.size >= 2 || nCols <= 2) && !spanStarts &&
                here.all { k ->
                    val c = cells[k]
                    val j = cells.indices.firstOrNull { j ->
                        cells[j].r0 < r && r - 1 <= cells[j].r1 && cells[j].c0 <= c.c0 && c.c1 <= cells[j].c1 &&
                            cells[j].text.trim().isNotEmpty()
                    }
                    if (j != null && !isNumber(c.text) && !startsItem(c.text)) {
                        val lineH = max(c.bx[3] - c.bx[1], 1e-6)
                        pairs.add(Pair(k, j))
                        c.bx[1] - cells[j].bx[3] < 0.6 * lineH && continues(cells[j].text, c.text)
                    } else false
                }
            if (!ok) {
                r++
                continue
            }
            for ((k, j) in pairs) {
                val t = cells[k].text.trim()
                val b = cells[k].bx
                val c = cells[j]
                c.text = c.text.trim() + " " + t
                c.bx = doubleArrayOf(min(c.bx[0], b[0]), min(c.bx[1], b[1]), max(c.bx[2], b[2]), max(c.bx[3], b[3]))
            }
            removeRow(cells, head, nRows, r)
        }
    }

    // ------------------------------------------------------------------ lattice & filters

    /** A word box inside a unit: x0, x1 in points, text. */
    data class TWord(val x0: Double, val x1: Double, val text: String)

    fun lattice(
        grid: Grid,
        hRules: List<FloatArray>,
        vRules: List<FloatArray>,
        units: List<DUnit>,
        words: List<List<TWord>>,
        g: List<Int>,
    ): Grid? {
        if (g.size < 4) return null
        val t = doubleArrayOf(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY)
        for (i in g) {
            val b = units[i].bx
            t[0] = min(t[0], b[0]); t[1] = min(t[1], b[1]); t[2] = max(t[2], b[2]); t[3] = max(t[3], b[3])
        }
        val lh = max(4.0, median(g.map { units[it].bx[3] - units[it].bx[1] }.toMutableList()))
        val pad = 1.5 * lh
        val tw = t[2] - t[0]
        fun lines(rules: List<FloatArray>, lo: Double, hi: Double, a0: Double, a1: Double, minLen: Double): MutableList<Pair<Double, MutableList<Pair<Double, Double>>>> {
            val rs = rules.map { r -> Triple(r[0].toDouble(), min(r[1], r[2]).toDouble(), max(r[1], r[2]).toDouble()) }
                .filter { (p, s, e) -> p >= lo - pad && p <= hi + pad && e - s >= minLen && e > a0 - pad && s < a1 + pad }
                .sortedBy { it.first }
            val out = ArrayList<Pair<Double, MutableList<Pair<Double, Double>>>>()
            for ((p, s, e) in rs) {
                val last = out.lastOrNull()
                if (last != null && p - last.first < 3.0) {
                    out[out.size - 1] = Pair((last.first + p) / 2.0, last.second.also { it.add(Pair(s, e)) })
                } else {
                    out.add(Pair(p, mutableListOf(Pair(s, e))))
                }
            }
            return out
        }
        val ys = lines(hRules, t[1], t[3], t[0], t[2], max(0.1 * tw, 2.0 * lh))
        val xs = lines(vRules, t[0], t[2], t[1], t[3], max(0.5 * lh, 4.0))
        fun covers(iv: List<Pair<Double, Double>>, a: Double, b: Double): Double {
            val clipped = iv.map { (s, e) -> Pair(max(s, a), min(e, b)) }.filter { it.second > it.first }.sortedBy { it.first }
            var sum = 0.0
            var end = a
            for ((s, e) in clipped) {
                if (e > end) {
                    sum += e - max(s, end)
                    end = e
                }
            }
            return sum / max(1e-6, b - a)
        }
        xs.removeAll { covers(it.second, t[1], t[3]) < 0.3 }
        ys.removeAll { covers(it.second, t[0], t[2]) < 0.3 }
        fun near(v: List<Pair<Double, MutableList<Pair<Double, Double>>>>, p: Double) = v.any { kotlin.math.abs(it.first - p) < 0.5 * lh }
        fun inner(v: List<Pair<Double, MutableList<Pair<Double, Double>>>>, lo: Double, hi: Double) = v.count { it.first > lo + 0.5 * lh && it.first < hi - 0.5 * lh }
        val ysIn = inner(ys, t[1], t[3])
        val xsIn = inner(xs, t[0], t[2])
        ys.removeAll { it.first < t[1] - pad || it.first > t[3] + pad }
        xs.removeAll { it.first < t[0] - pad || it.first > t[2] + pad }
        val infIv = mutableListOf(Pair(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY))
        if ((ys.firstOrNull()?.first ?: Double.POSITIVE_INFINITY) > t[1] + 0.5 * lh && !near(ys, t[1])) ys.add(0, Pair(t[1] - 1.0, infIv.toMutableList()))
        if ((ys.lastOrNull()?.first ?: Double.NEGATIVE_INFINITY) < t[3] - 0.5 * lh && !near(ys, t[3])) ys.add(Pair(t[3] + 1.0, infIv.toMutableList()))
        if ((xs.firstOrNull()?.first ?: Double.POSITIVE_INFINITY) > t[0] + 0.5 * lh && !near(xs, t[0])) xs.add(0, Pair(t[0] - 1.0, infIv.toMutableList()))
        if ((xs.lastOrNull()?.first ?: Double.NEGATIVE_INFINITY) < t[2] - 0.5 * lh && !near(xs, t[2])) xs.add(Pair(t[2] + 1.0, infIv.toMutableList()))
        if (ysIn < 1 || xsIn < 1 || ys.size < 3 || xs.size < 3) return null
        val fx0 = xs.first().first; val fx1 = xs.last().first
        val fy0 = ys.first().first; val fy1 = ys.last().first
        if (fx0 > t[0] + 0.5 * lh || fx1 < t[2] - 0.5 * lh || fy0 > t[1] + 0.5 * lh || fy1 < t[3] - 0.5 * lh) return null
        if (covers(ys.first().second, fx0, fx1) < 0.8 || covers(ys.last().second, fx0, fx1) < 0.8) return null
        val nr = ys.size - 1
        val nc = xs.size - 1
        if (nr * nc > 4 * g.size + 16) return null
        // cut units crossing a vertical rule by their words
        val pieces = ArrayList<Pair<DoubleArray, String>>()
        val pieceUnit = ArrayList<Int>()
        for (i in g) {
            val b = units[i].bx
            val cuts = xs.filter { (x, iv) -> b[0] + 0.3 * lh < x && x < b[2] - 0.3 * lh && covers(iv, b[1], b[3]) > 0.5 }.map { it.first }
            if (cuts.isEmpty() || words[i].size < 2) {
                pieces.add(Pair(b, units[i].text))
                pieceUnit.add(i)
                continue
            }
            val groupsW = Array(cuts.size + 1) { ArrayList<TWord>() }
            for (w in words[i]) {
                val k = cuts.count { (w.x0 + w.x1) / 2.0 > it }
                groupsW[k].add(w)
            }
            for (ws in groupsW) {
                if (ws.isEmpty()) continue
                val x0 = ws.minOf { it.x0 }
                val x1 = ws.maxOf { it.x1 }
                pieces.add(Pair(doubleArrayOf(x0, b[1], x1, b[3]), ws.joinToString(" ") { it.text }))
                pieceUnit.add(i)
            }
        }
        fun slotOf(b: DoubleArray): Pair<Int, Int>? {
            val cx = (b[0] + b[2]) / 2.0
            val cy = (b[1] + b[3]) / 2.0
            val r = (0 until nr).firstOrNull { ys[it].first <= cy && cy <= ys[it + 1].first } ?: return null
            val c = (0 until nc).firstOrNull { xs[it].first <= cx && cx <= xs[it + 1].first } ?: return null
            return Pair(r, c)
        }
        val occupied = BooleanArray(nr * nc)
        val crossed = BooleanArray(nr * nc)
        val crossedH = BooleanArray(nr * nc)
        for ((b, _) in pieces) {
            val (r, c) = slotOf(b) ?: continue
            occupied[r * nc + c] = true
            for (k in 1 until nc) {
                val x = xs[k].first
                if (b[0] < x && x < b[2]) crossed[r * nc + k - 1] = true
            }
            for (k in 1 until nr) {
                val y = ys[k].first
                if (b[1] < y && y < b[3]) crossedH[(k - 1) * nc + c] = true
            }
        }
        val boxCol = BooleanArray(nc) { c -> (1 until nr).all { k -> covers(ys[k].second, xs[c].first, xs[c + 1].first) < 0.5 } }
        val parent = IntArray(nr * nc) { it }
        fun root(k0: Int): Int {
            var k = k0
            while (parent[k] != k) {
                parent[k] = parent[parent[k]]
                k = parent[k]
            }
            return k
        }
        fun join(a: Int, b: Int) {
            val ra = root(a); val rb = root(b)
            if (ra != rb) parent[max(ra, rb)] = min(ra, rb)
        }
        for (r in 0 until nr) {
            for (c in 0 until nc) {
                if (c + 1 < nc &&
                    !(occupied[r * nc + c] && occupied[r * nc + c + 1] && !crossed[r * nc + c]) &&
                    covers(xs[c + 1].second, ys[r].first, ys[r + 1].first) < 0.5
                ) join(r * nc + c, r * nc + c + 1)
                if (r + 1 < nr &&
                    !(boxCol[c] && occupied[r * nc + c] && occupied[(r + 1) * nc + c] && !crossedH[r * nc + c]) &&
                    covers(ys[r + 1].second, xs[c].first, xs[c + 1].first) < 0.5
                ) join(r * nc + c, (r + 1) * nc + c)
            }
        }
        val span = HashMap<Int, IntArray>()
        for (r in 0 until nr) {
            for (c in 0 until nc) {
                val k = root(r * nc + c)
                val e = span.getOrPut(k) { intArrayOf(r, c, r, c) }
                e[0] = min(e[0], r); e[1] = min(e[1], c); e[2] = max(e[2], r); e[3] = max(e[3], c)
            }
        }
        for ((k, e) in span) {
            for (r in e[0]..e[2]) for (c in e[1]..e[3]) {
                if (root(r * nc + c) != k) return null
            }
        }
        val members = HashMap<Int, MutableList<Int>>()
        var straddle = 0
        for (pi in pieces.indices) {
            val b = pieces[pi].first
            val cx = (b[0] + b[2]) / 2.0
            val cy = (b[1] + b[3]) / 2.0
            val r = (0 until nr).firstOrNull { ys[it].first <= cy && cy <= ys[it + 1].first } ?: return null
            val c = (0 until nc).firstOrNull { xs[it].first <= cx && cx <= xs[it + 1].first } ?: return null
            val k = root(r * nc + c)
            val e = span[k]!!
            val c0 = e[1]; val c1 = e[3]
            val cutXs = xs.subList(c0 + 1, c1 + 1).map { it } + listOf(xs[c0]) + xs.subList(min(c1 + 1, xs.size), min(c1 + 2, xs.size))
            if (cutXs.any { (x, iv) -> b[0] + 0.3 * lh < x && x < b[2] - 0.3 * lh && covers(iv, b[1], b[3]) > 0.5 }) straddle++
            members.getOrPut(k) { ArrayList() }.add(pi)
        }
        if (straddle * 10 > pieces.size) return null
        fun linesOf(ms: List<Int>): List<Pair<Double, String>> {
            val ls = ArrayList<Pair<Double, String>>()
            val ps = ms.sortedBy { pieces[it].first[1] }
            for (i in ps) {
                val (b, t0) = pieces[i]
                val cy = (b[1] + b[3]) / 2.0
                val last = ls.lastOrNull()
                if (last != null && kotlin.math.abs(cy - last.first) < 0.5 * lh) {
                    ls[ls.size - 1] = Pair(last.first, last.second + " " + t0.trim())
                } else {
                    ls.add(Pair(cy, t0.trim()))
                }
            }
            return ls
        }
        val bandLines = HashMap<Pair<Int, Int>, MutableList<List<Double>>>()
        for ((k, ms) in members) {
            val ls = linesOf(ms)
            if (ls.size >= 2 && ls.count { isNumber(it.second) } >= 2) return null
            val e = span[k]!!
            bandLines.getOrPut(Pair(e[0], e[2])) { ArrayList() }.add(ls.map { it.first })
        }
        for (cellsInBand in bandLines.values) {
            val lead = cellsInBand.filter { it.size >= 2 }.maxByOrNull { it.size } ?: continue
            val k = lead.size
            val lockstep = cellsInBand.count { ys2 -> ys2.size == k && ys2.zip(lead).all { (a, b) -> kotlin.math.abs(a - b) < 0.5 * lh } }
            if (cellsInBand.size >= 3 && lockstep >= 3 && lockstep * 4 >= cellsInBand.size * 3) return null
        }
        val usedR = BooleanArray(nr) { r -> span.any { (k, s) -> s[0] <= r && r <= s[2] && members.containsKey(k) } }
        val usedC = BooleanArray(nc) { c -> span.any { (k, s) -> s[1] <= c && c <= s[3] && members.containsKey(k) } }
        val rmap = IntArray(nr)
        val cmap = IntArray(nc)
        var acc = 0
        for (r in 0 until nr) { rmap[r] = acc; if (usedR[r]) acc++ }
        acc = 0
        for (c in 0 until nc) { cmap[c] = acc; if (usedC[c]) acc++ }
        val nRows = usedR.count { it }
        val nCols = usedC.count { it }
        if (nRows < 2 || nCols < 2 || nCols + 1 < grid.nCols) return null
        if (members.size * 10 < 3 * min(span.size, nRows * nCols)) return null
        fun firstUsed(a: Int, b: Int, used: BooleanArray, map: IntArray): Pair<Int, Int>? {
            val us = (a..b).filter { used[it] }
            if (us.isEmpty()) return null
            return Pair(map[us.first()], map[us.last()])
        }
        val headBandBox = grid.cells.filter { it.r0 in grid.headRows && it.text.trim().isNotEmpty() }
            .fold(null as Pair<Double, Double>?) { accP, c ->
                if (accP == null) Pair(c.bx[1], c.bx[3]) else Pair(min(accP.first, c.bx[1]), max(accP.second, c.bx[3]))
            }
        val cells = ArrayList<GridCell>()
        val head = ArrayList<Int>()
        val keys = span.keys.sortedWith(compareBy({ span[it]!![0] }, { span[it]!![1] }, { span[it]!![2] }, { span[it]!![3] }))
        for (k in keys) {
            val e = span[k]!!
            val (r0, c0, r1, c1) = listOf(e[0], e[1], e[2], e[3])
            val (nr0, nr1) = firstUsed(r0, r1, usedR, rmap) ?: continue
            val (nc0, nc1) = firstUsed(c0, c1, usedC, cmap) ?: continue
            val ms = members[k]
            val text: String
            val bx: DoubleArray
            if (ms != null) {
                val boxes = ms.map { pieces[it].first }
                val order = ms.indices.sortedWith(Comparator { a, b2 ->
                    val pa = boxes[a]; val pb = boxes[b2]
                    val same = max(pa[1], pb[1]) < min(pa[3], pb[3]) - 0.3 * min(pa[3] - pa[1], pb[3] - pb[1])
                    if (same) pa[0].compareTo(pb[0]) else pa[1].compareTo(pb[1])
                })
                fun cjk(c: Char) = c.code in 0x3040..0x30FF || c.code in 0x3400..0x4DBF || c.code in 0x4E00..0x9FFF || c.code in 0xAC00..0xD7AF || c.code in 0xFF00..0xFFEF
                val sb = StringBuilder()
                for (j in order) {
                    val t0 = pieces[ms[j]].second.trim()
                    if (sb.isNotEmpty() && !(cjk(sb.last()) && t0.isNotEmpty() && cjk(t0.first()))) sb.append(' ')
                    sb.append(t0)
                }
                text = sb.toString()
                bx = doubleArrayOf(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] })
            } else {
                text = ""
                bx = doubleArrayOf(xs[c0].first, ys[r0].first, xs[c1 + 1].first, ys[r1 + 1].first)
            }
            if (headBandBox != null) {
                val cy = (ys[r0].first + ys[r1 + 1].first) / 2.0
                if (headBandBox.first <= cy && cy <= headBandBox.second && nr0 !in head) head.add(nr0)
            }
            cells.add(GridCell(nr0, nc0, nr1, nc1, text, bx))
        }
        head.sort()
        val headRows = ArrayList<Int>()
        for ((k, r) in head.withIndex()) {
            if (k != r) break
            headRows.add(r)
        }
        return Grid(cells, headRows, nRows, nCols)
    }

    fun mergeUnruledRows(grid: Grid, hRules: List<FloatArray>) {
        if (grid.nRows < 3 || hRules.isEmpty()) return
        val x0 = grid.cells.minOf { it.bx[0] }
        val x1 = grid.cells.maxOf { it.bx[2] }
        val width = max(1.0, x1 - x0)
        val band = Array(grid.nRows) { doubleArrayOf(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY) }
        for (c in grid.cells) {
            if (c.r0 == c.r1 && c.text.isNotEmpty()) {
                band[c.r0][0] = min(band[c.r0][0], c.bx[1])
                band[c.r0][1] = max(band[c.r0][1], c.bx[3])
            }
        }
        if (band.any { !it[0].isFinite() }) return
        val ruled = BooleanArray(grid.nRows - 1) { r ->
            val lo = band[r][1] - 2.0
            val hi = band[r + 1][0] + 2.0
            hRules.any { rule ->
                val y = rule[0].toDouble()
                val cover = max(0.0, min(x1, rule[2].toDouble()) - max(x0, rule[1].toDouble()))
                y >= lo && y <= hi && cover >= 0.5 * width
            }
        }
        val nRuled = ruled.count { it }
        if (nRuled < 2 || nRuled * 5 < ruled.size * 3 || nRuled == ruled.size) return
        fun filled(r: Int): List<Int> =
            grid.cells.filter { it.r0 <= r && r <= it.r1 && it.text.isNotEmpty() }
                .flatMap { it.c0..it.c1 }.distinct().sorted()
        val fold = BooleanArray(grid.nRows - 1) { r ->
            if (ruled[r] || r in grid.headRows || r + 1 in grid.headRows) false
            else {
                val a = filled(r); val b = filled(r + 1)
                val overlap = b.count { it in a }
                0 !in b || b.size * 2 <= grid.nCols || overlap <= 1
            }
        }
        if (fold.none { it }) return
        val map = IntArray(grid.nRows)
        for (r in 1 until grid.nRows) map[r] = map[r - 1] + if (!fold[r - 1]) 1 else 0
        val merged = ArrayList<GridCell>()
        val cells = grid.cells.sortedWith(compareBy({ it.c0 }, { it.bx[1] }))
        for (c0 in cells) {
            val c = GridCell(map[c0.r0], c0.c0, map[c0.r1], c0.c1, c0.text, c0.bx.copyOf())
            val m = merged.firstOrNull { it.c0 == c.c0 && it.r0 <= c.r1 && c.r0 <= it.r1 }
            if (m != null) {
                if (c.text.isNotEmpty()) {
                    if (m.text.isNotEmpty()) m.text += " "
                    m.text += c.text
                }
                m.r0 = min(m.r0, c.r0); m.r1 = max(m.r1, c.r1); m.c1 = max(m.c1, c.c1)
                m.bx = doubleArrayOf(min(m.bx[0], c.bx[0]), min(m.bx[1], c.bx[1]), max(m.bx[2], c.bx[2]), max(m.bx[3], c.bx[3]))
            } else {
                merged.add(c)
            }
        }
        merged.sortWith(compareBy({ it.r0 }, { it.c0 }))
        grid.cells = merged
        grid.headRows = grid.headRows.map { map[it] }.distinct().toMutableList()
        grid.nRows = map[grid.nRows - 1] + 1
    }

    fun isToc(grid: Grid): Boolean {
        if (grid.nCols > 3) return false
        val rows = Array(grid.nRows) { ArrayList<Pair<Int, String>>() }
        for (c in grid.cells) {
            val t = c.text.trim()
            if (t.isNotEmpty()) rows[c.r0].add(Pair(c.c0, t))
        }
        val nonEmpty = rows.filter { it.isNotEmpty() }
        var hits = 0
        val arabic = ArrayList<Int>()
        for (r in nonEmpty) {
            val last = r.maxByOrNull { it.first }!!.second
            val roman = last.length <= 7 && last.all { "ivxlcdmIVXLCDM".contains(it) }
            val num = last.length <= 4 && last.all { it in '0'..'9' }
            if (r.size >= 2 && (roman || num)) {
                hits++
                if (num) arabic.add(last.toIntOrNull() ?: 0)
            }
        }
        val rising = arabic.zipWithNext().count { (a, b) -> b < a } <= arabic.size / 10
        return hits >= 3 && hits * 5 >= nonEmpty.size * 3 && rising
    }

    fun isProse(grid: Grid): Boolean {
        fun words(t: String) = t.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
        val cells = grid.cells.filter { it.text.trim().isNotEmpty() }
        if (cells.size < 6) return false
        val wc = cells.map { words(it.text) }.sorted()
        if (wc[wc.size / 2] < 4) return false
        val numeric = cells.count { words(it.text) <= 3 && it.text.any { c -> c in '0'..'9' } }
        if (numeric * 10 >= cells.size * 3) return false
        val cols = HashMap<Int, MutableList<GridCell>>()
        for (c in cells) if (c.c0 == c.c1) cols.getOrPut(c.c0) { ArrayList() }.add(c)
        var pairs = 0
        var flow = 0
        for (col in cols.values) {
            col.sortBy { it.r0 }
            for (w in col.zipWithNext()) {
                if (w.second.r0 > w.first.r1 + 2) continue
                pairs++
                val up = w.first.text.trimEnd()
                val open = up.isNotEmpty() && up.last() !in ".!?:;"
                val lower = w.second.text.trimStart().firstOrNull()?.let { Character.isLowerCase(it.code) } ?: false
                if (open && lower) flow++
            }
        }
        return pairs >= 3 && flow * 10 >= pairs * 4
    }

    fun isChart(grid: Grid): Boolean {
        val slots = grid.nRows * grid.nCols
        if (slots == 0) return false
        fun parse(t: String): Double? {
            val s = t.trim().trimEnd('%').replace(",", "")
            if (s.isEmpty() || !s.all { it in '0'..'9' || it == '.' || it == '-' || it == '+' }) return null
            return s.toDoubleOrNull()
        }
        var filled = 0
        var nonempty = 0
        var numeric = 0
        val cols = HashMap<Int, MutableList<Pair<Int, Double>>>()
        val flow = ArrayList<Pair<Pair<Int, Int>, Double>>()
        for (c in grid.cells) {
            if (c.text.trim().isEmpty()) continue
            nonempty++
            filled += (c.r1 - c.r0 + 1) * (c.c1 - c.c0 + 1)
            val v = parse(c.text)
            if (v != null) {
                numeric++
                if (c.c0 == c.c1) cols.getOrPut(c.c0) { ArrayList() }.add(Pair(c.r0, v))
                flow.add(Pair(Pair(c.r0, c.c0), v))
            }
        }
        if (filled * 2 >= slots || numeric * 2 < nonempty) return false
        fun stepped(vs: List<Double>): Boolean {
            if (vs.size < 3) return false
            val d = vs.zipWithNext().map { (a, b) -> b - a }
            return d[0] != 0.0 && d.all { kotlin.math.abs(it - d[0]) <= 1e-6 * max(kotlin.math.abs(d[0]), 1.0) }
        }
        flow.sortWith(compareBy({ it.first.first }, { it.first.second }))
        if (stepped(flow.map { it.second })) return true
        return cols.values.any { vs ->
            vs.sortBy { it.first }
            stepped(vs.map { it.second })
        }
    }

    private fun escapeHtml(t: String): String = buildString {
        for (ch in t) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#x27;")
            else -> append(ch)
        }
    }

    fun toHtml(grid: Grid): String {
        val at = HashMap<Pair<Int, Int>, Int>()
        val taken = HashSet<Pair<Int, Int>>()
        for ((k, c) in grid.cells.withIndex()) {
            at[Pair(c.r0, c.c0)] = k
            for (r in c.r0..c.r1) for (q in c.c0..c.c1) taken.add(Pair(r, q))
        }
        val out = ArrayList<String>()
        out.add("<table>")
        for (r in 0 until grid.nRows) {
            val tag = if (r in grid.headRows) "th" else "td"
            val tds = StringBuilder()
            var q = 0
            while (q < grid.nCols) {
                val k = at[Pair(r, q)]
                if (k != null) {
                    val c = grid.cells[k]
                    val attr = StringBuilder()
                    if (c.r1 > r) attr.append(" rowspan=\"${c.r1 - r + 1}\"")
                    if (c.c1 > q) attr.append(" colspan=\"${c.c1 - q + 1}\"")
                    tds.append("<$tag$attr>${escapeHtml(c.text)}</$tag>")
                    q = c.c1 + 1
                } else if (Pair(r, q) in taken) {
                    q++
                } else {
                    tds.append("<$tag></$tag>")
                    q++
                }
            }
            out.add("<tr>$tds</tr>")
        }
        out.add("</table>")
        return out.joinToString("\n")
    }

    /** Markdown rendering: pipe table when no spans and at most one header row, HTML otherwise. */
    fun toMarkdown(grid: Grid): String {
        val spans = grid.cells.any { it.r1 > it.r0 || it.c1 > it.c0 }
        if (spans || grid.headRows.size > 1) return toHtml(grid)
        val at = HashMap<Pair<Int, Int>, GridCell>()
        for (c in grid.cells) at[Pair(c.r0, c.c0)] = c
        fun cellText(r: Int, q: Int): String =
            (at[Pair(r, q)]?.text ?: "").replace("|", "\\|").replace("\n", " ").trim()
        val sb = StringBuilder()
        val headerR = if (grid.headRows.contains(0)) 0 else -1
        if (headerR == 0) {
            sb.append("| ").append((0 until grid.nCols).joinToString(" | ") { cellText(0, it) }).append(" |\n")
            sb.append("|").append(" --- |".repeat(grid.nCols)).append("\n")
            for (r in 1 until grid.nRows) {
                sb.append("| ").append((0 until grid.nCols).joinToString(" | ") { cellText(r, it) }).append(" |\n")
            }
        } else {
            sb.append("|").append("  |".repeat(grid.nCols)).append("\n")
            sb.append("|").append(" --- |".repeat(grid.nCols)).append("\n")
            for (r in 0 until grid.nRows) {
                sb.append("| ").append((0 until grid.nCols).joinToString(" | ") { cellText(r, it) }).append(" |\n")
            }
        }
        return sb.toString().trimEnd()
    }
}

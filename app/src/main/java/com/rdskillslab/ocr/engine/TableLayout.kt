package com.rdskillslab.ocr.engine

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * TableNet layout orchestration for OCR pages.
 * Kotlin port of LiteParse `table_model/mod.rs` (run_page_framed, OCR path) with a
 * row/column-clustering approximation of LiteParse's projection signals.
 */
object TableLayout {

    const val MAX_UNITS = 1500

    val BLOCK_CLASSES = arrayOf(
        "Text", "Heading", "Title", "PageHeader", "PageFooter", "List", "Table",
        "Caption", "Footnote", "Formula", "Code", "FigureText", "KeyValue",
    )

    data class Result(
        val markdown: String,
        val blocks: List<OcrBlock>,
        val tableCount: Int,
        val stats: String = "",
    )

    private data class Region(
        val bbox: DoubleArray,
        val text: String,
        val cls: Int,
        val isTable: Boolean,
    )

    fun analyze(
        lines: List<OcriaEngine.Line>,
        gray: GrayImage,
        dpi: Float,
        net: TableNet,
        keepFurniture: Boolean,
        mathRead: ((List<FloatArray>) -> List<Pair<String, Float>>)? = null,
    ): Result {
        val n = lines.size
        if (n < 2 || n > MAX_UNITS) return Result("", emptyList(), 0, "skipped: n=$n")
        if (lines.sumOf { it.text.length } < 20) return Result("", emptyList(), 0, "skipped: <20 chars")

        val scale = dpi / 72f // pixels per point
        val toPt = 72f / dpi
        val units = ArrayList<DUnit>(n)
        val funits = ArrayList<FUnit>(n)
        val words = ArrayList<List<TableDecode.TWord>>(n)
        val extents = lines.map { OcriaDetPost.extent(it.quad) }
        for (i in 0 until n) {
            val e = extents[i]
            val bx = doubleArrayOf(
                (e[0] * toPt).toDouble(), (e[1] * toPt).toDouble(),
                (e[2] * toPt).toDouble(), (e[3] * toPt).toDouble(),
            )
            val h = (bx[3] - bx[1]) / 1.4
            units.add(DUnit(bx, lines[i].text, h))
            words.add(lines[i].words.map { TableDecode.TWord(it.bbox[0] * toPt.toDouble(), it.bbox[2] * toPt.toDouble(), it.text) })
        }
        val proj = approxProj(units, lines)
        for (i in 0 until n) {
            val b = units[i].bx
            funits.add(
                FUnit(
                    bx = floatArrayOf(b[0].toFloat(), b[1].toFloat(), b[2].toFloat(), b[3].toFloat()),
                    pbox = floatArrayOf(b[0].toFloat(), b[1].toFloat(), b[2].toFloat(), b[3].toFloat()),
                    text = units[i].text,
                    h = units[i].h.toFloat(),
                    bold = null,
                    proj = proj[i],
                ),
            )
        }
        val whPt = Pair(gray.width * toPt, gray.height * toPt)
        val (rules, pageImg) = TableFeatures.processRaster(gray.pixels, gray.width, gray.height, scale, withRules = true, withImg = true)
        val feats = TableFeatures.unitFeatures(funits, whPt, rules)
        val pboxes = funits.map { it.pbox }
        val pairf = if (rules != null) TableFeatures.pairRuleFeatures(pboxes, rules) else FloatArray(n * n * 2)
        val logits = net.forward(feats, pairf, n, pageImg, pboxes)

        // ---- tables
        val opt = DecodeOptions()
        val tables = ArrayList<Triple<Grid, DoubleArray, Set<Int>>>()
        val tableUnits = HashSet<Int>()
        val rawGroups = TableDecode.decodeTables(units, logits, opt)
        var rejCols = 0; var rejToc = 0; var rejChart = 0; var rejProse = 0; var gridErr = 0
        var firstErr: String? = null
        var maxNode0 = Float.NEGATIVE_INFINITY
        for (i in 0 until n) maxNode0 = max(maxNode0, logits.node(i, 0))
        for (g0 in rawGroups) {
            if (g0.size < 2) continue
            val decodedRes = runCatching {
                var grid = TableDecode.decodeGrid(units, g0, logits, opt)
                var ruled = false
                if (rules != null) {
                    val lat = runCatching { TableDecode.lattice(grid, rules.h, rules.v, units, words, g0) }.getOrNull()
                    if (lat != null) {
                        grid = lat
                        ruled = true
                    } else {
                        runCatching { TableDecode.mergeUnruledRows(grid, rules.h) }
                    }
                }
                Pair(grid, ruled)
            }
            val decoded = decodedRes.getOrNull()
            if (decoded == null) {
                gridErr++
                if (firstErr == null) {
                    val e = decodedRes.exceptionOrNull()
                    val frame = e?.stackTrace?.firstOrNull { it.className.startsWith("com.rdskillslab") }
                    firstErr = "${e?.javaClass?.simpleName}: ${e?.message}" +
                        (if (frame != null) " @ ${frame.fileName}:${frame.lineNumber}" else "")
                }
                continue
            }
            val (grid, ruled) = decoded
            if (grid.nCols < 2) { rejCols++; continue }
            if (!ruled && TableDecode.isToc(grid)) { rejToc++; continue }
            if (TableDecode.isChart(grid)) { rejChart++; continue }
            if (TableDecode.isProse(grid)) { rejProse++; continue }
            val bbox = TableDecode.bboxOf(units, g0)
            tables.add(Triple(grid, bbox, g0.toHashSet()))
            tableUnits.addAll(g0)
        }
        val stats = "layout: $n units · node0 max ${"%.2f".format(maxNode0)} · ${rawGroups.size} groups → ${tables.size} tables" +
            (if (rejCols + rejToc + rejChart + rejProse + gridErr > 0)
                " (rej: $rejCols cols, $rejToc toc, $rejChart chart, $rejProse prose, $gridErr err)" else "") +
            " · rules ${rules?.h?.size ?: 0}h/${rules?.v?.size ?: 0}v" +
            (if (firstErr != null) " · ERR $firstErr" else "")

        // ---- layout blocks (same_block head, pair channel 4)
        val regions = ArrayList<Region>()
        for ((grid, bbox, _) in tables) {
            regions.add(Region(bbox, TableDecode.toMarkdown(grid), 6, true))
        }
        val ocrBlocks = ArrayList<OcrBlock>()
        if (logits.nPair == 5 && logits.nCls > 0) {
            val keep = (0 until n).toList()
            for (g in blockGroups(logits, keep)) {
                for (part0 in splitAtGaps(g, units)) {
                    for (part in splitParagraphs(part0, units, logits)) {
                        val filtered = part.filter { it !in tableUnits }
                        if (filtered.isEmpty()) continue
                        val cls = classOf(filtered, logits)
                        val boxes = filtered.map { units[it].bx }
                        var text = TableDecode.readingOrder(boxes).joinToString(" ") { units[filtered[it]].text }
                        if (cls == 9 && mathRead != null) {
                            formulaText(filtered, units, scale, mathRead)?.let { text = it }
                        }
                        val bbox = TableDecode.bboxOf(units, filtered)
                        regions.add(Region(bbox, text, cls, false))
                        ocrBlocks.add(
                            OcrBlock(
                                label = BLOCK_CLASSES.getOrElse(cls) { "Text" },
                                bbox = listOf(
                                    (bbox[0] * scale).toFloat(), (bbox[1] * scale).toFloat(),
                                    (bbox[2] * scale).toFloat(), (bbox[3] * scale).toFloat(),
                                ),
                                text = text,
                            ),
                        )
                    }
                }
            }
        }
        val order = TableDecode.readingOrder(regions.map { it.bbox })
        val md = StringBuilder()
        for (k in order) {
            val r = regions[k]
            val piece = renderRegion(r, keepFurniture) ?: continue
            if (md.isNotEmpty()) md.append("\n\n")
            md.append(piece)
        }
        return Result(md.toString(), ocrBlocks, tables.size, "$stats · ${ocrBlocks.size} blocks")
    }

    /** Minimum mean token confidence to accept a MathReader result (mirrors MathReader.MATH_MIN_CONF). */
    private const val MATH_CONF = 0.9f

    /**
     * Recognize a Formula-class block with the Indra math reader. [idx] are unit indices in
     * reading order; their point boxes are scaled to work-frame pixels for the recognizer.
     * Confident math lines become display equations ($$…$$); other lines keep their OCRia text.
     */
    internal fun formulaText(
        idx: List<Int>,
        units: List<DUnit>,
        scale: Float,
        mathRead: (List<FloatArray>) -> List<Pair<String, Float>>,
    ): String? {
        if (idx.isEmpty()) return null
        val order = TableDecode.readingOrder(idx.map { units[it].bx })
        val ordered = order.map { idx[it] }
        val boxesPx = ordered.map { i ->
            val b = units[i].bx
            floatArrayOf((b[0] * scale).toFloat(), (b[1] * scale).toFloat(), (b[2] * scale).toFloat(), (b[3] * scale).toFloat())
        }
        val res = runCatching { mathRead(boxesPx) }.getOrNull() ?: return null
        val sb = StringBuilder()
        var anyMath = false
        for (k in ordered.indices) {
            val (text, conf) = res.getOrElse(k) { "" to 0f }
            val piece = if ('$' in text && conf >= MATH_CONF) {
                anyMath = true
                toDisplayMath(text)
            } else {
                units[ordered[k]].text
            }
            if (piece.isBlank()) continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(piece)
        }
        return if (anyMath) sb.toString().trim().ifEmpty { null } else null
    }

    /** Collapse the inline `$…$` segments of a detokenized math string into one display equation. */
    internal fun toDisplayMath(text: String): String {
        val parts = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            if (text[i] == '$') {
                val close = text.indexOf('$', i + 1)
                if (close > i) {
                    val inner = text.substring(i + 1, close).trim()
                    if (inner.isNotEmpty()) parts.add(inner)
                    i = close + 1
                    continue
                }
            }
            i++
        }
        return if (parts.isEmpty()) text.trim() else "$$" + parts.joinToString(" ") + "$$"
    }

    private fun renderRegion(r: Region, keepFurniture: Boolean): String? {
        if (r.isTable) return r.text
        val t = r.text.trim()
        if (t.isEmpty()) return null
        return when (r.cls) {
            1 -> "## $t"
            2 -> "# $t"
            3, 4 -> if (keepFurniture) t else null
            7 -> "*$t*"
            10 -> "```\n$t\n```"
            else -> t
        }
    }

    private fun classOf(g: List<Int>, l: TLogits): Int {
        val c = l.nCls
        val sum = FloatArray(c)
        for (i in g) for (k in 0 until c) sum[k] += l.cls!![i * c + k]
        var best = 0
        for (k in 1 until c) if (sum[k] > sum[best]) best = k
        return best
    }

    /** Connected components of positive same_block links, then average linkage inside each. */
    private fun blockGroups(l: TLogits, keep: List<Int>): List<List<Int>> {
        val n = l.n
        val m = keep.size
        val parent = IntArray(m) { it }
        fun root(k0: Int): Int {
            var k = k0
            while (parent[k] != k) {
                parent[k] = parent[parent[k]]
                k = parent[k]
            }
            return k
        }
        for (a in 0 until m) {
            for (b in a + 1 until m) {
                if (l.pair(4, keep[a], keep[b]) > 0f) {
                    val ra = root(a); val rb = root(b)
                    if (ra != rb) parent[ra] = rb
                }
            }
        }
        val comps = java.util.TreeMap<Int, MutableList<Int>>()
        for (a in 0 until m) comps.getOrPut(root(a)) { ArrayList() }.add(a)
        val out = ArrayList<List<Int>>()
        for ((_, c) in comps) {
            val k = c.size
            val p = DoubleArray(k * k)
            for (x in 0 until k) for (y in 0 until k) {
                p[x * k + y] = l.pair(4, keep[c[x]], keep[c[y]]).toDouble()
            }
            for (g in TableDecode.avgLink(p, k, 0.0)) out.add(g.map { keep[c[it]] })
        }
        return out
    }

    private fun splitAtGaps(g: List<Int>, units: List<DUnit>): List<List<Int>> {
        if (g.isEmpty()) return listOf(g)
        val hs = g.map { units[it].bx[3] - units[it].bx[1] }.sorted()
        val gap = max(1.0, hs[hs.size / 2])
        val byX = g.sortedBy { units[it].bx[0] }
        val parts = ArrayList<MutableList<Int>>()
        var right = Double.NEGATIVE_INFINITY
        for (i in byX) {
            val p = units[i].bx
            if (parts.isEmpty() || p[0] - right > gap) parts.add(ArrayList())
            parts.last().add(i)
            right = max(right, p[2])
        }
        return parts
    }

    private fun splitParagraphs(g: List<Int>, units: List<DUnit>, l: TLogits): List<List<Int>> {
        val c = l.nCls
        if (g.size < 2 || c < 3) return listOf(g)
        val byY = g.sortedBy { (units[it].bx[1] + units[it].bx[3]) / 2.0 }
        val lineY0 = ArrayList<Double>()
        val lineY1 = ArrayList<Double>()
        val lineKs = ArrayList<MutableList<Int>>()
        for (i in byY) {
            val p = units[i].bx
            val last = lineY0.lastIndex
            if (last >= 0 && min(lineY1[last], p[3]) - max(lineY0[last], p[1]) > 0.5 * min(lineY1[last] - lineY0[last], p[3] - p[1])) {
                lineY0[last] = min(lineY0[last], p[1])
                lineY1[last] = max(lineY1[last], p[3])
                lineKs[last].add(i)
            } else {
                lineY0.add(p[1]); lineY1.add(p[3]); lineKs.add(mutableListOf(i))
            }
        }
        if (lineY0.size < 2) return listOf(g)
        val hs = lineY0.indices.map { lineY1[it] - lineY0[it] }.sorted()
        val lineH = max(1.0, hs[hs.size / 2])
        fun headingish(line: List<Int>): Boolean {
            var head = 0f
            var all = 0f
            for (i in line) {
                val row = l.cls!!
                var m = Float.NEGATIVE_INFINITY
                for (k in 0 until c) m = max(m, row[i * c + k])
                var z = 0f
                val e = FloatArray(c)
                for (k in 0 until c) {
                    e[k] = exp((row[i * c + k] - m).toDouble()).toFloat()
                    z += e[k]
                }
                val nChars = max(1, units[i].text.count { !Character.isWhitespace(it) }).toFloat()
                head += nChars * (e[1] + e[2]) / z
                all += nChars
            }
            return head * 2f > all
        }
        val parts = ArrayList<MutableList<Int>>()
        parts.add(lineKs[0].toMutableList())
        for (k in 1 until lineY0.size) {
            val gap = lineY0[k] - lineY1[k - 1]
            if (gap > lineH || headingish(lineKs[k]) != headingish(lineKs[k - 1])) parts.add(ArrayList())
            parts.last().addAll(lineKs[k])
        }
        return parts
    }

    /**
     * Approximation of LiteParse's grid-projection signals for OCR pages:
     * rows by vertical centre proximity, blocks by large row gaps, leaf = row index in block,
     * lc/rc/cc = counts of left/right/centre-aligned units in other rows, snap = dominant anchor.
     */
    private fun approxProj(units: List<DUnit>, lines: List<OcriaEngine.Line>): List<TProj> {
        val n = units.size
        val hm = TableDecode.medianH(units, units.indices)
        val cy = DoubleArray(n) { (units[it].bx[1] + units[it].bx[3]) / 2.0 }
        val order = (0 until n).sortedBy { cy[it] }
        val rowOf = IntArray(n)
        val rowCy = ArrayList<Double>()
        for (i in order) {
            var placed = false
            for (r in rowCy.indices.reversed()) {
                if (abs(cy[i] - rowCy[r]) < 0.5 * max(units[i].h, hm)) {
                    rowOf[i] = r
                    placed = true
                    break
                }
            }
            if (!placed) {
                rowCy.add(cy[i])
                rowOf[i] = rowCy.size - 1
            }
        }
        // rows sorted by y already (order); blocks by gaps between consecutive row bands
        val rowY0 = DoubleArray(rowCy.size) { Double.POSITIVE_INFINITY }
        val rowY1 = DoubleArray(rowCy.size) { Double.NEGATIVE_INFINITY }
        for (i in 0 until n) {
            val r = rowOf[i]
            rowY0[r] = min(rowY0[r], units[i].bx[1])
            rowY1[r] = max(rowY1[r], units[i].bx[3])
        }
        val blockOf = IntArray(rowCy.size)
        val leafOf = IntArray(rowCy.size)
        var block = 0
        var leaf = 0
        for (r in rowCy.indices) {
            if (r > 0 && rowY0[r] - rowY1[r - 1] > 2.0 * hm) {
                block++
                leaf = 0
            }
            blockOf[r] = block
            leafOf[r] = leaf
            leaf++
        }
        val tol = 0.35 * hm
        val out = ArrayList<TProj>(n)
        for (i in 0 until n) {
            val b = units[i].bx
            val cx = (b[0] + b[2]) / 2.0
            var lc = 0f; var rc = 0f; var cc = 0f
            for (j in 0 until n) {
                if (j == i || rowOf[j] == rowOf[i]) continue
                val bj = units[j].bx
                // same column region: horizontal extents overlap or nearly touch
                if (min(b[2], bj[2]) - max(b[0], bj[0]) < -hm) continue
                if (abs(bj[0] - b[0]) < tol) lc++
                if (abs(bj[2] - b[2]) < tol) rc++
                if (abs((bj[0] + bj[2]) / 2.0 - cx) < tol) cc++
            }
            var snap = ' '
            val best = max(lc, max(rc, cc))
            if (best >= 2f) {
                snap = when (best) {
                    lc -> 'L'
                    rc -> 'R'
                    else -> 'C'
                }
            }
            val featText = if (lines[i].faint) "x".repeat(lines[i].text.length) else null
            out.add(
                TProj(
                    featText = featText,
                    flow = 0f,
                    lc = lc, rc = rc, cc = cc,
                    snap = snap,
                    block = blockOf[rowOf[i]].toFloat(),
                    leaf = leafOf[rowOf[i]].toFloat(),
                ),
            )
        }
        return out
    }
}

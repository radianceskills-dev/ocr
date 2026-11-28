package com.rdskillslab.ocr.engine

import kotlin.math.max
import kotlin.math.min

data class OcrBlock(
    val label: String,
    val bbox: List<Float>,
    val text: String,
)

object LayoutPost {
    private val HEADER = OrderPost.BLOCK_CLASSES.indexOf("Page-Header")
    private val FOOTER = OrderPost.BLOCK_CLASSES.indexOf("Page-Footer")
    private val SECTION = OrderPost.BLOCK_CLASSES.indexOf("Section-Header")
    private val LIST = OrderPost.BLOCK_CLASSES.indexOf("List-Group")
    private val TABLE = OrderPost.BLOCK_CLASSES.indexOf("Table")

    private val WHOLE_MATH = Regex("""^\$[^$]+\$$""")
    private val ITEM_REGEX = Regex("""^\s*([•\-–▪◦*·→]|\(?\d{1,3}[.)]|\(?[a-zA-Z][.)])(\s|$)""")

    private fun isCjk(c: Char): Boolean {
        val o = c.code
        return (o in 0x3000..0x30FF) ||
            (o in 0x3400..0x9FFF) ||
            (o in 0xF900..0xFAFF) ||
            (o in 0xFF00..0xFFEF)
    }

    fun joinLines(texts: List<String>): String {
        var out = ""
        for (raw in texts) {
            val t = raw.trim()
            if (t.isEmpty()) continue
            if (out.length > 1 && out.endsWith('-') && out[out.length - 2].isLetter() &&
                t[0].isLetter() && t[0].isLowerCase()
            ) {
                out = out.dropLast(1) + t
            } else if (out.isNotEmpty() && isCjk(out.last()) && isCjk(t.first())) {
                out += t
            } else {
                out = if (out.isNotEmpty()) "$out $t" else t
            }
        }
        return out
    }

    fun splitBlocks(order: IntArray, same: FloatArray, n: Int): List<List<Int>> {
        val blocks = ArrayList<MutableList<Int>>()
        for (i in order) {
            val last = blocks.lastOrNull()
            if (last != null && same[last.last() * n + i] > 0f) {
                last.add(i)
            } else {
                blocks.add(mutableListOf(i))
            }
        }
        return blocks
    }

    private fun escapeHtml(text: String): String {
        val sb = StringBuilder(text.length)
        for (c in text) {
            when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun tableRows(boxes: List<FloatArray>): List<List<Int>> {
        val cy = FloatArray(boxes.size) { 0.5f * (boxes[it][1] + boxes[it][3]) }
        val h = OrderPost.median(FloatArray(boxes.size) { boxes[it][3] - boxes[it][1] })
        val rows = ArrayList<MutableList<Int>>()
        for (i in boxes.indices.sortedBy { cy[it] }) {
            val last = rows.lastOrNull()
            if (last != null) {
                val meanCy = last.map { cy[it] }.average().toFloat()
                if (kotlin.math.abs(cy[i] - meanCy) < 0.5f * h) {
                    last.add(i)
                    continue
                }
            }
            rows.add(mutableListOf(i))
        }
        return rows.map { r -> r.sortedBy { boxes[it][0] } }
    }

    private fun mergeWrapped(rows: List<List<Int>>, boxes: List<FloatArray>): List<List<Int>> {
        if (rows.size < 3) return rows
        val h = OrderPost.median(FloatArray(boxes.size) { boxes[it][3] - boxes[it][1] })
        val gaps = FloatArray(rows.size - 1) { ri ->
            val curMaxBot = rows[ri].maxOf { boxes[it][3] }
            val nxtMinTop = rows[ri + 1].minOf { boxes[it][1] }
            nxtMinTop - curMaxBot
        }
        val med = OrderPost.median(gaps)
        val out = ArrayList<MutableList<Int>>()
        out.add(rows[0].toMutableList())
        var prev = rows[0]
        for (ri in 1 until rows.size) {
            val g = gaps[ri - 1]
            val r = rows[ri]
            if (g < 0.5f * med && g < 0.6f * h && r.size < prev.size) {
                out.last().addAll(r)
            } else {
                out.add(r.toMutableList())
            }
            prev = r
        }
        return out
    }

    fun tableHtml(boxes: List<FloatArray>, texts: List<String>): String {
        if (boxes.isEmpty()) return ""
        var rows = tableRows(boxes)
        val spanX = boxes.maxOf { it[2] } - boxes.minOf { it[0] }
        if (rows.size > 2 && rows[0].size == 1 && rows.maxOf { it.size } > 1 &&
            (boxes[rows[0][0]][2] - boxes[rows[0][0]][0]) > 0.6f * spanX
        ) {
            val skip = rows[0][0]
            val keepBoxes = boxes.filterIndexed { idx, _ -> idx != skip }
            val keepTexts = texts.filterIndexed { idx, _ -> idx != skip }
            return texts[skip] + "\n\n" + tableHtml(keepBoxes, keepTexts)
        }
        val width = rows.maxOf { it.size }
        val full = rows.filter { it.size == width }
        rows = mergeWrapped(rows, boxes)
        val bands = Array(width) { c ->
            val lefts = FloatArray(full.size) { boxes[full[it][c]][0] }
            val rights = FloatArray(full.size) { boxes[full[it][c]][2] }
            OrderPost.median(lefts) to OrderPost.median(rights)
        }
        val edges = FloatArray(width + 1)
        edges[0] = Float.NEGATIVE_INFINITY
        for (c in 0 until width - 1) {
            edges[c + 1] = 0.5f * (bands[c].second + bands[c + 1].first)
        }
        edges[width] = Float.POSITIVE_INFINITY

        fun findBand(x: Float): Int {
            var idx = 0
            for (c in 0 until width) {
                if (x >= edges[c] && x < edges[c + 1]) return c
                if (x >= edges[c]) idx = c
            }
            return idx
        }

        val out = ArrayList<String>()
        out.add("<table>")
        for ((ri, r) in rows.withIndex()) {
            val tag = if (ri == 0 && rows.size > 1) "th" else "td"
            val cells = HashMap<Int, Pair<Int, String>>()
            for (k in r.sortedWith(compareBy({ boxes[it][1] }, { boxes[it][0] }))) {
                val x0 = boxes[k][0]
                val x1 = boxes[k][2]
                val first = max(0, findBand(x0))
                val last = min(width - 1, findBand(x1))
                val span = (first..last).filter { c ->
                    min(x1, bands[c].second) - max(x0, bands[c].first) >
                        0.5f * (bands[c].second - bands[c].first)
                }.ifEmpty { listOf(min(first, width - 1)) }
                val c0 = span[0]
                val prev = cells[c0]
                val text = if (prev == null) texts[k] else "${prev.second} ${texts[k]}"
                val colSpan = if (prev == null) span.size else max(prev.first, span.size)
                cells[c0] = colSpan to text
            }
            val tds = StringBuilder()
            var c = 0
            while (c < width) {
                val cell = cells[c]
                if (cell != null) {
                    val (n, text) = cell
                    val attr = if (n > 1) " colspan=\"$n\"" else ""
                    tds.append("<$tag$attr>${escapeHtml(text)}</$tag>")
                    c += n
                } else {
                    tds.append("<$tag></$tag>")
                    c += 1
                }
            }
            out.add("<tr>$tds</tr>")
        }
        out.add("</table>")
        return out.joinToString("\n")
    }

    fun pageBlocks(
        boxes: List<FloatArray>,
        texts: List<String>,
        order: IntArray,
        clsLogits: FloatArray,
        same: FloatArray,
        n: Int,
        numClasses: Int,
    ): List<OcrBlock> {
        val out = ArrayList<OcrBlock>()
        for (blk in splitBlocks(order, same, n)) {
            val sums = FloatArray(numClasses)
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            for (i in blk) {
                val b = boxes[i]
                minX = min(minX, b[0])
                minY = min(minY, b[1])
                maxX = max(maxX, b[2])
                maxY = max(maxY, b[3])
                val off = i * numClasses
                for (c in 0 until numClasses) sums[c] += clsLogits[off + c]
            }
            val clsId = sums.indices.maxByOrNull { sums[it] } ?: 0
            out.add(
                OcrBlock(
                    label = OrderPost.BLOCK_CLASSES.getOrElse(clsId) { "Text" },
                    bbox = listOf(minX, minY, maxX, maxY),
                    text = blk.joinToString("\n") { texts[it] },
                )
            )
        }
        return out
    }

    fun pageMarkdown(
        boxes: List<FloatArray>,
        texts: List<String>,
        order: IntArray,
        clsLogits: FloatArray,
        same: FloatArray,
        n: Int,
        numClasses: Int,
        keepFurniture: Boolean = false,
        cells: Map<Int, List<Pair<FloatArray, String>>>? = null,
        pictures: List<FloatArray>? = null,
        tableOverrides: Map<Int, String> = emptyMap(),
    ): String {
        val parts = ArrayList<String>()
        val partBoxes = ArrayList<FloatArray>()

        for (blk in splitBlocks(order, same, n)) {
            val sums = FloatArray(numClasses)
            for (i in blk) {
                val off = i * numClasses
                for (c in 0 until numClasses) sums[c] += clsLogits[off + c]
            }
            val clsId = sums.indices.maxByOrNull { sums[it] } ?: 0
            val textsB = blk.map { texts[it] }
            if ((clsId == HEADER || clsId == FOOTER) && !keepFurniture) continue

            val prevSize = parts.size
            if (textsB.all { WHOLE_MATH.matches(it.trim()) }) {
                parts.add(textsB.joinToString("\n") { "$$" + it.trim().drop(1).dropLast(1) + "$$" })
            } else if (clsId == SECTION) {
                parts.add("## " + joinLines(textsB))
            } else if (clsId == TABLE && blk.size > 1) {
                val override = tableOverrides[blk.min()]
                if (override != null) {
                    parts.add(override)
                } else {
                val cb = ArrayList<FloatArray>()
                val ct = ArrayList<String>()
                for (i in blk) {
                    val lineCells = cells?.get(i)
                    if (lineCells != null && lineCells.isNotEmpty()) {
                        for ((bx, tx) in lineCells) {
                            cb.add(bx)
                            ct.add(tx)
                        }
                    } else {
                        cb.add(boxes[i])
                        ct.add(texts[i])
                    }
                }
                parts.add(tableHtml(cb, ct))
                }
            } else if (clsId == LIST) {
                val items = ArrayList<MutableList<String>>()
                for (t in textsB) {
                    if (items.isEmpty() || ITEM_REGEX.containsMatchIn(t)) {
                        items.add(mutableListOf(t))
                    } else {
                        items.last().add(t)
                    }
                }
                parts.add(items.joinToString("\n") { joinLines(it) })
            } else {
                parts.add(joinLines(textsB))
            }

            if (parts.size > prevSize) {
                var minX = Float.POSITIVE_INFINITY
                var minY = Float.POSITIVE_INFINITY
                var maxX = Float.NEGATIVE_INFINITY
                var maxY = Float.NEGATIVE_INFINITY
                for (i in blk) {
                    val b = boxes[i]
                    minX = min(minX, b[0])
                    minY = min(minY, b[1])
                    maxX = max(maxX, b[2])
                    maxY = max(maxY, b[3])
                }
                partBoxes.add(floatArrayOf(minX, minY, maxX, maxY))
            }
        }

        if (!pictures.isNullOrEmpty()) {
            val slots = HashMap<Int, MutableList<String>>()
            for ((k, p) in pictures.withIndex()) {
                val cy = 0.5f * (p[1] + p[3])
                var at = parts.size
                for (j in partBoxes.indices) {
                    val pb = partBoxes[j]
                    if (0.5f * (pb[1] + pb[3]) > cy && min(p[2], pb[2]) > max(p[0], pb[0])) {
                        at = j
                        break
                    }
                }
                slots.getOrPut(at) { ArrayList() }.add("![](picture-$k)")
            }
            val merged = ArrayList<String>()
            for (j in 0..parts.size) {
                slots[j]?.let { merged.addAll(it) }
                if (j < parts.size) merged.add(parts[j])
            }
            return merged.filter { it.isNotEmpty() }.joinToString("\n\n")
        }
        return parts.filter { it.isNotEmpty() }.joinToString("\n\n")
    }
}

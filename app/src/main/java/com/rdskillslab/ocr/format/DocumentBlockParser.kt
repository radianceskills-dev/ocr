package com.rdskillslab.ocr.format

sealed interface InlineSpan {
    data class Text(val text: String) : InlineSpan
    data class Bold(val children: List<InlineSpan>) : InlineSpan
    data class Italic(val children: List<InlineSpan>) : InlineSpan
    data class Underline(val children: List<InlineSpan>) : InlineSpan
    data class Strike(val children: List<InlineSpan>) : InlineSpan
    data class Code(val code: String) : InlineSpan
    data class Superscript(val children: List<InlineSpan>) : InlineSpan
    data class Subscript(val children: List<InlineSpan>) : InlineSpan
    data class Math(val latex: String) : InlineSpan
    data class Link(val label: List<InlineSpan>, val url: String) : InlineSpan
}

data class TableCellAst(
    val spans: List<InlineSpan>,
    val isHeader: Boolean,
    val colSpan: Int = 1,
    val rowSpan: Int = 1,
)

data class TableRowAst(
    val cells: List<TableCellAst>,
)

data class ListItemAst(
    val marker: String,
    val spans: List<InlineSpan>,
)

sealed interface DocBlock {
    data class Heading(val level: Int, val spans: List<InlineSpan>) : DocBlock
    data class Paragraph(val spans: List<InlineSpan>) : DocBlock
    data class Table(val rows: List<TableRowAst>) : DocBlock
    data class MathBlock(val latex: String) : DocBlock
    data class CodeBlock(val language: String, val code: String) : DocBlock
    data class ListBlock(val ordered: Boolean, val items: List<ListItemAst>) : DocBlock
    data class Quote(val paragraphs: List<List<InlineSpan>>) : DocBlock
    data class Figure(val alt: String, val ref: String) : DocBlock
    data object Divider : DocBlock
}

object DocumentBlockParser {
    private val HEADING_MD = Regex("""^(#{1,6})\s+(.+?)\s*#*\s*$""")
    private val HR_MD = Regex("""^(\*{3,}|-{3,}|_{3,})\s*$""")
    private val IMG_MD = Regex("""^!\[([^\]]*)]\(([^)]+)\)\s*$""")
    private val LIST_UL_MD = Regex("""^\s*([•\-*▪◦·→])\s+(.*)$""")
    private val LIST_OL_MD = Regex("""^\s*(\(?[0-9]{1,3}[.)]|\(?[a-zA-Z][.)])\s+(.*)$""")
    private val TABLE_SEP_MD = Regex("""^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$""")
    private val HTML_HEADING = Regex("""^<h([1-6])\b[^>]*>(.*?)</h\1>\s*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HTML_HR = Regex("""^<hr\s*/?>\s*$""", RegexOption.IGNORE_CASE)
    private val HTML_IMG = Regex("""^<img\b([^>]*)>\s*$""", RegexOption.IGNORE_CASE)
    private val HTML_P = Regex("""^<p\b[^>]*>(.*?)</p>\s*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HTML_PRE = Regex("""^<pre\b[^>]*>(?:<code\b[^>]*>)?(.*?)(?:</code>)?</pre>\s*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    fun parse(input: String): List<DocBlock> {
        val text = input.replace("\r\n", "\n").replace("\r", "\n")
        val lines = text.split("\n")
        val blocks = ArrayList<DocBlock>()
        var i = 0

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            if (trimmed.isEmpty()) {
                i++
                continue
            }

            // 1. HTML Table block (can span 1 or many lines)
            if (trimmed.startsWith("<table", ignoreCase = true)) {
                val sb = StringBuilder()
                var j = i
                var closed = false
                while (j < lines.size) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(lines[j])
                    if (lines[j].contains("</table>", ignoreCase = true)) {
                        closed = true
                        j++
                        break
                    }
                    j++
                }
                if (closed) {
                    val parsed = parseHtmlTable(sb.toString())
                    if (parsed.rows.isNotEmpty()) blocks.add(parsed)
                    i = j
                    continue
                }
            }

            // 2. HTML <pre><code> block
            if (trimmed.startsWith("<pre", ignoreCase = true)) {
                val sb = StringBuilder()
                var j = i
                var closed = false
                while (j < lines.size) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(lines[j])
                    if (lines[j].contains("</pre>", ignoreCase = true)) {
                        closed = true
                        j++
                        break
                    }
                    j++
                }
                val match = if (closed) HTML_PRE.matchEntire(sb.toString().trim()) else null
                if (match != null) {
                    blocks.add(DocBlock.CodeBlock("", decodeEntities(stripTags(match.groupValues[1]))))
                    i = j
                    continue
                }
            }

            // 3. HTML <ul> or <ol> block
            if (trimmed.startsWith("<ul", ignoreCase = true) || trimmed.startsWith("<ol", ignoreCase = true)) {
                val ordered = trimmed.startsWith("<ol", ignoreCase = true)
                val endTag = if (ordered) "</ol>" else "</ul>"
                val sb = StringBuilder()
                var j = i
                var closed = false
                while (j < lines.size) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(lines[j])
                    if (lines[j].contains(endTag, ignoreCase = true)) {
                        closed = true
                        j++
                        break
                    }
                    j++
                }
                if (closed) {
                    val items = parseHtmlList(sb.toString(), ordered)
                    if (items.isNotEmpty()) blocks.add(DocBlock.ListBlock(ordered, items))
                    i = j
                    continue
                }
            }

            // 4. HTML <blockquote>
            if (trimmed.startsWith("<blockquote", ignoreCase = true)) {
                val sb = StringBuilder()
                var j = i
                var closed = false
                while (j < lines.size) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(lines[j])
                    if (lines[j].contains("</blockquote>", ignoreCase = true)) {
                        closed = true
                        j++
                        break
                    }
                    j++
                }
                if (closed) {
                    val inner = sb.toString()
                        .replace(Regex("^<blockquote\\b[^>]*>", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("</blockquote>\\s*$", RegexOption.IGNORE_CASE), "")
                        .trim()
                    blocks.add(DocBlock.Quote(listOf(parseInline(inner))))
                    i = j
                    continue
                }
            }

            // 5. Single-line HTML blocks (<h1-6>, <hr>, <img>, <p>)
            val hMatch = HTML_HEADING.matchEntire(trimmed)
            if (hMatch != null) {
                val lvl = hMatch.groupValues[1].toInt().coerceIn(1, 6)
                blocks.add(DocBlock.Heading(lvl, parseInline(hMatch.groupValues[2].trim())))
                i++
                continue
            }
            if (HTML_HR.matches(trimmed)) {
                blocks.add(DocBlock.Divider)
                i++
                continue
            }
            val imgHtmlMatch = HTML_IMG.matchEntire(trimmed)
            if (imgHtmlMatch != null) {
                val attrs = imgHtmlMatch.groupValues[1]
                val alt = extractAttr(attrs, "alt").orEmpty()
                val src = extractAttr(attrs, "src") ?: "figure"
                blocks.add(DocBlock.Figure(alt, src))
                i++
                continue
            }
            val pHtmlMatch = HTML_P.matchEntire(trimmed)
            if (pHtmlMatch != null) {
                blocks.add(DocBlock.Paragraph(parseInline(pHtmlMatch.groupValues[1].trim())))
                i++
                continue
            }

            // 6. Display math $$...$$
            if (trimmed.startsWith("$$")) {
                if (trimmed.length > 4 && trimmed.endsWith("$$")) {
                    blocks.add(DocBlock.MathBlock(trimmed.drop(2).dropLast(2).trim()))
                    i++
                    continue
                } else {
                    val sb = StringBuilder(trimmed.drop(2))
                    var j = i + 1
                    var foundEnd = false
                    while (j < lines.size) {
                        val lt = lines[j].trim()
                        if (lt.endsWith("$$")) {
                            if (lt.length > 2) {
                                if (sb.isNotEmpty()) sb.append('\n')
                                sb.append(lt.dropLast(2))
                            }
                            foundEnd = true
                            j++
                            break
                        } else {
                            if (sb.isNotEmpty()) sb.append('\n')
                            sb.append(lines[j])
                        }
                        j++
                    }
                    if (foundEnd) {
                        blocks.add(DocBlock.MathBlock(sb.toString().trim()))
                        i = j
                        continue
                    }
                }
            }

            // 7. Fenced code block ```
            if (trimmed.startsWith("```")) {
                val lang = trimmed.removePrefix("```").trim()
                val sb = StringBuilder()
                var j = i + 1
                while (j < lines.size && !lines[j].trim().startsWith("```")) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(lines[j])
                    j++
                }
                if (j < lines.size) j++
                blocks.add(DocBlock.CodeBlock(lang, sb.toString()))
                i = j
                continue
            }

            // 8. Markdown Heading
            val mdHeadingMatch = HEADING_MD.matchEntire(trimmed)
            if (mdHeadingMatch != null) {
                blocks.add(DocBlock.Heading(mdHeadingMatch.groupValues[1].length, parseInline(mdHeadingMatch.groupValues[2].trim())))
                i++
                continue
            }

            // 9. Horizontal rule
            if (HR_MD.matches(trimmed)) {
                blocks.add(DocBlock.Divider)
                i++
                continue
            }

            // 10. Figure placeholder ![](picture-0)
            val mdImgMatch = IMG_MD.matchEntire(trimmed)
            if (mdImgMatch != null) {
                blocks.add(DocBlock.Figure(mdImgMatch.groupValues[1], mdImgMatch.groupValues[2]))
                i++
                continue
            }

            // 11. Markdown pipe table
            if ('|' in trimmed && i + 1 < lines.size && TABLE_SEP_MD.matches(lines[i + 1].trim())) {
                val rows = ArrayList<TableRowAst>()
                val headerCells = splitPipeRow(trimmed).map { TableCellAst(parseInline(it), isHeader = true) }
                rows.add(TableRowAst(headerCells))
                var j = i + 2
                while (j < lines.size) {
                    val rt = lines[j].trim()
                    if (rt.isEmpty() || '|' !in rt) break
                    val bodyCells = splitPipeRow(rt).map { TableCellAst(parseInline(it), isHeader = false) }
                    rows.add(TableRowAst(bodyCells))
                    j++
                }
                blocks.add(DocBlock.Table(rows))
                i = j
                continue
            }

            // 12. Blockquote >
            if (trimmed.startsWith(">")) {
                val quoteLines = ArrayList<String>()
                var j = i
                while (j < lines.size && lines[j].trim().startsWith(">")) {
                    quoteLines.add(lines[j].trim().removePrefix(">").trimStart())
                    j++
                }
                blocks.add(DocBlock.Quote(listOf(parseInline(quoteLines.joinToString(" ")))))
                i = j
                continue
            }

            // 13. Markdown List
            if (LIST_UL_MD.matches(line) || LIST_OL_MD.matches(line)) {
                val isOrdered = LIST_OL_MD.matches(line)
                val items = ArrayList<ListItemAst>()
                var j = i
                while (j < lines.size) {
                    val l = lines[j]
                    if (l.trim().isEmpty()) break
                    val ulm = LIST_UL_MD.matchEntire(l)
                    val olm = LIST_OL_MD.matchEntire(l)
                    when {
                        !isOrdered && ulm != null -> {
                            items.add(ListItemAst("•", parseInline(ulm.groupValues[2].trim())))
                            j++
                        }
                        isOrdered && olm != null -> {
                            items.add(ListItemAst(olm.groupValues[1], parseInline(olm.groupValues[2].trim())))
                            j++
                        }
                        items.isNotEmpty() && !isBlockBoundary(l.trim()) -> {
                            val prev = items.last()
                            val cont = parseInline(l.trim())
                            items[items.lastIndex] = prev.copy(
                                spans = prev.spans + InlineSpan.Text(" ") + cont
                            )
                            j++
                        }
                        else -> break
                    }
                }
                if (items.isNotEmpty()) {
                    blocks.add(DocBlock.ListBlock(isOrdered, items))
                    i = j
                    continue
                }
            }

            // 14. Paragraph (accumulate contiguous non-boundary lines)
            val paraLines = ArrayList<String>()
            var j = i
            while (j < lines.size) {
                val cur = lines[j]
                val ct = cur.trim()
                if (ct.isEmpty() || (j > i && isBlockBoundary(ct))) break
                paraLines.add(ct)
                j++
            }
            blocks.add(DocBlock.Paragraph(parseInline(paraLines.joinToString(" "))))
            i = j
        }

        return blocks
    }

    private fun isBlockBoundary(trimmed: String): Boolean {
        return trimmed.startsWith("<table", ignoreCase = true) ||
            trimmed.startsWith("<pre", ignoreCase = true) ||
            trimmed.startsWith("<ul", ignoreCase = true) ||
            trimmed.startsWith("<ol", ignoreCase = true) ||
            trimmed.startsWith("<blockquote", ignoreCase = true) ||
            HTML_HEADING.matches(trimmed) ||
            HTML_HR.matches(trimmed) ||
            HTML_IMG.matches(trimmed) ||
            HTML_P.matches(trimmed) ||
            trimmed.startsWith("$$") ||
            trimmed.startsWith("```") ||
            HEADING_MD.matches(trimmed) ||
            HR_MD.matches(trimmed) ||
            IMG_MD.matches(trimmed) ||
            trimmed.startsWith(">") ||
            LIST_UL_MD.matches(trimmed) ||
            LIST_OL_MD.matches(trimmed)
    }

    private fun splitPipeRow(row: String): List<String> {
        var s = row.trim()
        if (s.startsWith("|")) s = s.drop(1)
        if (s.endsWith("|")) s = s.dropLast(1)
        return s.split("|").map { it.trim() }
    }

    fun parseHtmlTable(tableHtml: String): DocBlock.Table {
        val trRegex = Regex("""<tr\b[^>]*>(.*?)</tr>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val cellRegex = Regex("""<(th|td)\b([^>]*)>(.*?)</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val rows = ArrayList<TableRowAst>()
        for (trMatch in trRegex.findAll(tableHtml)) {
            val rowBody = trMatch.groupValues[1]
            val cells = ArrayList<TableCellAst>()
            for (cMatch in cellRegex.findAll(rowBody)) {
                val tag = cMatch.groupValues[1].lowercase()
                val attrs = cMatch.groupValues[2]
                val content = cMatch.groupValues[3].trim()
                val colSpan = extractAttr(attrs, "colspan")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                val rowSpan = extractAttr(attrs, "rowspan")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                cells.add(
                    TableCellAst(
                        spans = parseInline(content),
                        isHeader = tag == "th",
                        colSpan = colSpan,
                        rowSpan = rowSpan,
                    )
                )
            }
            if (cells.isNotEmpty()) {
                rows.add(TableRowAst(cells))
            }
        }
        return DocBlock.Table(rows)
    }

    private fun parseHtmlList(html: String, ordered: Boolean): List<ListItemAst> {
        val liRegex = Regex("""<li\b[^>]*>(.*?)</li>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val items = ArrayList<ListItemAst>()
        var idx = 1
        for (m in liRegex.findAll(html)) {
            val marker = if (ordered) "${idx++}." else "•"
            items.add(ListItemAst(marker, parseInline(m.groupValues[1].trim())))
        }
        return items
    }

    fun parseInline(raw: String): List<InlineSpan> {
        if (raw.isEmpty()) return emptyList()
        // Normalize <br> / <br/> to space or newline cleanly
        val normalized = raw
            .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
        val out = ArrayList<InlineSpan>()
        val n = normalized.length
        var i = 0
        val textBuf = StringBuilder()

        fun flushText() {
            if (textBuf.isNotEmpty()) {
                out.add(InlineSpan.Text(decodeEntities(textBuf.toString())))
                textBuf.clear()
            }
        }

        while (i < n) {
            val ch = normalized[i]

            // 1. Inline HTML tag
            if (ch == '<') {
                val closeGt = normalized.indexOf('>', i + 1)
                if (closeGt > i) {
                    val tagContent = normalized.substring(i + 1, closeGt).trim()
                    val tagName = tagContent.takeWhile { !it.isWhitespace() && it != '/' }.lowercase()
                    if (!tagContent.startsWith("/") && tagName in INLINE_HTML_TAGS) {
                        val closeTagRegex = Regex("""</$tagName\s*>""", RegexOption.IGNORE_CASE)
                        val endMatch = closeTagRegex.find(normalized, closeGt + 1)
                        if (endMatch != null) {
                            flushText()
                            val innerRaw = normalized.substring(closeGt + 1, endMatch.range.first)
                            val span = when (tagName) {
                                "b", "strong" -> InlineSpan.Bold(parseInline(innerRaw))
                                "i", "em" -> InlineSpan.Italic(parseInline(innerRaw))
                                "u" -> InlineSpan.Underline(parseInline(innerRaw))
                                "s", "del", "strike" -> InlineSpan.Strike(parseInline(innerRaw))
                                "code" -> InlineSpan.Code(decodeEntities(stripTags(innerRaw)))
                                "sup" -> InlineSpan.Superscript(parseInline(innerRaw))
                                "sub" -> InlineSpan.Subscript(parseInline(innerRaw))
                                "a" -> InlineSpan.Link(parseInline(innerRaw), extractAttr(tagContent, "href").orEmpty())
                                else -> InlineSpan.Text(decodeEntities(stripTags(innerRaw)))
                            }
                            out.add(span)
                            i = endMatch.range.last + 1
                            continue
                        }
                    } else if (tagName in KNOWN_HTML_TAGS) {
                        // Strip stray/unmatched known inline/block wrapper tags cleanly
                        i = closeGt + 1
                        continue
                    }
                }
            }

            // 2. Backslash escape
            if (ch == '\\' && i + 1 < n && normalized[i + 1] in "\\`*_{}[]()#+-.!$|") {
                textBuf.append(normalized[i + 1])
                i += 2
                continue
            }

            // 3. Inline code `...`
            if (ch == '`') {
                val close = normalized.indexOf('`', i + 1)
                if (close > i + 1) {
                    flushText()
                    out.add(InlineSpan.Code(normalized.substring(i + 1, close)))
                    i = close + 1
                    continue
                }
            }

            // 4. Inline math $...$ (but not $$)
            if (ch == '$' && (i + 1 >= n || normalized[i + 1] != '$')) {
                val close = findClosingDollar(normalized, i + 1)
                if (close > i + 1) {
                    flushText()
                    out.add(InlineSpan.Math(normalized.substring(i + 1, close).trim()))
                    i = close + 1
                    continue
                }
            }

            // 5. Markdown link [label](url)
            if (ch == '[') {
                val closeBr = normalized.indexOf(']', i + 1)
                if (closeBr > i + 1 && closeBr + 1 < n && normalized[closeBr + 1] == '(') {
                    val closePar = normalized.indexOf(')', closeBr + 2)
                    if (closePar > closeBr + 1) {
                        flushText()
                        val label = normalized.substring(i + 1, closeBr)
                        val url = normalized.substring(closeBr + 2, closePar)
                        out.add(InlineSpan.Link(parseInline(label), url))
                        i = closePar + 1
                        continue
                    }
                }
            }

            // 6. ***bold italic***
            if (normalized.startsWith("***", i)) {
                val close = normalized.indexOf("***", i + 3)
                if (close > i + 3) {
                    flushText()
                    out.add(InlineSpan.Bold(listOf(InlineSpan.Italic(parseInline(normalized.substring(i + 3, close))))))
                    i = close + 3
                    continue
                }
            }

            // 7. **bold** or __bold__
            if (normalized.startsWith("**", i) || normalized.startsWith("__", i)) {
                val delim = normalized.substring(i, i + 2)
                val close = normalized.indexOf(delim, i + 2)
                if (close > i + 2) {
                    flushText()
                    out.add(InlineSpan.Bold(parseInline(normalized.substring(i + 2, close))))
                    i = close + 2
                    continue
                }
            }

            // 8. ~~strike~~
            if (normalized.startsWith("~~", i)) {
                val close = normalized.indexOf("~~", i + 2)
                if (close > i + 2) {
                    flushText()
                    out.add(InlineSpan.Strike(parseInline(normalized.substring(i + 2, close))))
                    i = close + 2
                    continue
                }
            }

            // 9. *italic* or _italic_ (only _ when not mid-word)
            if (ch == '*' || (ch == '_' && (i == 0 || !normalized[i - 1].isLetterOrDigit()))) {
                val close = findClosingEmphasis(normalized, i + 1, ch)
                if (close > i + 1) {
                    flushText()
                    out.add(InlineSpan.Italic(parseInline(normalized.substring(i + 1, close))))
                    i = close + 1
                    continue
                }
            }

            textBuf.append(ch)
            i++
        }
        flushText()
        return out
    }

    private fun findClosingDollar(s: String, start: Int): Int {
        var i = start
        while (i < s.length) {
            if (s[i] == '\\') {
                i += 2
                continue
            }
            if (s[i] == '$') return i
            i++
        }
        return -1
    }

    private fun findClosingEmphasis(s: String, start: Int, delim: Char): Int {
        if (start >= s.length || s[start].isWhitespace()) return -1
        var i = start
        while (i < s.length) {
            if (s[i] == '\\') {
                i += 2
                continue
            }
            if (s[i] == delim && !s[i - 1].isWhitespace()) {
                if (delim == '_' && i + 1 < s.length && s[i + 1].isLetterOrDigit()) {
                    i++
                    continue
                }
                return i
            }
            i++
        }
        return -1
    }

    private fun extractAttr(attrs: String, name: String): String? {
        val quoted = Regex("""\b$name\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""", RegexOption.IGNORE_CASE)
        val m = quoted.find(attrs) ?: return null
        return m.groupValues[1].ifEmpty { m.groupValues[2].ifEmpty { m.groupValues[3] } }
    }

    private fun stripTags(s: String): String =
        s.replace(Regex("""<[^>]+>"""), "")

    fun decodeEntities(s: String): String {
        if ('&' !in s) return s
        var out = s
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", "\u00A0")
            .replace("&ndash;", "–")
            .replace("&mdash;", "—")
            .replace("&hellip;", "…")
            .replace("&times;", "×")
            .replace("&divide;", "÷")
            .replace("&plusmn;", "±")
        out = Regex("""&#(\d+);""").replace(out) { m ->
            val code = m.groupValues[1].toIntOrNull()
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        out = Regex("""&#x([0-9a-fA-F]+);""").replace(out) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        return out
    }

    private val INLINE_HTML_TAGS = setOf(
        "b", "strong", "i", "em", "u", "s", "del", "strike", "code", "sup", "sub", "a", "span",
    )
    private val KNOWN_HTML_TAGS = INLINE_HTML_TAGS + setOf(
        "p", "div", "table", "thead", "tbody", "tfoot", "tr", "th", "td", "ul", "ol", "li", "br", "hr",
    )
}

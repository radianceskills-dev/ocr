package com.rdskillslab.ocr.export

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.rdskillslab.ocr.engine.OcrPageResult
import com.rdskillslab.ocr.format.DocBlock
import com.rdskillslab.ocr.format.DocumentBlockParser
import com.rdskillslab.ocr.format.InlineSpan
import com.rdskillslab.ocr.format.LatexFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExportFormat(
    val title: String,
    val subtitle: String,
    val extension: String,
    val mimeType: String,
) {
    MARKDOWN(
        title = "Markdown",
        subtitle = "Clean .md with headings, lists, LaTeX math, and tables",
        extension = "md",
        mimeType = "text/markdown",
    ),
    HTML(
        title = "HTML Document",
        subtitle = "Self-contained styled .html webpage with formatted tables",
        extension = "html",
        mimeType = "text/html",
    ),
    TEXT(
        title = "Plain Text",
        subtitle = "Reading-order .txt without formatting markup",
        extension = "txt",
        mimeType = "text/plain",
    ),
    JSON(
        title = "Structured JSON",
        subtitle = "Pages, blocks, lines, bounding boxes, confidences & timings",
        extension = "json",
        mimeType = "application/json",
    ),
}

@Serializable
data class ExportLineJson(
    val text: String,
    val confidence: Float,
    val bbox: List<Float>,
)

@Serializable
data class ExportBlockJson(
    val label: String,
    val bbox: List<Float>,
    val text: String,
)

@Serializable
data class ExportPageJson(
    val pageNumber: Int,
    val width: Int,
    val height: Int,
    val rotationDeg: Int,
    val skewDeg: Float,
    val vertical: Boolean,
    val timingsMs: Map<String, Long>,
    val markdown: String,
    val text: String,
    val blocks: List<ExportBlockJson>,
    val lines: List<ExportLineJson>,
)

@Serializable
data class ExportDocumentJson(
    val sourceFile: String,
    val exportedAt: String,
    val pageCount: Int,
    val pages: List<ExportPageJson>,
)

object OcrExporter {
    private val jsonPretty = Json { prettyPrint = true }

    fun suggestedFileName(sourceFileName: String, format: ExportFormat): String {
        val base = sourceFileName
            .substringBeforeLast('.')
            .replace(Regex("""[^A-Za-z0-9._-]+"""), "_")
            .trim('_')
            .ifEmpty { "indra_ocr" }
        return "${base}_ocr.${format.extension}"
    }

    fun buildContent(
        results: List<OcrPageResult>,
        sourceFileName: String,
        format: ExportFormat,
    ): String {
        return when (format) {
            ExportFormat.MARKDOWN -> buildMarkdown(results)
            ExportFormat.HTML -> buildHtmlDocument(results, sourceFileName)
            ExportFormat.TEXT -> buildPlainText(results)
            ExportFormat.JSON -> buildJson(results, sourceFileName)
        }
    }

    fun buildMarkdown(results: List<OcrPageResult>): String {
        if (results.isEmpty()) return ""
        if (results.size == 1) return results[0].markdown
        return results.joinToString("\n\n---\n\n") { page ->
            "<!-- Page ${page.pageNumber} -->\n\n${page.markdown}"
        }
    }

    fun buildPlainText(results: List<OcrPageResult>): String {
        if (results.isEmpty()) return ""
        if (results.size == 1) return results[0].text
        return results.joinToString("\n\n") { page ->
            "=== Page ${page.pageNumber} ===\n${page.text}"
        }
    }

    fun buildJson(results: List<OcrPageResult>, sourceFileName: String): String {
        val ts = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())
        val payload = ExportDocumentJson(
            sourceFile = sourceFileName,
            exportedAt = ts,
            pageCount = results.size,
            pages = results.map { page ->
                ExportPageJson(
                    pageNumber = page.pageNumber,
                    width = page.pageWidth,
                    height = page.pageHeight,
                    rotationDeg = page.rotationDeg,
                    skewDeg = page.skewDeg,
                    vertical = page.vertical,
                    timingsMs = page.timingsMs,
                    markdown = page.markdown,
                    text = page.text,
                    blocks = page.blocks.map { ExportBlockJson(it.label, it.bbox, it.text) },
                    lines = page.lines.map { ExportLineJson(it.text, it.conf, it.box) },
                )
            },
        )
        return jsonPretty.encodeToString(payload)
    }

    fun buildHtmlDocument(results: List<OcrPageResult>, sourceFileName: String): String {
        val title = escapeHtml(sourceFileName.ifBlank { "OCR Export" })
        val bodyHtml = buildString {
            results.forEachIndexed { idx, page ->
                if (results.size > 1) {
                    appendLine("""<section class="ocr-page">""")
                    appendLine("""<div class="page-label">Page ${page.pageNumber}</div>""")
                }
                val blocks = DocumentBlockParser.parse(page.markdown)
                for (block in blocks) {
                    appendLine(renderBlockToHtml(block))
                }
                if (results.size > 1) {
                    appendLine("</section>")
                    if (idx < results.lastIndex) appendLine("<hr class=\"page-break\"/>")
                }
            }
        }
        return """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>$title — OCR</title>
<style>
  :root {
    --bg: #f7f5f0;
    --surface: #ffffff;
    --ink: #161b22;
    --muted: #5a6470;
    --accent: #1e3a5f;
    --border: #ddd7cc;
    --header-bg: #eef2f7;
    --code-bg: #f1ede4;
  }
  @media (prefers-color-scheme: dark) {
    :root {
      --bg: #111418;
      --surface: #181c22;
      --ink: #eae6de;
      --muted: #98a2ad;
      --accent: #8cc8ff;
      --border: #2c333d;
      --header-bg: #202833;
      --code-bg: #20252d;
    }
  }
  * { box-sizing: border-box; }
  body {
    margin: 0;
    padding: 2rem 1.25rem;
    background: var(--bg);
    color: var(--ink);
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    line-height: 1.65;
  }
  main {
    max-width: 820px;
    margin: 0 auto;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: 14px;
    padding: 2rem 2.25rem;
  }
  header.doc-meta {
    border-bottom: 1px solid var(--border);
    padding-bottom: 0.9rem;
    margin-bottom: 1.5rem;
    display: flex;
    justify-content: space-between;
    flex-wrap: wrap;
    gap: 0.5rem;
    color: var(--muted);
    font-size: 0.875rem;
  }
  .page-label {
    font-size: 0.75rem;
    text-transform: uppercase;
    letter-spacing: 0.08em;
    color: var(--accent);
    font-weight: 600;
    margin: 1rem 0 0.75rem;
  }
  h1, h2, h3, h4, h5, h6 {
    font-family: Georgia, "Times New Roman", serif;
    line-height: 1.3;
    margin: 1.4rem 0 0.6rem;
    color: var(--ink);
  }
  p { margin: 0.65rem 0; }
  ul, ol { padding-left: 1.5rem; margin: 0.65rem 0; }
  li { margin: 0.25rem 0; }
  blockquote {
    margin: 0.9rem 0;
    padding: 0.5rem 1rem;
    border-left: 3px solid var(--accent);
    color: var(--muted);
    background: var(--code-bg);
    border-radius: 0 8px 8px 0;
  }
  code {
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    background: var(--code-bg);
    padding: 0.12em 0.35em;
    border-radius: 4px;
    font-size: 0.9em;
  }
  pre {
    background: var(--code-bg);
    padding: 0.9rem 1rem;
    border-radius: 8px;
    overflow-x: auto;
  }
  pre code { background: none; padding: 0; }
  .math-block {
    margin: 0.9rem 0;
    padding: 0.85rem 1rem;
    background: var(--code-bg);
    border: 1px solid var(--border);
    border-radius: 8px;
    text-align: center;
    font-family: "Times New Roman", Georgia, serif;
    font-size: 1.08rem;
  }
  .math-inline {
    font-family: "Times New Roman", Georgia, serif;
    font-style: italic;
  }
  .table-wrap { overflow-x: auto; margin: 1rem 0; }
  table {
    width: 100%;
    border-collapse: collapse;
    font-size: 0.92rem;
  }
  th, td {
    border: 1px solid var(--border);
    padding: 0.5rem 0.7rem;
    text-align: left;
    vertical-align: top;
  }
  th {
    background: var(--header-bg);
    font-weight: 600;
  }
  .figure-pill {
    display: inline-block;
    padding: 0.4rem 0.75rem;
    border: 1px dashed var(--border);
    border-radius: 8px;
    color: var(--muted);
    font-size: 0.85rem;
    margin: 0.5rem 0;
  }
  hr { border: none; border-top: 1px solid var(--border); margin: 1.5rem 0; }
  @media print {
    body { background: #fff; padding: 0; }
    main { border: none; padding: 0; max-width: none; }
    .page-break { page-break-after: always; }
  }
</style>
</head>
<body>
<main>
  <header class="doc-meta">
    <span><strong>$title</strong></span>
    <span>Extracted by OCR &bull; ${results.size} page(s)</span>
  </header>
$bodyHtml
</main>
</body>
</html>
"""
    }

    private fun renderBlockToHtml(block: DocBlock): String {
        return when (block) {
            is DocBlock.Heading -> "<h${block.level}>${renderSpansToHtml(block.spans)}</h${block.level}>"
            is DocBlock.Paragraph -> "<p>${renderSpansToHtml(block.spans)}</p>"
            is DocBlock.CodeBlock -> "<pre><code>${escapeHtml(block.code)}</code></pre>"
            is DocBlock.MathBlock -> {
                val pretty = LatexFormatter.toPlainUnicode(block.latex)
                """<div class="math-block" title="${escapeHtml(block.latex)}">${escapeHtml(pretty)}</div>"""
            }
            is DocBlock.Quote -> {
                val inner = block.paragraphs.joinToString("<br/>") { renderSpansToHtml(it) }
                "<blockquote>$inner</blockquote>"
            }
            is DocBlock.Figure -> {
                val label = block.alt.ifBlank { block.ref }
                """<div class="figure-pill">Figure: ${escapeHtml(label)}</div>"""
            }
            is DocBlock.Divider -> "<hr/>"
            is DocBlock.ListBlock -> {
                val tag = if (block.ordered) "ol" else "ul"
                val items = block.items.joinToString("\n") { "  <li>${renderSpansToHtml(it.spans)}</li>" }
                "<$tag>\n$items\n</$tag>"
            }
            is DocBlock.Table -> {
                val rowsHtml = block.rows.joinToString("\n") { row ->
                    val cellsHtml = row.cells.joinToString("") { cell ->
                        val t = if (cell.isHeader) "th" else "td"
                        val cs = if (cell.colSpan > 1) " colspan=\"${cell.colSpan}\"" else ""
                        val rs = if (cell.rowSpan > 1) " rowspan=\"${cell.rowSpan}\"" else ""
                        "<$t$cs$rs>${renderSpansToHtml(cell.spans)}</$t>"
                    }
                    "<tr>$cellsHtml</tr>"
                }
                """<div class="table-wrap"><table>$rowsHtml</table></div>"""
            }
        }
    }

    private fun renderSpansToHtml(spans: List<InlineSpan>): String {
        val sb = StringBuilder()
        for (span in spans) {
            when (span) {
                is InlineSpan.Text -> sb.append(escapeHtml(span.text).replace("\n", "<br/>"))
                is InlineSpan.Bold -> sb.append("<strong>${renderSpansToHtml(span.children)}</strong>")
                is InlineSpan.Italic -> sb.append("<em>${renderSpansToHtml(span.children)}</em>")
                is InlineSpan.Underline -> sb.append("<u>${renderSpansToHtml(span.children)}</u>")
                is InlineSpan.Strike -> sb.append("<del>${renderSpansToHtml(span.children)}</del>")
                is InlineSpan.Code -> sb.append("<code>${escapeHtml(span.code)}</code>")
                is InlineSpan.Superscript -> sb.append("<sup>${renderSpansToHtml(span.children)}</sup>")
                is InlineSpan.Subscript -> sb.append("<sub>${renderSpansToHtml(span.children)}</sub>")
                is InlineSpan.Math -> sb.append("""<span class="math-inline">${escapeHtml(LatexFormatter.toPlainUnicode(span.latex))}</span>""")
                is InlineSpan.Link -> sb.append("""<a href="${escapeHtml(span.url)}">${renderSpansToHtml(span.label)}</a>""")
            }
        }
        return sb.toString()
    }

    fun saveToDownloads(
        context: Context,
        fileName: String,
        mimeType: String,
        content: String,
    ): Result<Uri> = runCatching {
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/OCR")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Unable to create Downloads entry")
            resolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: error("Unable to write to Downloads")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } else {
            error("Direct MediaStore Downloads requires Android 10+; use Save As")
        }
    }

    fun writeToUri(context: Context, uri: Uri, content: String): Result<Unit> = runCatching {
        context.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.flush()
        } ?: error("Cannot open output stream")
    }

    fun shareFile(
        context: Context,
        fileName: String,
        mimeType: String,
        content: String,
    ) {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share OCR Result"))
    }

    private fun escapeHtml(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }
}

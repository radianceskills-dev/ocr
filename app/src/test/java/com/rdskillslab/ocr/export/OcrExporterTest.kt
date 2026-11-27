package com.rdskillslab.ocr.export

import com.rdskillslab.ocr.engine.OcrBlock
import com.rdskillslab.ocr.engine.OcrLine
import com.rdskillslab.ocr.engine.OcrPageResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrExporterTest {

    private fun samplePages(): List<OcrPageResult> = listOf(
        OcrPageResult(
            pageNumber = 1,
            lines = listOf(OcrLine(listOf(10f, 10f, 200f, 30f), "Invoice #42", 0.98f)),
            markdown = "## Invoice #42\n\n<table>\n<tr><th>Item</th><th>Total</th></tr>\n<tr><td>Paper</td><td>$12</td></tr>\n</table>",
            text = "Invoice #42\nItem Total\nPaper $12",
            blocks = listOf(OcrBlock("Section-Header", listOf(10f, 10f, 200f, 30f), "Invoice #42")),
            rotationDeg = 0,
            skewDeg = 0f,
            vertical = false,
            timingsMs = mapOf("total_ms" to 320L),
            pageWidth = 800,
            pageHeight = 1200,
        )
    )

    @Test
    fun buildsSuggestedFileNamesAndAllFormats() {
        assertEquals("my_scan_ocr.html", OcrExporter.suggestedFileName("my scan.pdf", ExportFormat.HTML))
        assertEquals("my_scan_ocr.md", OcrExporter.suggestedFileName("my scan.pdf", ExportFormat.MARKDOWN))

        val pages = samplePages()
        val html = OcrExporter.buildContent(pages, "invoice.pdf", ExportFormat.HTML)
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertTrue(html.contains("<h2>Invoice #42</h2>"))
        assertTrue(html.contains("<table><tr><th>Item</th><th>Total</th></tr>"))

        val json = OcrExporter.buildContent(pages, "invoice.pdf", ExportFormat.JSON)
        assertTrue(json.contains("\"sourceFile\": \"invoice.pdf\""))
        assertTrue(json.contains("\"confidence\": 0.98"))
    }
}

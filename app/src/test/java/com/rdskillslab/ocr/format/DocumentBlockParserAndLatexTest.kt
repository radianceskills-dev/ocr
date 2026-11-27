package com.rdskillslab.ocr.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentBlockParserAndLatexTest {

    @Test
    fun parsesMixedMarkdownAndHtmlTableWithColspanAndEntities() {
        val md = """
            ## Quarterly Summary

            Revenue grew **18%** in *Q3* with `on-device` processing &amp; math ${'$'}E = mc^2${'$'}.

            <table>
            <tr><th>Metric</th><th colspan="2">Values</th></tr>
            <tr><td>Latency &amp; Speed</td><td>1.2s</td><td><b>Fast</b></td></tr>
            </table>

            • First item
            • Second item
        """.trimIndent()

        val blocks = DocumentBlockParser.parse(md)
        assertEquals(4, blocks.size)

        val heading = blocks[0] as DocBlock.Heading
        assertEquals(2, heading.level)
        assertEquals("Quarterly Summary", (heading.spans[0] as InlineSpan.Text).text)

        val para = blocks[1] as DocBlock.Paragraph
        assertTrue(para.spans.any { it is InlineSpan.Bold })
        assertTrue(para.spans.any { it is InlineSpan.Italic })
        assertTrue(para.spans.any { it is InlineSpan.Code })
        assertTrue(para.spans.any { it is InlineSpan.Math })
        assertTrue(para.spans.any { it is InlineSpan.Text && "&" in it.text })

        val table = blocks[2] as DocBlock.Table
        assertEquals(2, table.rows.size)
        assertEquals(2, table.rows[0].cells[1].colSpan)
        assertTrue(table.rows[0].cells[0].isHeader)
        assertEquals("Latency & Speed", (table.rows[1].cells[0].spans[0] as InlineSpan.Text).text)
        assertTrue(table.rows[1].cells[2].spans[0] is InlineSpan.Bold)

        val list = blocks[3] as DocBlock.ListBlock
        assertEquals(2, list.items.size)
    }

    @Test
    fun parsesDisplayMathAndHtmlInlineTags() {
        val md = """
            $$ \frac{a + b}{c} \leq \sum_{i=1}^{n} x_i^2 $$

            <p>Water is H<sub>2</sub>O and x<sup>2</sup>.</p>
        """.trimIndent()

        val blocks = DocumentBlockParser.parse(md)
        assertEquals(2, blocks.size)
        assertTrue(blocks[0] is DocBlock.MathBlock)

        val p = blocks[1] as DocBlock.Paragraph
        assertTrue(p.spans.any { it is InlineSpan.Subscript })
        assertTrue(p.spans.any { it is InlineSpan.Superscript })
    }

    @Test
    fun latexFormatterConvertsFractionsGreekAndScripts() {
        val plain = LatexFormatter.toPlainUnicode("""\alpha + \frac{x}{y} \leq \infty""")
        assertTrue(plain.contains("α"))
        assertTrue(plain.contains("x/y"))
        assertTrue(plain.contains("≤"))
        assertTrue(plain.contains("∞"))

        val runs = LatexFormatter.format("""x _ { i } ^ { 2 }""")
        assertTrue(runs.any { it.style == MathRunStyle.SUBSCRIPT && it.text == "i" })
        assertTrue(runs.any { it.style == MathRunStyle.SUPERSCRIPT && it.text == "2" })
    }
}

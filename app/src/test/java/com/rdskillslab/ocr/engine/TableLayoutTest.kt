package com.rdskillslab.ocr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Phase 3: Formula-block math rendering helpers (no ONNX needed; fake math reader). */
class TableLayoutTest {

    private val units = listOf(
        DUnit(doubleArrayOf(10.0, 10.0, 90.0, 22.0), "ocria-0", 12.0 / 1.4),
        DUnit(doubleArrayOf(10.0, 30.0, 90.0, 42.0), "ocria-1", 12.0 / 1.4),
    )

    @Test
    fun displayMathCollapsesInlineSegments() {
        assertEquals("\$\$x^2\$\$", TableLayout.toDisplayMath("\$ x^2 \$"))
        assertEquals("\$\$b d\$\$", TableLayout.toDisplayMath("a \$ b \$ c \$ d \$"))
        assertEquals("plain text", TableLayout.toDisplayMath("plain text"))
    }

    @Test
    fun formulaBlockUsesConfidentMath() {
        val r = TableLayout.formulaText(listOf(0, 1), units, 2.78f) {
            listOf("\$ E = mc^2 \$" to 0.99f, "\$ a^2 + b^2 \$" to 0.95f)
        }
        assertEquals("\$\$E = mc^2\$\$\n\$\$a^2 + b^2\$\$", r)
    }

    @Test
    fun formulaBlockLowConfidenceFallsBack() {
        val r = TableLayout.formulaText(listOf(0, 1), units, 2.78f) {
            listOf("\$ x \$" to 0.5f, "\$ y \$" to 0.4f)
        }
        assertNull(r) // no confident math -> keep OCRia text upstream
    }

    @Test
    fun formulaBlockMixedKeepsNonMathLine() {
        val r = TableLayout.formulaText(listOf(0, 1), units, 2.78f) {
            listOf("\$ x \$" to 0.99f, "plain" to 0.99f)
        }
        assertEquals("\$\$x\$\$\nocria-1", r)
    }

    @Test
    fun formulaBlockGracefulOnError() {
        val r = TableLayout.formulaText(listOf(0, 1), units, 2.78f) { throw RuntimeException("boom") }
        assertNull(r)
    }

    @Test
    fun formulaBoxesScaledToPixels() {
        var captured: List<FloatArray>? = null
        TableLayout.formulaText(listOf(0), units, 2.0f) { b -> captured = b; listOf("\$ z \$" to 0.99f) }
        assertEquals(20f, captured!![0][0], 1e-4f)
        assertEquals(180f, captured!![0][2], 1e-4f)
    }
}

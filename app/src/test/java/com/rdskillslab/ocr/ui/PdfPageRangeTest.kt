package com.rdskillslab.ocr.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfPageRangeTest {

    @Test
    fun parseAndFormatRanges() {
        assertEquals(listOf(0, 1, 2, 4, 6, 7), PdfPageHelper.parsePageRange("1-3, 5, 7-8", 10))
        assertEquals(listOf(0, 9), PdfPageHelper.parsePageRange("1, 10, 99", 10))
        assertEquals("1-3, 5, 7-8", PdfPageHelper.formatPageSelection(listOf(0, 1, 2, 4, 6, 7)))
    }
}

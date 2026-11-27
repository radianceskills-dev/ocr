package com.rdskillslab.ocr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabAndRtlTest {

    @Test
    fun vocabFromJsonAndDecode() {
        val json = """{"blank": 0, "chars": ["a", "b", "c", " "]}"""
        val v = Vocab.fromJson(json)
        assertEquals(listOf("a", "b", "c", " "), v.chars)
        assertEquals(4, v.index[" "])
        assertEquals("ab a", v.decode(listOf(1, 2, 4, 1)))
    }

    @Test
    fun vocabCommandSpacing() {
        val v = Vocab(listOf("\\frac", "x", "y", "a"))
        // \frac followed by letter x gets a space
        assertEquals("\\frac x", v.decode(listOf(1, 2)))
    }

    @Test
    fun rtlBidiBasicFlip() {
        assertFalse(RtlBidi.hasRtl("Hello 123"))
        assertTrue(RtlBidi.hasRtl("مرحبا"))
        // Visual RTL order "123 اب" -> logical "اب 123"
        val flipped = RtlBidi.flip("123 اب", baseRtl = true)
        assertEquals("با 123", flipped)
    }

    @Test
    fun rtlBidiMirrorsParensInRtl() {
        val flipped = RtlBidi.flip("(اب)", mirror = true, baseRtl = true)
        assertEquals("(با)", flipped)
    }
}

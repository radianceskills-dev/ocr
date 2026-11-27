package com.rdskillslab.ocr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcriaRouterTest {

    private fun rect(x0: Float, y0: Float, x1: Float, y1: Float): Quad = arrayOf(
        floatArrayOf(x0, y0),
        floatArrayOf(x1, y0),
        floatArrayOf(x1, y1),
        floatArrayOf(x0, y1),
    )

    @Test
    fun dominantGroupByWidthShare() {
        // one wide CJK line outweighs two narrow Latin lines
        val gp = listOf(
            floatArrayOf(0.1f, 0.9f, 0f, 0f),
            floatArrayOf(0.9f, 0.1f, 0f, 0f),
            floatArrayOf(0.9f, 0.1f, 0f, 0f),
        )
        val fp = FloatArray(3)
        val r = OcriaRouter.routeFromProbs(gp, fp, intArrayOf(400, 40, 40), intArrayOf(32, 32, 32))
        assertEquals(1, OcriaRouter.argmax(r.share))
        // narrow Latin lines are not long enough to override (aspect < 4? 40/32 = 1.25)
        assertEquals(1, r.groups[1])
        assertFalse(r.flip)
    }

    @Test
    fun confidentLongLineOverridesPageGroup() {
        val gp = listOf(
            floatArrayOf(0.95f, 0.05f, 0f, 0f),
            floatArrayOf(0.02f, 0.98f, 0f, 0f),
        )
        val r = OcriaRouter.routeFromProbs(gp, FloatArray(2), intArrayOf(600, 400), intArrayOf(32, 32))
        assertEquals(0, OcriaRouter.argmax(r.share))
        assertEquals(0, r.groups[0])
        assertEquals(1, r.groups[1]) // p>0.9 and aspect>=4
    }

    @Test
    fun flipVoteNeedsThreeLinesAndWeightedMajority() {
        val gp = List(3) { floatArrayOf(1f, 0f, 0f, 0f) }
        val fp2 = floatArrayOf(0.9f, 0.9f)
        val r2 = OcriaRouter.routeFromProbs(gp.take(2), fp2, intArrayOf(100, 100), intArrayOf(32, 32))
        assertFalse(r2.flip)
        val fp3 = floatArrayOf(0.9f, 0.9f, 0.9f)
        val r3 = OcriaRouter.routeFromProbs(gp, fp3, intArrayOf(100, 100, 100), intArrayOf(32, 32, 32))
        assertTrue(r3.flip)
    }

    @Test
    fun nonLatinNeedsClearMajority() {
        // cjk share 0.6 <= 0.65 → falls back to latin
        val gp = listOf(
            floatArrayOf(0.4f, 0.6f, 0f, 0f),
            floatArrayOf(0.4f, 0.6f, 0f, 0f),
        )
        val r = OcriaRouter.routeFromProbs(gp, FloatArray(2), intArrayOf(100, 100), intArrayOf(32, 32))
        assertEquals(0, r.groups[0])
        assertEquals(0, r.groups[1])
    }

    @Test
    fun sidewaysAndTallHeuristics() {
        val tallBoxes = (0 until 20).map { i -> rect(i * 20f, 0f, i * 20f + 10f, 200f) }
        assertTrue(OcriaRouter.looksSideways(tallBoxes))
        assertTrue(OcriaRouter.mostlyTall(tallBoxes))
        val wideBoxes = (0 until 20).map { i -> rect(0f, i * 20f, 400f, i * 20f + 10f) }
        assertFalse(OcriaRouter.looksSideways(wideBoxes))
        assertFalse(OcriaRouter.mostlyTall(wideBoxes))
        assertFalse(OcriaRouter.mostlyTall(tallBoxes.take(3)))
    }

    @Test
    fun readingFrameMapsQuarterTurnBack() {
        val q = rect(0f, 0f, 10f, 2f)
        val r = OcriaRouter.readingFrame(q, flip = false, sideways = true, w0 = 100)
        assertEquals(99f, r[0][0], 1e-4f)
        assertEquals(0f, r[0][1], 1e-4f)
        assertEquals(99f, r[1][0], 1e-4f)
        assertEquals(10f, r[1][1], 1e-4f)
    }

    @Test
    fun readingFrameFlipSwapsCorners() {
        val q = rect(0f, 0f, 10f, 2f)
        val r = OcriaRouter.readingFrame(q, flip = true, sideways = false, w0 = 100)
        assertEquals(10f, r[0][0], 1e-4f)
        assertEquals(2f, r[0][1], 1e-4f)
    }

    @Test
    fun cleanLatinFoldsHomoglyphs() {
        assertEquals("pt6a-42 Привет", OcriaRouter.cleanLatin("pt6а-42 Привет"))
        assertEquals("REPUBLQUE FRANÇAISE", OcriaRouter.cleanLatin("REPՍBLQՍE FRANÇAISE"))
        assertEquals("Communicatons Security", OcriaRouter.cleanLatin("C๐mmunicatoทร Security"))
        assertEquals("B - Linear 1- Center", OcriaRouter.cleanLatin("В - Linear 1- Center"))
        assertEquals("KLAR 08 (UA08 SHIP TERM", OcriaRouter.cleanLatin("KLAR 08 (UA०८ SHIP TERM"))
        assertEquals("GSTIN: 27ADC3006/1ZK", OcriaRouter.cleanLatin("GSTIN: 27ADC300६/१ZK"))
        assertEquals("ZQX272003TOKEN OHMS", OcriaRouter.cleanLatin("ZQX272003тOKEN OнMS"))
        assertEquals("airborne noise to reduce", OcriaRouter.cleanLatin("airborлe пoise to гeduce"))
        assertEquals("арганізацый ФОРУМА ПяТАГА", OcriaRouter.cleanLatin("aрганізацый ФOPYMA ПяТAГΑ"))
        assertEquals("significant at α = 0.05 level", OcriaRouter.cleanLatin("significant at α = 0.05 level"))
    }

    @Test
    fun cleanLatinLeavesOtherScriptLines() {
        for (s in listOf(
            "Привет мир, как дела",
            "३ मार्च २०२४ को",
            "การบริหารความเสี่ยง ๒๕๖๗",
            "Հայաստանի Հանրապետություն",
            "ติดตั้ง Windowsนี้ ได้ที่ร้าน",
        )) {
            assertEquals(s, OcriaRouter.cleanLatin(s))
        }
    }

    @Test
    fun shortTokens() {
        for (t in listOf("1", "12", " 7 ", "x3", "€1", "1,0")) {
            assertTrue(t, OcriaRouter.isShortToken(t))
        }
        for (t in listOf("", "|", "--", "1 2", "1234567")) {
            assertFalse(t, OcriaRouter.isShortToken(t))
        }
    }

    @Test
    fun junkFilter() {
        assertTrue(OcriaRouter.isJunk("||", 0.99f))
        assertTrue(OcriaRouter.isJunk("ab", 0.5f))
        assertFalse(OcriaRouter.isJunk("ab", 0.85f))
        assertFalse(OcriaRouter.isJunk("hello", 0.4f))
    }

    @Test
    fun scriptCharsCounts() {
        assertEquals(4, OcriaRouter.scriptChars(2, "שלום"))
        assertEquals(5, OcriaRouter.scriptChars(0, "hello"))
        assertEquals(2, OcriaRouter.scriptChars(1, "日本"))
    }

    @Test
    fun bidiVisualToLogicalReversesHebrew() {
        val logical = "שלום עולם"
        val visual = logical.reversed()
        assertEquals(logical, OcriaBidi.visualToLogical(visual))
    }
}

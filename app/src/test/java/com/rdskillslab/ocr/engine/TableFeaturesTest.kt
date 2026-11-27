package com.rdskillslab.ocr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TableFeaturesTest {

    @Test
    fun numericTextDetection() {
        for (t in listOf("123", "1,234.56", "(€12)", "-3.5%", "$1,000", "12abc", "≤ 0.05")) {
            assertTrue(t, TableFeatures.isNumericText(t))
        }
        for (t in listOf("", "abc", "12 abc def!", "hello")) {
            assertFalse(t, TableFeatures.isNumericText(t))
        }
    }

    @Test
    fun featureDimsAndSpotValues() {
        val units = listOf(
            FUnit(
                bx = floatArrayOf(10f, 10f, 110f, 20f),
                pbox = floatArrayOf(10f, 10f, 110f, 20f),
                text = "Hello",
                h = 7f,
            ),
            FUnit(
                bx = floatArrayOf(10f, 30f, 60f, 40f),
                pbox = floatArrayOf(10f, 30f, 60f, 40f),
                text = "42",
                h = 7f,
                proj = TProj(lc = 2f, snap = 'L', block = 0f, leaf = 1f),
            ),
        )
        val f = TableFeatures.unitFeatures(units, Pair(200f, 100f), null)
        assertEquals(2 * 68, f.size)
        // unit 0 centre x = 60/200 = 0.3
        assertEquals(0.3f, f[0], 1e-5f)
        // unit 1 numeric flag
        assertEquals(1f, f[68 + 14], 1e-5f)
        // proj present flag + snap L
        assertEquals(1f, f[68 + 53], 1e-5f)
        assertEquals(1f, f[68 + 58], 1e-5f)
        // block / leaf ids
        assertEquals(0f, f[68 + 66], 1e-5f)
        assertEquals(1f, f[68 + 67], 1e-5f)
        // no proj: presence 0, ids -1
        assertEquals(0f, f[53], 1e-5f)
        assertEquals(-1f, f[66], 1e-5f)
        assertEquals(-1f, f[67], 1e-5f)
    }

    @Test
    fun ruleFeaturesAboveBelow() {
        val rules = Rules()
        rules.h.add(floatArrayOf(8f, 0f, 200f)) // just above box y0=10
        rules.h.add(floatArrayOf(22f, 0f, 200f)) // just below box y1=20
        val boxes = listOf(floatArrayOf(10f, 10f, 110f, 20f))
        val f = TableFeatures.unitRuleFeatures(boxes, rules, floatArrayOf(7f))
        assertEquals(1f, f[0][0], 1e-5f)
        assertEquals(1f, f[0][1], 1e-5f)
        assertEquals(0f, f[0][2], 1e-5f)
    }

    @Test
    fun pairRuleFeaturesBetweenUnits() {
        val rules = Rules()
        rules.h.add(floatArrayOf(25f, 0f, 200f))
        val boxes = listOf(
            floatArrayOf(10f, 10f, 110f, 20f),
            floatArrayOf(10f, 30f, 110f, 40f),
        )
        val pf = TableFeatures.pairRuleFeatures(boxes, rules)
        assertEquals(8, pf.size) // flat [N,N,2]
        assertEquals(1f / 3f, pf[(0 * 2 + 1) * 2], 1e-5f)
        assertEquals(1f / 3f, pf[(1 * 2 + 0) * 2], 1e-5f)
        assertEquals(0f, pf[0], 1e-5f)
    }

    @Test
    fun detectRulesFindsThinLinesNotText() {
        val w = 300
        val h = 200
        val gray = ByteArray(w * h) { 255.toByte() }
        // horizontal rule at y=50, x 20..280 (2 px thick)
        for (y in 50..51) for (x in 20..280) gray[y * w + x] = 0
        // vertical rule at x=150, y 60..190
        for (y in 60..190) for (x in 150..151) gray[y * w + x] = 0
        // text-like speckle: short runs
        for (y in 100..105) for (x in 30..40) gray[y * w + x] = 0
        val rules = TableFeatures.detectRules(gray, w, h, scale = 2f)
        assertEquals(1, rules.h.size)
        assertEquals(1, rules.v.size)
        assertEquals(25.5f, rules.h[0][0], 0.6f) // y ~ 51/2
        assertEquals(75.5f, rules.v[0][0], 0.6f) // x ~ 151/2
    }

    @Test
    fun thickBarsAreNotRules() {
        val w = 300
        val h = 200
        val gray = ByteArray(w * h) { 255.toByte() }
        for (y in 50..60) for (x in 20..280) gray[y * w + x] = 0 // 11 px thick > 2.5pt*2
        val rules = TableFeatures.detectRules(gray, w, h, scale = 2f)
        assertTrue(rules.h.isEmpty())
    }

    @Test
    fun resampleAreaShrinks() {
        val g = ByteArray(64 * 64) { if ((it / 64 + it % 64) % 2 == 0) 0 else 255.toByte() }
        val out = TableFeatures.resampleArea(g, 64, 64, 32, 32)
        assertEquals(32 * 32, out.size)
        // checkerboard averages to mid-gray
        val v = out[0].toInt() and 0xFF
        assertTrue(v in 120..135)
    }

    @Test
    fun pageImageCanvasAndBoxes() {
        val img = TPageImage(100, 50, ByteArray(100 * 50) { 0.toByte() }, k = 2f)
        val canvas = img.canvas()
        assertEquals(1024 * 1024, canvas.size)
        assertEquals(1f, canvas[0], 1e-5f) // black -> ink 1
        assertEquals(1f, canvas[1024], 1e-5f) // (x=0,y=1) still inside page (top-left placement)
        assertEquals(0f, canvas[100 * 1024], 1e-5f) // y=100 == h -> outside page
        assertEquals(0f, canvas[200], 1e-5f) // x=200 > w=100 -> outside page
        val boxes = img.boxes(listOf(floatArrayOf(10f, 10f, 50f, 25f)))
        assertEquals(10f * 2f / 1024f, boxes[0], 1e-6f)
        val valid = img.valid()
        assertEquals(100f / 1024f, valid[0], 1e-6f)
        assertEquals(50f / 1024f, valid[1], 1e-6f)
    }
}

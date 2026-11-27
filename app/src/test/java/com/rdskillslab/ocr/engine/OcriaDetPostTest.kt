package com.rdskillslab.ocr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcriaDetPostTest {

    private fun rect(x0: Float, y0: Float, x1: Float, y1: Float): Quad = arrayOf(
        floatArrayOf(x0, y0),
        floatArrayOf(x1, y0),
        floatArrayOf(x1, y1),
        floatArrayOf(x0, y1),
    )

    private fun prep1to1(w: Int, h: Int): DetPrepared =
        DetPrepared(FloatArray(0), h, w, 1.0, 1.0, 1.0)

    @Test
    fun prepDimensions() {
        val img = RgbImage(100, 50, 3, ByteArray(100 * 50 * 3) { 255.toByte() })
        val prep = OcriaDetPost.prepDetectorInput(img, 1600)
        assertEquals(0, prep.w % 32)
        assertEquals(0, prep.h % 32)
        assertTrue(prep.w >= 32 && prep.h >= 32)
        assertTrue(prep.scale <= 1.0)
        // white pixel maps to +1
        assertEquals(1.0f, prep.tensor[0], 1e-6f)
    }

    @Test
    fun decodesSingleLineWithShrinkExpansion() {
        val pw = 60
        val ph = 20
        val prob = FloatArray(pw * ph)
        for (y in 8 until 12) for (x in 2 until 20) prob[y * pw + x] = 0.9f
        val (boxes, faint) = OcriaDetPost.decodeProbMap(
            prob, pw, ph, prep1to1(pw, ph), pw, ph, mergeGap = 0f, faint = null,
        )
        assertEquals(1, boxes.size)
        assertTrue(faint.isEmpty())
        val e = OcriaDetPost.extent(boxes[0])
        // kernel 18x4 -> line_h = 4/0.4 = 10, d = 3; box x [-1,23] clamped, y [5,15]
        assertEquals(10f, e[3] - e[1], 1e-3f)
        assertEquals(0f, e[0], 1e-3f)
        assertEquals(23f, e[2], 1e-3f)
        // reading-order corners
        assertTrue(boxes[0][0][0] < boxes[0][1][0])
        assertTrue(boxes[0][0][1] < boxes[0][3][1])
    }

    @Test
    fun faintTokenInRowIsCandidate() {
        val pw = 60
        val ph = 20
        val prob = FloatArray(pw * ph)
        for (y in 8 until 12) for (x in 2 until 20) prob[y * pw + x] = 0.9f
        for (y in 8 until 12) prob[y * pw + 40] = 0.13f
        val (boxes, faint) = OcriaDetPost.decodeProbMap(
            prob, pw, ph, prep1to1(pw, ph), pw, ph, mergeGap = 0f,
        )
        assertEquals(1, boxes.size)
        assertEquals(1, faint.size)
        val row = OcriaDetPost.extent(boxes[0])
        val f = OcriaDetPost.extent(faint[0])
        // candidate takes the row's band with a side margin around x=40
        assertEquals(row[1], f[1], 1e-3f)
        assertEquals(row[3], f[3], 1e-3f)
        assertTrue(f[0] < 40f && f[2] > 41f)
    }

    @Test
    fun faintOffRowOrTouchingIsNotCandidate() {
        val pw = 60
        val ph = 20
        val prob = FloatArray(pw * ph)
        for (y in 8 until 12) for (x in 2 until 20) prob[y * pw + x] = 0.9f
        prob[18 * pw + 40] = 0.2f
        prob[19 * pw + 40] = 0.2f
        prob[10 * pw + 20] = 0.2f // touching the detected line
        for (y in 0 until 20) prob[y * pw + 50] = 0.2f // taller than the row
        val (_, faint) = OcriaDetPost.decodeProbMap(
            prob, pw, ph, prep1to1(pw, ph), pw, ph, mergeGap = 0f,
        )
        assertTrue(faint.isEmpty())
    }

    @Test
    fun mergeCollinearJoinsAdjacentFragments() {
        val a = rect(0f, 10f, 60f, 22f)
        val b = rect(64f, 10f, 120f, 22f)
        val merged = OcriaDetPost.mergeCollinear(listOf(a, b), gap = 0.6f)
        assertEquals(1, merged.size)
        val e = OcriaDetPost.extent(merged[0])
        assertEquals(0f, e[0], 1e-3f)
        assertEquals(120f, e[2], 1e-3f)
    }

    @Test
    fun mergeCollinearKeepsDistantBoxes() {
        val a = rect(0f, 10f, 60f, 22f)
        val b = rect(200f, 10f, 260f, 22f)
        assertEquals(2, OcriaDetPost.mergeCollinear(listOf(a, b), gap = 0.6f).size)
    }

    @Test
    fun mergeScalesDropsBlobOverStackedLines() {
        val coarse = listOf(rect(0f, 0f, 200f, 30f))
        val fine = listOf(
            rect(0f, 0f, 200f, 10f),
            rect(0f, 10f, 200f, 20f),
            rect(0f, 20f, 180f, 30f),
        )
        val merged = OcriaDetPost.mergeScales(coarse, fine, 30f)
        assertEquals(3, merged.size)
        assertEquals(fine[0][2][0], merged[0][2][0], 1e-4f)
    }

    @Test
    fun mergeScalesKeepsHeadlineWhole() {
        val coarse = listOf(rect(0f, 0f, 400f, 80f))
        val fine = listOf(
            rect(0f, 5f, 150f, 75f),
            rect(170f, 5f, 400f, 75f),
            rect(0f, 100f, 300f, 112f),
        )
        val merged = OcriaDetPost.mergeScales(coarse, fine, 30f)
        assertEquals(2, merged.size)
        assertEquals(80f, OcriaDetPost.extent(merged[0])[3], 1e-3f)
        assertEquals(100f, OcriaDetPost.extent(merged[1])[1], 1e-3f)
        // only the first word found: coarse line kept alone
        val merged2 = OcriaDetPost.mergeScales(coarse, fine.subList(0, 1), 30f)
        assertEquals(1, merged2.size)
    }

    @Test
    fun mergeScalesLeavesSmallLinesToFinePass() {
        val coarse = listOf(rect(0f, 0f, 400f, 20f))
        val fine = listOf(rect(0f, 2f, 150f, 18f), rect(170f, 2f, 400f, 18f))
        assertEquals(2, OcriaDetPost.mergeScales(coarse, fine, 30f).size)
    }

    @Test
    fun adaptiveSideTriggersOnDenseSmallPrint() {
        // 20 stacked small lines (h=8 at scale 1) covering a dense block
        val boxes = (0 until 20).map { i -> rect(10f, 10f + i * 12f, 590f, 18f + i * 12f) }
        val cfg = AdaptiveConfig()
        val res = OcriaDetPost.adaptiveSide(cfg, 1600, boxes, 1.0, 3200, 1400)
        assertTrue(res != null)
        val (side, smallH) = res!!
        assertEquals(0, side % 32)
        assertTrue(side > 1600)
        assertEquals(8f, smallH, 1e-3f)
    }

    @Test
    fun adaptiveSideSkipsLargeText() {
        val boxes = (0 until 20).map { i -> rect(10f, 10f + i * 40f, 590f, 40f + i * 40f) }
        assertNull(OcriaDetPost.adaptiveSide(AdaptiveConfig(), 1600, boxes, 1.0, 600, 820))
    }

    @Test
    fun orderQuadHandlesRotatedRect() {
        // 45-degree-ish quad; corners must come out TL,TR,BR,BL along long axis
        val q = arrayOf(
            floatArrayOf(50f, 0f),
            floatArrayOf(100f, 50f),
            floatArrayOf(90f, 60f),
            floatArrayOf(40f, 10f),
        )
        val o = OcriaDetPost.orderQuad(q)
        assertTrue(o[1][0] > o[0][0]) // long axis points right
    }
}

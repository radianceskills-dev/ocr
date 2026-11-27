package com.rdskillslab.ocr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetAndRecPreprocTest {

    @Test
    fun detPageToInputPadsToMultipleOf32AndInverts() {
        val w = 100
        val h = 50
        val pixels = ByteArray(w * h) { (-1).toByte() } // all white (255)
        pixels[0] = 0 // top-left black (0)
        val gray = GrayImage(w, h, pixels)
        val inp = DetPost.pageToInput(gray, longSide = 128)
        assertEquals(0, inp.width % 32)
        assertEquals(0, inp.height % 32)
        assertEquals(1.28f, inp.scale, 1e-4f)
        // Top-left was black -> ink ~ 1.0, white -> ink ~ 0.0
        assertTrue(inp.data[0] > 0.5f)
        assertEquals(0f, inp.data[inp.width * inp.height - 1], 1e-5f)
    }

    @Test
    fun detDecodeFindsBoxFromCoreLogits() {
        val h = 16
        val w = 32
        val core = FloatArray(h * w) { -5f }
        val top = FloatArray(h * w) { 4f }
        val bot = FloatArray(h * w) { 4f }
        // Paint a 2x4 core block at y=4..5, x=6..9
        for (y in 4..5) {
            for (x in 6..9) {
                core[y * w + x] = 5f
            }
        }
        val boxes = DetPost.decode(core, top, bot, h, w)
        assertEquals(1, boxes.size)
        val b = boxes[0]
        assertTrue(b.score > 0.95f)
        assertTrue(b.x0 < 12f && b.x1 > 20f)
        assertTrue(b.y0 < 10f && b.y1 > 10f)
    }

    @Test
    fun recPreprocDarkDetectionAndBatching() {
        val w = 40
        val h = 20
        // Light background (250) with dark text (10)
        val lightBg = ByteArray(w * h) { 250.toByte() }
        for (i in 0 until 20) lightBg[10 * w + i] = 10.toByte()
        assertFalse(RecPreproc.isDarkLine(GrayImage(w, h, lightBg), floatArrayOf(0f, 0f, 39f, 19f)))

        // Dark background (10) with light text (250)
        val darkBg = ByteArray(w * h) { 10.toByte() }
        for (i in 0 until 20) darkBg[10 * w + i] = 250.toByte()
        assertTrue(RecPreproc.isDarkLine(GrayImage(w, h, darkBg), floatArrayOf(0f, 0f, 39f, 19f)))

        val crop = RecPreproc.cropLine(GrayImage(w, h, lightBg), floatArrayOf(2f, 4f, 35f, 16f))
        assertEquals(32, crop.height)
        assertTrue(crop.width >= RecPreproc.WIDTH_MULTIPLE)

        val batches = RecPreproc.widthBatches(intArrayOf(100, 110, 400), maxBatch = 64, maxRatio = 1.3f)
        assertEquals(2, batches.size)
        val padded = RecPreproc.padBatch(listOf(crop))
        assertEquals(1, padded.batchSize)
        assertEquals(0, padded.maxWidth % 8)
    }
}

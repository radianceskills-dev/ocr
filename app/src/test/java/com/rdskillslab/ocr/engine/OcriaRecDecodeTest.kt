package com.rdskillslab.ocr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcriaRecDecodeTest {

    private val chars = listOf("a", "b", " ")

    @Test
    fun ctcCollapseBlankAndRepeats() {
        // ids: a a blank b space space a  → "ab a"
        val ids = longArrayOf(1, 1, 0, 2, 3, 3, 1)
        val conf = floatArrayOf(0.9f, 0.5f, 0f, 0.8f, 0.7f, 0f, 0.6f)
        val read = OcriaRecPreproc.decodeCtcLine(
            ids, conf, 0, 7, lineW = 28, stride = 4, chars = chars, visualRtl = false,
        )
        assertEquals("ab a", read.text)
        // mean over emitted steps only: (0.9+0.8+0.7+0.6)/4
        assertEquals(0.75f, read.conf, 1e-4f)
        assertEquals(2, read.wordSpans.size)
        assertEquals(0f, read.wordSpans[0].first, 1e-4f)
        assertEquals(20f / 28f, read.wordSpans[0].second, 1e-4f)
        assertEquals(20f / 28f, read.wordSpans[1].first, 1e-4f)
        assertEquals(1f, read.wordSpans[1].second, 1e-4f)
    }

    @Test
    fun ctcTruncatesToLineWidthOverStride() {
        val ids = longArrayOf(1, 2, 1, 2)
        val conf = floatArrayOf(0.9f, 0.9f, 0.9f, 0.9f)
        // t = min(8/4, 4) = 2 → only "ab"
        val read = OcriaRecPreproc.decodeCtcLine(
            ids, conf, 0, 4, lineW = 8, stride = 4, chars = chars, visualRtl = false,
        )
        assertEquals("ab", read.text)
    }

    @Test
    fun ctcCharsetIndexIsIdMinusOne() {
        val ids = longArrayOf(3) // id 3 -> chars[2] = " "
        val read = OcriaRecPreproc.decodeCtcLine(
            ids, floatArrayOf(0.9f), 0, 1, lineW = 4, stride = 4, chars = chars, visualRtl = false,
        )
        assertEquals(" ", read.text)
    }

    @Test
    fun ctcEmptyWhenAllBlank() {
        val read = OcriaRecPreproc.decodeCtcLine(
            longArrayOf(0, 0), floatArrayOf(0f, 0f), 0, 2, 8, 4, chars, false,
        )
        assertEquals("", read.text)
        assertEquals(0f, read.conf, 1e-6f)
    }

    @Test
    fun prepLineScalesAspectAndClamps() {
        val crop = RgbImage(100, 10, 1, ByteArray(100 * 10) { 200.toByte() })
        val line = OcriaRecPreproc.prepLine(crop)
        assertEquals(32, line.h)
        assertEquals(320, line.w)
        val tiny = OcriaRecPreproc.prepLine(RgbImage(2, 32, 1, ByteArray(64)))
        assertEquals(8, tiny.w) // clamped to stride*2
        val huge = OcriaRecPreproc.prepLine(RgbImage(4000, 32, 1, ByteArray(4000 * 32)))
        assertEquals(1280, huge.w)
    }

    @Test
    fun packRecBatchPadsWhite() {
        val l = RgbImage(4, 32, 1, ByteArray(4 * 32) { 0.toByte() }) // black
        val x = OcriaRecPreproc.packRecBatch(listOf(l), intArrayOf(0), 128)
        assertEquals(-1.0f, x[0], 1e-6f)
        assertEquals(1.0f, x[4], 1e-6f) // right padding is white
        assertEquals(1.0f, x[127], 1e-6f)
    }

    @Test
    fun routerCropTilesShortLines() {
        val crop = RgbImage(16, 32, 1, ByteArray(16 * 32) { i -> if (i % 16 == 0) 0 else 255.toByte() })
        val x = OcriaRecPreproc.prepRouterCrop(crop)
        assertEquals(32 * 512, x.size)
        // column 0 black tiles at 0, 16, 32...
        assertEquals(-1.0f, x[0], 1e-6f)
        assertEquals(-1.0f, x[16], 1e-6f)
        assertEquals(1.0f, x[1], 1e-6f)
    }

    @Test
    fun cropQuadAxisAligned() {
        val img = RgbImage(60, 40, 3, ByteArray(60 * 40 * 3) { 128.toByte() })
        val q = arrayOf(
            floatArrayOf(10f, 5f),
            floatArrayOf(50f, 5f),
            floatArrayOf(50f, 15f),
            floatArrayOf(10f, 15f),
        )
        val crop = OcriaRecPreproc.cropQuad(img, q)
        assertEquals(40, crop.w)
        assertEquals(10, crop.h)
    }

    @Test
    fun cropQuadVerticalTurnsHorizontal() {
        val img = RgbImage(40, 60, 3, ByteArray(40 * 60 * 3) { 128.toByte() })
        val q = arrayOf(
            floatArrayOf(10f, 5f),
            floatArrayOf(20f, 5f),
            floatArrayOf(20f, 55f),
            floatArrayOf(10f, 55f),
        )
        val crop = OcriaRecPreproc.cropQuad(img, q)
        assertEquals(50, crop.w)
        assertEquals(10, crop.h)
    }

    @Test
    fun wordBoxesNeedOneSpanPerWord() {
        val pts = arrayOf(
            floatArrayOf(0f, 0f),
            floatArrayOf(100f, 0f),
            floatArrayOf(100f, 10f),
            floatArrayOf(0f, 10f),
        )
        val spans = listOf(Pair(0f, 0.4f), Pair(0.5f, 1f))
        val words = OcriaRecPreproc.wordBoxes("hello world", spans, pts)
        assertEquals(2, words.size)
        assertEquals("hello", words[0].text)
        assertEquals(0f, words[0].bbox[0], 1e-4f)
        assertEquals(40f, words[0].bbox[2], 1e-4f)
        assertEquals(50f, words[1].bbox[0], 1e-4f)
        assertTrue(OcriaRecPreproc.wordBoxes("hello world", listOf(Pair(0f, 1f)), pts).isEmpty())
        assertTrue(OcriaRecPreproc.wordBoxes("hello", spans, pts).isEmpty())
    }
}

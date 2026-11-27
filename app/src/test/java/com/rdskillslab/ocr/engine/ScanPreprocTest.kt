package com.rdskillslab.ocr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Conservative scan contrast recovery: acts only on faint pages, no-op on full-range input. */
class ScanPreprocTest {

    private fun img(fill: (Int) -> Int): GrayImage {
        val px = ByteArray(1000) { fill(it).toByte() }
        return GrayImage(100, 10, px)
    }

    @Test
    fun faintScanIsStretched() {
        val faint = img { if (it % 10 == 0) 120 else 200 }
        val out = ScanPreproc.normalize(faint)
        val ink = out.pixels[0].toInt() and 0xFF
        val bg = out.pixels[1].toInt() and 0xFF
        assertTrue("ink darkened (was 120, got $ink)", ink < 60)
        assertTrue("background whitened (was 200, got $bg)", bg > 200)
    }

    @Test
    fun fullRangePageUnchanged() {
        val normal = img { if (it % 10 == 0) 30 else 250 }
        assertSame(normal, ScanPreproc.normalize(normal))
    }

    @Test
    fun flatPageUnchanged() {
        val flat = img { 128 }
        assertSame(flat, ScanPreproc.normalize(flat))
    }

    @Test
    fun dimensionsPreserved() {
        val faint = img { if (it % 10 == 0) 120 else 200 }
        val out = ScanPreproc.normalize(faint)
        assertEquals(100, out.width)
        assertEquals(10, out.height)
        assertEquals(1000, out.pixels.size)
    }
}

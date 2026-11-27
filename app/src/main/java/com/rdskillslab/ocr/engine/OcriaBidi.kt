package com.rdskillslab.ocr.engine

import java.text.Bidi

/**
 * Bidirectional text helpers for OCRia-nano-1 (`rec_rtl` outputs visual order).
 * Mirrors `ocr/ocria/rec.rs` (`visual_to_logical`) and `bidi.rs`.
 */
object OcriaBidi {

    fun isRtlChar(ch: Char): Boolean {
        val cp = ch.code
        return (cp in 0x0590..0x08FF) || (cp in 0xFB1D..0xFEFF)
    }

    fun isStrongLtrChar(ch: Char): Boolean =
        Character.isLetter(ch) && !isRtlChar(ch)

    fun isRtlText(s: String): Boolean {
        var rtl = 0
        var ltr = 0
        for (ch in s) {
            if (isRtlChar(ch)) rtl++
            else if (isStrongLtrChar(ch)) ltr++
        }
        return rtl > ltr
    }

    /**
     * Reorders a visual-order RTL recognition string into logical Unicode order
     * using UBA with an RTL paragraph base level (matching python-bidi `get_display(s, base_dir="R")`).
     */
    fun visualToLogical(s: String): String {
        if (s.isEmpty() || !s.any { isRtlChar(it) }) return s
        val bidi = Bidi(s, Bidi.DIRECTION_RIGHT_TO_LEFT)
        val runCount = bidi.runCount
        val levels = ByteArray(runCount)
        val runs = Array(runCount) { i ->
            levels[i] = bidi.getRunLevel(i).toByte()
            val start = bidi.getRunStart(i)
            val limit = bidi.getRunLimit(i)
            val sub = s.substring(start, limit)
            if ((levels[i].toInt() and 1) == 1) sub.reversed() else sub
        }
        Bidi.reorderVisually(levels, 0, runs, 0, runCount)
        val sb = StringBuilder(s.length)
        for (r in runs) sb.append(r)
        return sb.toString()
    }
}

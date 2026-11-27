package com.rdskillslab.ocr.engine

/**
 * Right-to-left visual <-> logical bidi reordering matching indra_ocr/rtl.py.
 */
object RtlBidi {
    private val MIRROR = mapOf(
        '(' to ')', ')' to '(',
        '[' to ']', ']' to '[',
        '{' to '}', '}' to '{',
        '<' to '>', '>' to '<',
        '«' to '»', '»' to '«',
        '‹' to '›', '›' to '‹',
    )

    fun isRtl(c: Char): Boolean {
        val dir = Character.getDirectionality(c)
        return dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
            dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
    }

    fun isLtr(c: Char): Boolean {
        val dir = Character.getDirectionality(c)
        return dir == Character.DIRECTIONALITY_LEFT_TO_RIGHT ||
            dir == Character.DIRECTIONALITY_EUROPEAN_NUMBER ||
            dir == Character.DIRECTIONALITY_ARABIC_NUMBER
    }

    fun isStrongLtrLetter(c: Char): Boolean =
        Character.getDirectionality(c) == Character.DIRECTIONALITY_LEFT_TO_RIGHT

    fun hasRtl(text: String): Boolean = text.any { isRtl(it) }

    fun rtlBase(text: String): Boolean {
        var r = 0
        var lt = 0
        for (c in text) {
            if (isRtl(c)) r++
            else if (isStrongLtrLetter(c)) lt++
        }
        return r > lt
    }

    private fun isCombiningMark(c: Char): Boolean {
        val type = Character.getType(c)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    fun clusters(text: String): List<String> {
        val out = ArrayList<String>()
        for (c in text) {
            if (out.isNotEmpty() && isCombiningMark(c)) {
                out[out.lastIndex] = out.last() + c
            } else {
                out.add(c.toString())
            }
        }
        return out
    }

    private fun kind(cl: String): Char {
        val c = cl[0]
        return when {
            isRtl(c) -> 'R'
            isLtr(c) -> 'L'
            else -> 'N'
        }
    }

    private fun runs(kinds: List<Char>, strong: Char, stop: Set<Char>): List<Pair<Int, Int>> {
        val spans = ArrayList<Pair<Int, Int>>()
        var start: Int? = null
        var last: Int? = null
        for (i in 0..kinds.size) {
            val k = if (i < kinds.size) kinds[i] else '#'
            if (k == strong) {
                if (start == null) start = i
                last = i
            } else if (k in stop || k == '#') {
                if (start != null && last != null) {
                    spans.add(start to (last + 1))
                }
                start = null
                last = null
            }
        }
        return spans
    }

    private fun mirrorCluster(cl: String): String {
        val m = MIRROR[cl[0]] ?: cl[0]
        return if (cl.length == 1) m.toString() else m + cl.substring(1)
    }

    fun flip(text: String, mirror: Boolean = true, baseRtl: Boolean? = null): String {
        if (!hasRtl(text)) return text
        val cls = clusters(text)
        val kinds = cls.map { kind(it) }
        val useRtl = baseRtl ?: rtlBase(text)
        if (useRtl) {
            val units = ArrayList<String>()
            val spans = runs(kinds, 'L', setOf('R')) + listOf(cls.size to cls.size)
            var i = 0
            for ((a, b) in spans) {
                for (j in i until a) {
                    units.add(if (mirror) mirrorCluster(cls[j]) else cls[j])
                }
                if (a < b) {
                    units.add(cls.subList(a, b).joinToString(""))
                }
                i = b
            }
            return units.asReversed().joinToString("")
        }
        val out = cls.toMutableList()
        for ((a, b) in runs(kinds, 'R', setOf('L'))) {
            val seg = cls.subList(a, b).asReversed()
            for (idx in a until b) {
                val item = seg[idx - a]
                out[idx] = if (mirror) mirrorCluster(item) else item
            }
        }
        return out.joinToString("")
    }
}

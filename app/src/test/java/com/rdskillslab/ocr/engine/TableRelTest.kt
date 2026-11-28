package com.rdskillslab.ocr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Native Indra v1.2.0 table structure: word grouping, span decoding, HTML, clustering, word ids. */
class TableRelTest {

    @Test
    fun wordsOfGroupsTokens() {
        val lines = listOf(
            floatArrayOf(0f, 0f, 200f, 20f) to listOf(TableRel.Tok("Name", 10f), TableRel.Tok(" ", 50f), TableRel.Tok("Age", 120f)),
            floatArrayOf(0f, 30f, 200f, 50f) to listOf(TableRel.Tok("Alice", 10f), TableRel.Tok(" ", 60f), TableRel.Tok("30", 130f)),
        )
        val words = TableRel.wordsOf(lines)
        assertEquals(listOf("Name", "Age", "Alice", "30"), words.map { it.text })
        assertEquals(0, words[0].pos)
        assertEquals(2, words[0].n)
        assertEquals(1, words[1].pos)
    }

    @Test
    fun decode2x2GridWithHeader() {
        val n = 4
        val pair = FloatArray(3 * n * n) { -5f }
        fun setP(k: Int, i: Int, j: Int, v: Float) { pair[(k * n + i) * n + j] = v }
        for (i in 0 until n) setP(0, i, i, 5f)
        for (i in 0 until n) for (j in 0 until n) if (i != j) {
            if (i / 2 == j / 2) setP(1, i, j, 5f)
            if (i % 2 == j % 2) setP(2, i, j, 5f)
        }
        val tags = FloatArray(n * 2) { -5f }
        tags[0] = 5f; tags[2] = 5f // words 0,1 header (TAG_HEAD index 0)
        val boxes = arrayOf(
            floatArrayOf(0f, 0f, 40f, 20f), floatArrayOf(100f, 0f, 140f, 20f),
            floatArrayOf(0f, 30f, 40f, 50f), floatArrayOf(100f, 30f, 140f, 50f),
        )
        val words = listOf(
            TableRel.TWord(boxes[0], "Name", 0, 0, 2), TableRel.TWord(boxes[1], "Age", 0, 1, 2),
            TableRel.TWord(boxes[2], "Alice", 1, 0, 2), TableRel.TWord(boxes[3], "30", 1, 1, 2),
        )
        val struct = TableRel.decode(pair, tags, boxes, "rel2", words.map { it.text })
        assertNotNull(struct)
        assertEquals(2, struct!!.nRows)
        assertEquals(2, struct.nCols)
        assertEquals(4, struct.cells.size)
        assertEquals(1, struct.nHead)
        val html = TableRel.tableHtml(struct, words)
        assertNotNull(html)
        assertTrue(html!!.contains("<th>Name</th>"))
        assertTrue(html.contains("<td>Alice</td>"))
    }

    @Test
    fun clusterSparseSeparatesComponents() {
        val L = arrayOf(
            floatArrayOf(0f, 3f, -5f, -5f),
            floatArrayOf(3f, 0f, -5f, -5f),
            floatArrayOf(-5f, -5f, 0f, 4f),
            floatArrayOf(-5f, -5f, 4f, 0f),
        )
        assertEquals(2, TableRel.clusterSparse(L).size)
    }

    @Test
    fun wordIdsHashLatinZeroNonLatin() {
        val ids = TableRel.wordIds(listOf("Hello", "123", "မြန်မာ"), 1000)
        assertTrue(ids[0] > 0)
        assertTrue(ids[1] > 0)
        assertEquals(0L, ids[2])
    }

    @Test
    fun refineTextFeaturesNumberForm() {
        val f = TableRel.refineTextFeatures(listOf("1,234.5", "Name:", "n/a"))
        assertEquals(1f, f[0][0], 1e-4f) // has digit
        assertEquals(1f, f[0][3], 1e-4f) // number form
        assertEquals(1f, f[1][7], 1e-4f) // ends with ':'
        assertEquals(1f, f[2][11], 1e-4f) // dash / n/a
    }
}

package com.rdskillslab.ocr.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderAndLayoutTest {

    @Test
    fun decodeOrderFollowsPairwiseLogits() {
        // 3 items where desired order is [2, 0, 1]
        val n = 3
        val a = FloatArray(n * n)
        fun setBefore(i: Int, j: Int) {
            a[i * n + j] = 4.0f
            a[j * n + i] = -4.0f
        }
        setBefore(2, 0)
        setBefore(2, 1)
        setBefore(0, 1)

        val ord = OrderPost.decodeOrder(a, n)
        assertArrayEquals(intArrayOf(2, 0, 1), ord)
    }

    @Test
    fun xycutOrdersTwoColumnsLeftThenRight() {
        val boxes = listOf(
            floatArrayOf(10f, 50f, 90f, 65f),   // col 1 line 2
            floatArrayOf(120f, 10f, 200f, 25f), // col 2 line 1
            floatArrayOf(10f, 10f, 90f, 25f),   // col 1 line 1
            floatArrayOf(120f, 50f, 200f, 65f), // col 2 line 2
        )
        val ord = OrderPost.orderXycut(boxes)
        assertArrayEquals(intArrayOf(2, 0, 1, 3), ord)
    }

    @Test
    fun layoutPostJoinsHyphensAndBuildsTableAndMarkdown() {
        assertEquals("hello world", LayoutPost.joinLines(listOf("hel-", "lo", "world")))
        assertEquals("你好世界", LayoutPost.joinLines(listOf("你好", "世界")))

        val tblBoxes = listOf(
            floatArrayOf(0f, 0f, 40f, 15f),
            floatArrayOf(50f, 0f, 90f, 15f),
            floatArrayOf(0f, 20f, 40f, 35f),
            floatArrayOf(50f, 20f, 90f, 35f),
        )
        val tblTexts = listOf("Name", "Score", "Alice", "95")
        val html = LayoutPost.tableHtml(tblBoxes, tblTexts)
        assertTrue(html.contains("<table>"))
        assertTrue(html.contains("<th>Name</th><th>Score</th>"))
        assertTrue(html.contains("<td>Alice</td><td>95</td>"))

        val n = 2
        val cls = FloatArray(n * OrderPost.BLOCK_CLASSES.size)
        val secIdx = OrderPost.BLOCK_CLASSES.indexOf("Section-Header")
        val txtIdx = OrderPost.BLOCK_CLASSES.indexOf("Text")
        cls[0 * OrderPost.BLOCK_CLASSES.size + secIdx] = 5f
        cls[1 * OrderPost.BLOCK_CLASSES.size + txtIdx] = 5f
        val same = floatArrayOf(1f, -5f, -5f, 1f)
        val md = LayoutPost.pageMarkdown(
            boxes = listOf(floatArrayOf(0f, 0f, 100f, 20f), floatArrayOf(0f, 30f, 100f, 45f)),
            texts = listOf("Introduction", "Body text."),
            order = intArrayOf(0, 1),
            clsLogits = cls,
            same = same,
            n = n,
            numClasses = OrderPost.BLOCK_CLASSES.size,
        )
        assertEquals("## Introduction\n\nBody text.", md)
    }
}

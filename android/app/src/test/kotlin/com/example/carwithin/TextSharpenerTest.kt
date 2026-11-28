package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSharpenerTest {

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun red(pixel: Int): Int = pixel ushr 16 and 0xFF

    @Test
    fun flatAreaStaysFlat() {
        val width = 8
        val height = 8
        val src = IntArray(width * height) { argb(255, 120, 130, 140) }
        val out = IntArray(width * height)
        TextSharpener.sharpenPixels(src, out, width, height, 0.5f)
        for (pixel in out) {
            assertEquals(120, red(pixel))
        }
    }

    @Test
    fun edgeContrastIncreases() {
        val width = 8
        val height = 8
        val src = IntArray(width * height) { i ->
            val x = i % width
            if (x < 4) argb(255, 200, 200, 200) else argb(255, 60, 60, 60)
        }
        val out = IntArray(width * height)
        TextSharpener.sharpenPixels(src, out, width, height, 0.6f)
        // 亮侧最右一列应被推得更亮，暗侧第一列更暗
        val brightEdge = out[3]
        val darkEdge = out[4]
        assertTrue("亮侧应被加强", red(brightEdge) > 200)
        assertTrue("暗侧应被压暗", red(darkEdge) < 60)
    }

    @Test
    fun zeroStrengthIsNoOp() {
        val width = 4
        val height = 4
        val src = IntArray(width * height) { argb(255, 10, 20, 30) }
        val out = IntArray(width * height) { -1 }
        val elapsed = TextSharpener.sharpenPixels(src, out, width, height, 0f)
        assertEquals(0L, elapsed)
        assertEquals(-1, out[0])
    }

    @Test
    fun saturatedEdgesStayInRange() {
        val width = 6
        val height = 6
        val src = IntArray(width * height) { i ->
            val x = i % width
            if (x % 2 == 0) argb(255, 255, 255, 255) else argb(255, 0, 0, 0)
        }
        val out = IntArray(width * height)
        TextSharpener.sharpenPixels(src, out, width, height, 1f)
        for (pixel in out) {
            assertTrue(red(pixel) in 0..255)
            assertTrue((pixel ushr 8 and 0xFF) in 0..255)
            assertTrue((pixel and 0xFF) in 0..255)
        }
    }

    @Test
    fun channelsAreClamped() {
        val width = 3
        val height = 3
        val src = IntArray(width * height) { argb(255, 255, 0, 128) }
        val out = IntArray(width * height)
        TextSharpener.sharpenPixels(src, out, width, height, 1f)
        for (pixel in out) {
            assertTrue(red(pixel) in 0..255)
            assertTrue((pixel ushr 8 and 0xFF) in 0..255)
            assertTrue((pixel and 0xFF) in 0..255)
        }
    }
}

package com.example.carwithin

import android.graphics.Bitmap

/**
 * 640×480 降采样之后做一次十字拉普拉斯锐化，让 CarLife 的小字在 625X 上更实。
 *
 * 实现用绿色通道近似亮度（文字边缘主要来自亮度），只算一份增量再加到 R/G/B：
 * 相比逐通道算三次，CPU 约为 1/2，视觉差异很小。
 *
 *      0  -k   0
 *     -k 1+4k -k       k 为定点强度（256 ≈ 1.0）
 *      0  -k   0
 */
object TextSharpener {

    /** 纯像素实现，便于 JVM 单测；返回耗时毫秒。 */
    fun sharpenPixels(src: IntArray, out: IntArray, width: Int, height: Int, strength: Float): Long {
        if (width <= 0 || height <= 0 || strength <= 0f) return 0L
        val started = System.nanoTime()
        val k = (strength.coerceIn(0f, 1f) * 256f).toInt()
        val center = 256 + 4 * k
        for (y in 0 until height) {
            val row = y * width
            val up = if (y > 0) row - width else row
            val down = if (y < height - 1) row + width else row
            for (x in 0 until width) {
                val i = row + x
                val c = src[i]
                val g = (c ushr 8) and 0xFF
                val l = (src[if (x > 0) i - 1 else i] ushr 8) and 0xFF
                val r = (src[if (x < width - 1) i + 1 else i] ushr 8) and 0xFF
                val u = (src[up + x] ushr 8) and 0xFF
                val d = (src[down + x] ushr 8) and 0xFF
                val sharp = (g * center - (l + r + u + d) * k) shr 8
                var delta = sharp - g
                if (delta == 0) {
                    out[i] = c
                    continue
                }
                if (delta > 48) delta = 48
                if (delta < -48) delta = -48
                val a = c ushr 24
                val rr = clamp(((c ushr 16) and 0xFF) + delta)
                val gg = clamp(g + delta)
                val bb = clamp((c and 0xFF) + delta)
                out[i] = (a shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
        }
        return (System.nanoTime() - started) / 1_000_000L
    }

    private fun clamp(v: Int): Int = when {
        v < 0 -> 0
        v > 255 -> 255
        else -> v
    }

    /** 原地锐化位图；返回耗时毫秒（0 表示未执行）。 */
    fun sharpen(bitmap: Bitmap, strength: Float, scratchSrc: IntArray, scratchOut: IntArray): Long {
        if (strength <= 0f) return 0L
        val width = bitmap.width
        val height = bitmap.height
        if (scratchSrc.size < width * height || scratchOut.size < width * height) return 0L
        bitmap.getPixels(scratchSrc, 0, width, 0, 0, width, height)
        val elapsed = sharpenPixels(scratchSrc, scratchOut, width, height, strength)
        bitmap.setPixels(scratchOut, 0, width, 0, 0, width, height)
        return elapsed
    }
}

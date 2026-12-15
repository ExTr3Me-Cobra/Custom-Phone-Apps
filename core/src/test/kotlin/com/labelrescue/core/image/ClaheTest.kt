package com.labelrescue.core.image

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/** The faster contrast boost must give exactly the same bytes as the plain per-pixel version. */
class ClaheTest {
    private fun reference(img: GrayImage, tilesX: Int = 8, tilesY: Int = 8, clipLimit: Double = 2.5): GrayImage {
        val tx = max(1, min(tilesX, img.width / 8)); val ty = max(1, min(tilesY, img.height / 8))
        val tw = (img.width + tx - 1) / tx; val th = (img.height + ty - 1) / ty
        val maps = Array(ty) { Array(tx) { IntArray(256) } }
        for (j in 0 until ty) for (i in 0 until tx) {
            val hist = IntArray(256)
            val x0 = i * tw; val y0 = j * th
            val x1 = min(img.width, x0 + tw); val y1 = min(img.height, y0 + th)
            var n = 0
            for (y in y0 until y1) for (x in x0 until x1) { hist[img[x, y]]++; n++ }
            if (n == 0) { for (v in 0..255) maps[j][i][v] = v; continue }
            val limit = max(1, (clipLimit * n / 256).toInt())
            var excess = 0
            for (v in 0..255) if (hist[v] > limit) { excess += hist[v] - limit; hist[v] = limit }
            val add = excess / 256; val rem = excess % 256
            for (v in 0..255) hist[v] += add + if (v < rem) 1 else 0
            var cum = 0
            for (v in 0..255) { cum += hist[v]; maps[j][i][v] = (cum * 255L / n).toInt() }
        }
        val out = GrayImage(img.width, img.height)
        for (y in 0 until img.height) {
            val gy = (y - th / 2.0) / th
            val j0 = gy.toInt().coerceIn(0, ty - 1); val j1 = min(j0 + 1, ty - 1)
            val wy = (gy - j0).coerceIn(0.0, 1.0)
            for (x in 0 until img.width) {
                val gx = (x - tw / 2.0) / tw
                val i0 = gx.toInt().coerceIn(0, tx - 1); val i1 = min(i0 + 1, tx - 1)
                val wx = (gx - i0).coerceIn(0.0, 1.0)
                val v = img[x, y]
                val top = maps[j0][i0][v] * (1 - wx) + maps[j0][i1][v] * wx
                val bot = maps[j1][i0][v] * (1 - wx) + maps[j1][i1][v] * wx
                out[x, y] = (top * (1 - wy) + bot * wy).roundToInt()
            }
        }
        return out
    }

    @Test
    fun claheIsBitIdentical() {
        val rnd = Random(1215)
        repeat(60) {
            val w = rnd.nextInt(1, 500); val h = rnd.nextInt(1, 500)
            // Smooth gradients plus noise, so the tile tables differ.
            val img = GrayImage(w, h, ByteArray(w * h) { k -> ((k % w) * 3 + (k / w) * 2 + rnd.nextInt(40)).coerceIn(0, 255).toByte() })
            val tiles = rnd.nextInt(1, 10)
            assertArrayEquals("${w}x$h t$tiles", reference(img, tiles, tiles).data, Filters.clahe(img, tiles, tiles).data)
        }
        val big = GrayImage(2400, 1800, ByteArray(2400 * 1800) { rnd.nextInt(256).toByte() })
        assertArrayEquals(reference(big).data, Filters.clahe(big).data)
    }
}

package com.labelrescue.core.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ImageTest {
    private fun gradient(w: Int, h: Int) = GrayImage(w, h).also { for (y in 0 until h) for (x in 0 until w) it[x, y] = (x * 3 + y * 5) % 256 }

    @Test fun rotate90TransformsMapBack() {
        val img = gradient(30, 20)
        for (t in 0..3) {
            val (r, back) = img.rotated90(t)
            for ((x, y) in listOf(0 to 0, r.width - 1 to 0, 3 to 7, r.width - 1 to r.height - 1)) {
                val ox = back.mapX(x.toDouble(), y.toDouble()).toInt(); val oy = back.mapY(x.toDouble(), y.toDouble()).toInt()
                assertEquals("t=$t ($x,$y)", img[ox, oy], r[x, y])
            }
        }
    }

    @Test fun arbitraryRotationTransformMapsBack() {
        val img = gradient(80, 50)
        val (r, back) = img.rotated(7.0)
        val x = r.width / 2 + 5; val y = r.height / 2 - 3
        val v = img.sample(back.mapX(x.toDouble(), y.toDouble()), back.mapY(x.toDouble(), y.toDouble()))
        assertTrue(abs(v - r[x, y]) <= 1.0)
    }

    @Test fun affineComposition() {
        val a = Affine.translate(10.0, 5.0)
        val s = Affine.scale(2.0)
        val c = s.then(a) // scale, then translate
        assertEquals(14.0, c.mapX(2.0, 0.0), 1e-9)
        assertEquals(9.0, c.mapY(0.0, 2.0), 1e-9)
    }

    @Test fun filtersKeepSize() {
        val img = gradient(64, 40)
        for (f in listOf(Filters.clahe(img), Filters.adaptiveThreshold(img), Filters.sharpen(img), Filters.normalize(img), Filters.boxBlur(img, 2))) {
            assertEquals(64, f.width); assertEquals(40, f.height)
        }
        val t = Filters.adaptiveThreshold(img)
        assertTrue(t.data.all { (it.toInt() and 0xFF) == 0 || (it.toInt() and 0xFF) == 255 })
    }

    @Test fun variantsMapToFrame() {
        val img = gradient(400, 300)
        val vs = Variants.make(img, IntRect(100, 50, 300, 150))
        assertTrue(vs.size >= 6)
        val g = vs.first { it.name == "gray" }
        assertEquals(100.0, g.toFrame.mapX(0.0, 0.0), 1e-9)
        val up = vs.first { it.name.startsWith("upscale") }
        assertEquals(300.0, up.toFrame.mapX(up.image.width.toDouble(), 0.0), 1.0)
    }

    /** Audit A12: building only some variants gives exactly the images a full build gives for those names. */
    @Test fun lazyVariantsMatchFullBuild() {
        val rnd = java.util.Random(11)
        fun noisy(w: Int, h: Int) = GrayImage(w, h).also { im ->
            for (y in 0 until h) for (x in 0 until w) im[x, y] = ((x * 7 + y * 3) % 200 + rnd.nextInt(40) + if ((x + 2 * y) % 37 < 3) -60 else 0).coerceIn(0, 255)
        }
        val restore = { g: GrayImage -> Filters.boxBlur(g, 1) }
        val names = listOf("gray", "clahe", "sharpen", "threshold", "restored", "upscale2x", "upscale3x", "deskew", "rot-3", "rot+3", "rot-2", "rot+2")
        val sets = listOf(setOf("gray"), setOf("gray", "clahe"), setOf("threshold"), setOf("deskew", "rot+3"),
            setOf("gray", "clahe", "threshold", "upscale2x", "upscale3x"), names.toSet(), setOf("restored", "sharpen"))
        for ((img, region) in listOf(noisy(400, 300) to IntRect(100, 50, 300, 150), noisy(900, 700) to null, noisy(1500, 300) to null,
                noisy(600, 400).rotated(4.0).first to null)) {
            for (opt in listOf(Variants.Options(), Variants.Options(maxSide = 2400, upscaleBelow = 1600, rotations = listOf(-2.0, 2.0), restore = restore),
                    Variants.Options(maxSide = 500, includeThreshold = false), Variants.Options(maxSide = 1600, rotations = emptyList()))) {
                val full = Variants.make(img, region, opt)
                for (s in sets) {
                    val want = full.filter { it.name in s }
                    val got = Variants.make(img, region, opt, s)
                    assertEquals(want.map { it.name }, got.map { it.name })
                    for ((a, b) in want.zip(got)) {
                        assertEquals(a.toFrame, b.toFrame)
                        assertEquals(a.image.width, b.image.width); assertEquals(a.image.height, b.image.height)
                        assertTrue("${a.name} pixels differ", a.image.data.contentEquals(b.image.data))
                    }
                }
            }
        }
        assertTrue(Variants.make(noisy(600, 400).rotated(4.0).first, null, Variants.Options()).any { it.name == "deskew" })
    }
}

package com.labelrescue.core.image

import com.labelrescue.core.image.LabelCorners.Pt
import kotlin.math.hypot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelCornersTest {
    /** A white four-sided label with dark print on grey cardboard. */
    private fun photo(w: Int, h: Int, corners: List<Pt>, paper: Int = 235, board: Int = 120): GrayImage {
        val img = GrayImage(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            val inside = inside(corners, x + 0.5, y + 0.5)
            // Print keeps a white margin from the paper's edge, as on a real label.
            val print = inside && (y / 9) % 4 == 0 && (x / 5) % 3 != 0 &&
                listOf(-15 to 0, 15 to 0, 0 to -15, 0 to 15).all { (dx, dy) -> inside(corners, x + dx + 0.5, y + dy + 0.5) }
            img[x, y] = if (!inside) board + ((x * 7 + y * 13) % 11) else if (print) 30 else paper
        }
        return img
    }

    private fun inside(p: List<Pt>, x: Double, y: Double): Boolean {
        var c = false
        for (i in p.indices) {
            val a = p[i]; val b = p[(i + 1) % p.size]
            if ((a.y > y) != (b.y > y) && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) c = !c
        }
        return c
    }

    private fun near(a: Pt, b: Pt, tol: Double) = hypot(a.x - b.x, a.y - b.y) <= tol

    @Test
    fun findsTheCornersOfATiltedLabel() {
        val c = listOf(Pt(260.0, 180.0), Pt(1150.0, 240.0), Pt(1080.0, 820.0), Pt(200.0, 700.0))
        var why = ""; val q = LabelCorners.find(photo(1400, 1000, c), why = { why = it }); assertNotNull(why, q); q!!
        for ((got, want) in q.points.zip(c)) assertTrue("corner $got vs $want", near(got, want, 12.0))
    }

    @Test
    fun aClippedCornerStillGivesTheLabelCorner() {
        // Top-right corner folded away: the outline has five sides, the label's own corner is where its edges meet.
        val c = listOf(Pt(260.0, 180.0), Pt(1050.0, 233.0), Pt(1140.0, 330.0), Pt(1080.0, 820.0), Pt(200.0, 700.0))
        var why = ""; val q = LabelCorners.find(photo(1400, 1000, c), why = { why = it }); assertNotNull(why, q); q!!
        assertTrue("tr ${q.tr}", near(q.tr, Pt(1150.0, 240.0), 25.0))
        assertTrue("bl ${q.bl}", near(q.bl, Pt(200.0, 700.0), 12.0))
    }

    @Test
    fun aLabelFillingThePhotoIsNotWarped() {
        val c = listOf(Pt(-50.0, -40.0), Pt(1450.0, -40.0), Pt(1450.0, 1040.0), Pt(-50.0, 1040.0))
        assertNull(LabelCorners.find(photo(1400, 1000, c)))
    }

    @Test
    fun aBlankPhotoGivesUp() {
        val img = GrayImage(800, 600); for (i in img.data.indices) img.data[i] = 128.toByte()
        assertNull(LabelCorners.find(img))
    }

    @Test
    fun warpMakesTheLabelUpright() {
        val c = listOf(Pt(260.0, 180.0), Pt(1150.0, 240.0), Pt(1080.0, 820.0), Pt(200.0, 700.0))
        val img = photo(1400, 1000, c)
        val q = LabelCorners.find(img)!!
        val out = LabelCorners.warp(img, q)
        // Inside the warped label (away from its edges) only paper and print remain, no cardboard grey.
        var board = 0; var n = 0
        for (y in out.height / 20 until out.height * 19 / 20 step 3) for (x in out.width / 20 until out.width * 19 / 20 step 3) {
            n++; val v = out[x, y]; if (v in 100..140) board++
        }
        assertTrue("cardboard inside the warped label: $board of $n", board < n / 50)
        // Corners map back exactly.
        val m = LabelCorners.homography(q, out.width, out.height)
        fun map(x: Double, y: Double): Pt { val d = m[6] * x + m[7] * y + m[8]; return Pt((m[0] * x + m[1] * y + m[2]) / d, (m[3] * x + m[4] * y + m[5]) / d) }
        assertTrue(near(map(out.width.toDouble(), out.height.toDouble()), q.br, 0.01))
    }

    @Test fun aCornerSnappedUpTheSideIsNotAFlatLabel() {
        // Eye check Dec 13: a bottom corner landing half way up a side gave a diagonal bottom edge and a skewed warp.
        val good = LabelCorners.Quad(LabelCorners.Pt(100.0, 100.0), LabelCorners.Pt(900.0, 120.0), LabelCorners.Pt(890.0, 700.0), LabelCorners.Pt(110.0, 690.0))
        val snapped = LabelCorners.Quad(LabelCorners.Pt(100.0, 100.0), LabelCorners.Pt(900.0, 120.0), LabelCorners.Pt(890.0, 700.0), LabelCorners.Pt(105.0, 400.0))
        val (b1, r1) = LabelCorners.shape(good)
        val (b2, r2) = LabelCorners.shape(snapped)
        assertTrue("good $b1 $r1", b1 <= LabelCorners.MAX_BEND && r1 >= LabelCorners.MIN_SIDE_RATIO)
        assertFalse("snapped $b2 $r2", b2 <= LabelCorners.MAX_BEND && r2 >= LabelCorners.MIN_SIDE_RATIO)
    }
}

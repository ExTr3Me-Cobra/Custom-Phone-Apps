package com.labelrescue.core.ups

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.CharCrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpsCharacterCropperTest {
    private val number = "1Z999AA10123456784"

    /** White line with one dark block per character, printed in UPS groups (1Z 999 AA1 01 2345 678 4). */
    private fun line(): Pair<GrayImage, List<IntRect>> {
        val img = GrayImage(400, 60)
        for (y in 0 until 60) for (x in 0 until 400) img[x, y] = 235
        val groups = listOf(2, 3, 3, 2, 4, 3, 1)
        val boxes = ArrayList<IntRect>()
        var x = 20
        for (g in groups) {
            repeat(g) {
                val r = IntRect(x, 20, x + 9, 40)
                for (yy in r.top until r.bottom) for (xx in r.left until r.right) img[xx, yy] = 20
                boxes += IntRect(r.left - 1, r.top - 2, r.right + 1, r.bottom + 2)
                x += 13
            }
            x += 8
        }
        return img to boxes
    }

    @Test fun cutsOneCrop_perCharacter_withInkCentred() {
        val (img, boxes) = line()
        val r = UpsCharacterCropper.cut(img, boxes, number)
        assertNotNull(r)
        assertEquals(18, r!!.crops.size)
        val s = CharCrop.SIZE
        for ((i, c) in r.crops.withIndex()) {
            var ink = 0.0; var cx = 0.0
            for (p in c.indices) { ink += c[p]; cx += c[p] * (p % s) }
            assertTrue("crop $i has ink", ink > 10)
            assertTrue("crop $i ink centred (${cx / ink})", kotlin.math.abs(cx / ink - s / 2.0) < s / 4.0)
        }
    }

    @Test fun refusesMismatchedBoxes() {
        val (img, boxes) = line()
        assertNull(UpsCharacterCropper.cut(img, boxes.drop(1), number))
    }
}

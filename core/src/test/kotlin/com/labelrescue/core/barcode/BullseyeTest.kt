package com.labelrescue.core.barcode

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class BullseyeTest {
    @Test fun findsRingsNotRandomModules() {
        val s = 300
        // MaxiCode-like: random hex-ish dots with a bullseye of 3 dark rings in the middle.
        val rnd = java.util.Random(3)
        val maxi = GrayImage.filled(s, s, 255)
        for (y in 0 until s) for (x in 0 until s) {
            val r = hypot(x - s / 2.0, y - s / 2.0)
            maxi[x, y] = if (r < 60) (if ((r / 10).toInt() % 2 == 0) 20 else 235) else if (((x / 10) + (y / 10)) % 3 == 0 && rnd.nextBoolean()) 20 else 235
        }
        assertTrue(DataMatrixRescue.hasBullseye(maxi, IntRect(0, 0, s, s)))
        // DataMatrix-like: random square modules.
        val dm = GrayImage.filled(s, s, 255)
        val cells = Array(20) { BooleanArray(20) { rnd.nextBoolean() } }
        for (y in 0 until s) for (x in 0 until s) dm[x, y] = if (cells[y * 20 / s][x * 20 / s]) 20 else 235
        assertFalse(DataMatrixRescue.hasBullseye(dm, IntRect(0, 0, s, s)))
    }
}

package com.labelrescue.core.fusion

import com.labelrescue.core.image.IntRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class DigitGridTest {
    @Test fun placesFadedAndMissingDigitsFromTheGrid() {
        // 22 digits, pitch 20, group gap 15, y 100..130; positions 5 and 17 missing, 9 boxed on its neighbour.
        val n = 22
        fun cx(i: Int) = 50 + 20 * i + 15 * (i / 4)
        val boxes = (0 until n).map { i -> if (i == 5 || i == 17) null else if (i == 9) IntRect(cx(10) - 8, 100, cx(10) + 8, 130) else IntRect(cx(i) - 8, 100, cx(i) + 8, 130) }
        val g = DigitGrid.fit(null, n, boxes) { true }
        assertNotNull(g)
        for (i in 0 until n) assertEquals("position $i", cx(i).toDouble(), g!![i].centerX, 2.0)
    }
}

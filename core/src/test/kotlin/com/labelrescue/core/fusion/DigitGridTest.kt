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

    @Test fun twoClearDigitsAreEnoughWithTheLearnedShape() {
        val n = 22
        fun cx(i: Int) = 50 + 20 * i + 10 * (i / 4)
        // Height 28: pitch/height 0.71, gap half the pitch, as measured on real labels.
        val boxes = (0 until n).map { i -> if (i == 2 || i == 13) IntRect(cx(i) - 8, 100, cx(i) + 8, 128) else null }
        val g = DigitGrid.fit(null, n, boxes) { true }
        assertNotNull(g)
        for (i in 0 until n) assertEquals("position $i", cx(i).toDouble(), g!![i].centerX, 2.0)
    }
}

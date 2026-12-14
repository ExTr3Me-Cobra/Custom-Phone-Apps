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

    /** Digits printed at a pitch shrinking from 22.5 to 17.5 px (as on 20261207-103733) (an angled label), as dark bars. */
    private fun angled(n: Int, smudge: Boolean = false): Pair<com.labelrescue.core.image.GrayImage, List<Double>> {
        val img = com.labelrescue.core.image.GrayImage(700, 200).also { java.util.Arrays.fill(it.data, 230.toByte()) }
        val centers = ArrayList<Double>(); var x = 40.0
        for (i in 0 until n) {
            val p = 22.5 - 5.0 * i / (n - 1)
            if (i > 0) x += p + (if (i % 4 == 0) 0.5 * p else 0.0)
            centers += x
            val w = (0.6 * p).toInt()
            for (yy in 86..114) for (xx in (x - w / 2).toInt()..(x + w / 2).toInt()) img[xx, yy] = 20
        }
        if (smudge) for (yy in 86..114) for (xx in (centers[9] - 4).toInt()..(centers[10] + 4).toInt()) img[xx, yy] = 20
        return img to centers
    }

    @Test fun inkMovesAStraightGridOntoAngledPrint() {
        val n = 22
        val (img, centers) = angled(n)
        // The straight grid a fit would give: the mean pitch, off by most of a digit at the ends.
        val pitch = (centers.last() - centers.first()) / (n - 1 + 0.5 * 5)
        val grid = (0 until n).map { i -> val c = centers[0] + pitch * (i + 0.5 * (i / 4)); IntRect((c - 9).toInt(), 85, (c + 9).toInt(), 116) }
        val g = DigitGrid.refineByInk(img, grid)
        assertNotNull(g)
        for (i in 0 until n) assertEquals("position $i", centers[i], g!![i].centerX, 1.5)
    }

    @Test fun inkKeepsTheGridWhenGlyphsDoNotSplitCleanly() {
        val n = 22
        val (img, centers) = angled(n, smudge = true)
        val pitch = (centers.last() - centers.first()) / (n - 1 + 0.5 * 5)
        val grid = (0 until n).map { i -> val c = centers[0] + pitch * (i + 0.5 * (i / 4)); IntRect((c - 9).toInt(), 85, (c + 9).toInt(), 116) }
        org.junit.Assert.assertNull(DigitGrid.refineByInk(img, grid))
    }

    /** The straight grid a fit to every digit gives (least squares over position and group). */
    private fun straight(centers: List<Double>, top: Int = 85, bottom: Int = 116): List<IntRect> {
        val n = centers.size
        val u = (0 until n).map { it + 0.5 * (it / 4) }
        val mu = u.average(); val mc = centers.average()
        val b = u.indices.sumOf { (u[it] - mu) * (centers[it] - mc) } / u.sumOf { (it - mu) * (it - mu) }
        return (0 until n).map { i -> val c = mc + b * (u[i] - mu); IntRect((c - 9).toInt(), top, (c + 9).toInt(), bottom) }
    }

    @Test fun clearGlyphsAlignTheGridWhenTheLineDoesNotSplitCleanly() {
        val n = 22
        val (img, centers) = angled(n, smudge = true)
        val grid = straight(centers)
        assertEquals(null, DigitGrid.refineByInk(img, grid))
        val g = DigitGrid.alignByInk(img, grid)
        assertNotNull(g)
        for (i in 0 until n) assertEquals("position $i", centers[i], g!![i].centerX, if (i == 9 || i == 10) 3.0 else 1.5)
    }

    @Test fun alignGivesUpOnABlankLine() {
        val img = com.labelrescue.core.image.GrayImage(700, 200).also { java.util.Arrays.fill(it.data, 230.toByte()) }
        assertEquals(null, DigitGrid.alignByInk(img, straight((0 until 22).map { 40.0 + 21 * it + 10 * (it / 4) })))
    }

    @Test fun rowsMoveBoxesOntoTheDigitsTopAndBottom() {
        val n = 22
        val (img, centers) = angled(n)
        // Boxes 9 px too low (OCR boxes sit loose): the digits' tops (row 86) would be cut off.
        val g = DigitGrid.settle(img, straight(centers, 95, 126))
        for (i in 0 until n) {
            assert(g[i].top <= 86 && g[i].bottom >= 115) { "position $i: ${g[i]}" }
            assert(g[i].height <= 36) { "position $i too tall: ${g[i]}" }
            assertEquals("position $i", centers[i], g[i].centerX, 1.5)
        }
    }

    /** 22 digits as two-stroke glyphs (pitch 24, group gap 12), optional dead print-head columns cutting through digits. */
    private fun strokes(dead: List<Int>): Pair<com.labelrescue.core.image.GrayImage, List<Double>> {
        val img = com.labelrescue.core.image.GrayImage(800, 200).also { java.util.Arrays.fill(it.data, 230.toByte()) }
        val centers = (0 until 22).map { i -> 40.0 + 24 * i + 12 * (i / 4) }
        for (c in centers) for (yy in 86..114) {
            for (xx in (c - 7).toInt()..(c - 4).toInt()) img[xx, yy] = 20
            for (xx in (c + 4).toInt()..(c + 7).toInt()) img[xx, yy] = 20
            if (yy < 89 || yy > 111) for (xx in (c - 7).toInt()..(c + 7).toInt()) img[xx, yy] = 20
        }
        for (x in dead) for (yy in 0 until 200) img[x, yy] = 230
        return img to centers
    }

    @Test fun slidesASlippedHalfOntoTheGapsDespiteDeadLines() {
        val (img, centers) = strokes(dead = listOf(44, 300, 401, 560, 611))
        // Second half fitted half a digit off (as on the owner's Dec 14 screen recording).
        val grid = centers.mapIndexed { i, c -> val d = if (i >= 8) 11.0 else 0.0; IntRect((c + d - 11).toInt(), 85, (c + d + 11).toInt(), 116) }
        val g = DigitGrid.shiftByGaps(img, grid)
        assertNotNull(g)
        for (i in centers.indices) assertEquals("position $i", centers[i], g!![i].centerX, 3.0)
    }

    @Test fun leavesAWellPlacedGridAlone() {
        val (img, centers) = strokes(dead = listOf(300, 401))
        val grid = centers.map { c -> IntRect((c - 11).toInt(), 85, (c + 11).toInt(), 116) }
        org.junit.Assert.assertNull(DigitGrid.shiftByGaps(img, grid))
    }

    @Test fun erasedDigitIsBlankButAFaintOneIsNot() {
        val img = com.labelrescue.core.image.GrayImage(300, 60).also { java.util.Arrays.fill(it.data, 220.toByte()) }
        val cells = (0 until 10).map { IntRect(20 + 25 * it, 10, 40 + 25 * it, 50) }
        // Strokes: black in most cells, faint grey (worn) in cell 3, nothing (white band) in cell 7; light paper noise everywhere.
        val rnd = java.util.Random(1)
        for (y in 0 until 60) for (x in 0 until 300) img.data[y * 300 + x] = (215 + rnd.nextInt(10)).toByte()
        for ((i, c) in cells.withIndex()) {
            val ink = when (i) { 3 -> 175; 7 -> -1; else -> 30 }
            if (ink < 0) continue
            for (y in c.top + 4 until c.bottom - 4) for (x in c.left + 7 until c.left + 13) img.data[y * 300 + x] = ink.toByte()
        }
        assertEquals(setOf(7), DigitGrid.blankCells(img, cells))
    }
}

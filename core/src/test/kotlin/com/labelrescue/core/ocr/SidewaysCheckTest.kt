package com.labelrescue.core.ocr

import com.labelrescue.core.fusion.NormRect
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import org.junit.Assert.assertEquals
import org.junit.Test

class SidewaysCheckTest {
    // Standing lines with a dark mark at one end; the fake reader "reads" only when the mark lands on the left
    // (= the start of the line), the way a real line reader reads only text turned the right way.
    private fun photo(markAtBottom: Boolean): Pair<GrayImage, List<IntRect>> {
        val img = GrayImage.filled(200, 300, 255)
        val boxes = (0 until 5).map { i -> IntRect(20 + i * 30, 40, 32 + i * 30, 240) }
        for (b in boxes) {
            val y0 = if (markAtBottom) b.bottom - 20 else b.top
            for (y in y0 until y0 + 20) for (x in b.left until b.right) img[x, y] = 0
        }
        return img to boxes
    }

    private val reader = TextRecognizer { img ->
        val left = (0 until img.height).sumOf { y -> (0 until 10).sumOf { x -> img[x, y] } }
        val right = (0 until img.height).sumOf { y -> (img.width - 10 until img.width).sumOf { x -> img[x, y] } }
        OcrPage(if (left < right) listOf(OcrLine("9400111202", 0.9f, null, 0f, emptyList())) else emptyList())
    }

    @Test fun turnsClockwiseWhenTheLineStartsAtTheBottom() {
        val (img, boxes) = photo(markAtBottom = true)
        assertEquals(1, SidewaysCheck.check(img, { boxes }, reader).turns)
    }

    @Test fun turnsCounterClockwiseWhenTheLineStartsAtTheTop() {
        val (img, boxes) = photo(markAtBottom = false)
        assertEquals(3, SidewaysCheck.check(img, { boxes }, reader).turns)
    }

    @Test fun lyingLinesStayAsTaken() {
        val (img, _) = photo(markAtBottom = true)
        val wide = (0 until 8).map { i -> IntRect(10, 20 + i * 30, 190, 36 + i * 30) }
        assertEquals(0, SidewaysCheck.check(img, { wide }, reader).turns)
    }

    @Test fun unreadableEitherWayStaysAsTaken() {
        val (img, boxes) = photo(markAtBottom = true)
        assertEquals(0, SidewaysCheck.check(img, { boxes }, TextRecognizer { OcrPage(emptyList()) }).turns)
    }

    @Test fun drawnBoxFollowsTheTurn() {
        val img = GrayImage.filled(100, 60, 255)
        img[80, 10] = 0
        for (turns in listOf(1, 3)) {
            val r = SidewaysCheck.turn(NormRect(0.8f, 10 / 60f, 0.81f, 11 / 60f), turns)!!
            val t = img.rotated90(turns).first
            val x = (r.left * t.width).toInt().coerceIn(0, t.width - 1); val y = (r.top * t.height).toInt().coerceIn(0, t.height - 1)
            val near = (-2..2).any { dx -> (-2..2).any { dy -> t[(x + dx).coerceIn(0, t.width - 1), (y + dy).coerceIn(0, t.height - 1)] == 0 } }
            assertEquals("turns=$turns", true, near)
        }
    }
}

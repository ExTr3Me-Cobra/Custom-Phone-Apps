package com.labelrescue.core.ups

import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ocr.OcrLine
import com.labelrescue.core.ocr.OcrPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The UPS sticker's 1Z number comes back from the text reader as two lines: 14 characters + a bold 4. */
class UpsSplitTest {
    private fun line(t: String, l: Int, top: Int, r: Int, b: Int) = OcrLine(t, 0.9f, IntRect(l, top, r, b), 0f, emptyList())

    @Test fun joinsTheBoldGroupToTheRight() {
        val page = OcrPage(listOf(
            line("D001", 600, 100, 680, 130),            // decoy above
            line("1Z201266YW2698", 100, 300, 520, 330),
            line("1154", 560, 290, 700, 340),            // bigger bold group, same row
            line("2026", 100, 500, 180, 530),            // decoy below
        ))
        assertEquals(listOf("1Z201266YW26981154"), UpsNumber.find(page, "t").map { it.tracking })
    }

    @Test fun ownersPlainSticker() {
        // Owner's plain sticker photo (Dec 11), boxes as on the photo: "ULD+D001" above, date line below.
        val page = OcrPage(listOf(
            line("ULD+D001", 150, 985, 690, 1075),
            line("1Z3Y654RYW0009", 140, 1090, 500, 1125),
            line("2601", 565, 1085, 695, 1130),
            line("7229437", 130, 1135, 245, 1160),
        ))
        assertEquals(listOf("1Z3Y654RYW00092601"), UpsNumber.find(page, "t").map { it.tracking })
    }

    @Test fun decoysOnOtherRowsAreNotJoined() {
        val page = OcrPage(listOf(
            line("1Z201266YW2698", 100, 300, 520, 330),
            line("1154", 600, 100, 680, 130),            // above, not on the row
            line("1154", 1400, 300, 1480, 330),          // far beyond the gap
        ))
        assertTrue(UpsNumber.find(page, "t").isEmpty())
    }

    @Test fun onlyTheNearestGroupIsTried() {
        // A nearer wrong group blocks a farther right one: never pick by the check digit alone.
        val page = OcrPage(listOf(
            line("1Z201266YW2698", 100, 300, 520, 330),
            line("1153", 540, 300, 620, 330),
            line("1154", 640, 300, 720, 330),
        ))
        assertTrue(UpsNumber.find(page, "t").isEmpty())
    }

    @Test fun stickerReadsSplitLines() {
        val rec = com.labelrescue.core.ocr.TextRecognizer { _ -> OcrPage(listOf(
            line("1Z201266YW2698", 100, 300, 520, 330), line("1154", 560, 290, 700, 340))) }
        assertEquals("1Z201266YW26981154", UpsSticker.read(rec, com.labelrescue.core.image.GrayImage.filled(800, 600, 200))?.number?.tracking)
    }

    /** The owner's sticker (Dec 11): true number 1ZG1937FYW4100 5465; the camera read the 6 as 0. */
    @Test fun ownersStickerReadsWhenRightAndInventsNothingWhenMisread() {
        fun page(tail: String) = OcrPage(listOf(line("1ZG1937FYW4100", 100, 300, 520, 330), line(tail, 560, 290, 700, 340)))
        assertEquals(listOf("1ZG1937FYW41005465"), UpsNumber.find(page("5465"), "t", allowCorrection = true).map { it.tracking })
        // 6 -> 0 is no lookalike swap: many single-digit changes pass the check digit, so none is guessed.
        assertTrue(UpsNumber.find(page("5405"), "t", allowCorrection = true).isEmpty())
    }

    private fun placed(t: String, l: Int, top: Int, r: Int, b: Int) = UpsNumber.Companion.Placed(t, l.toFloat(), top.toFloat(), r.toFloat(), b.toFloat())

    @Test fun checkDigitFillOnAFoldedFlap() {
        // Owner's torn ULD sticker (Dec 18): the flap hides the last character; ups.com knows 1ZJ46891YW24363757.
        assertEquals("1ZJ46891YW24363757", UpsNumber.withCheckDigit("1ZJ46891YW2436375"))
        val lines = listOf(placed("ULD + D001", 150, 985, 690, 1075), placed("1ZJ46891YW2436", 140, 1090, 500, 1125), placed("375", 565, 1085, 665, 1130))
        assertEquals(listOf("1ZJ46891YW24363757"), UpsNumber.findShort(lines))
        // Every known whole number: its first 17 characters give its own check digit.
        for (t in listOf("1Z201266YW26981154", "1ZHF9577YW10020357", "1ZR1D066YW14461800")) assertEquals(t, UpsNumber.withCheckDigit(t.take(17)))
    }

    @Test fun checkDigitFillLeavesOtherPrintAlone() {
        // A whole split number (group of 4) is not short; a group of 2 is not "exactly the last one missing".
        assertTrue(UpsNumber.findShort(listOf(placed("1Z201266YW2698", 100, 300, 520, 330), placed("1154", 560, 290, 700, 340))).isEmpty())
        assertTrue(UpsNumber.findShort(listOf(placed("1Z201266YW2698", 100, 300, 520, 330), placed("11", 560, 290, 640, 340))).isEmpty())
        // The nearest line to the right decides: a 3-character group further right behind a longer one is not taken.
        assertTrue(UpsNumber.findShort(listOf(placed("1Z201266YW2698", 100, 300, 520, 330), placed("11540", 560, 290, 700, 340), placed("375", 720, 290, 800, 340))).isEmpty())
        // Letters among the package digits (not lookalikes) and digits-only "12..." lines are refused.
        assertTrue(UpsNumber.findShort(listOf(placed("1Z201266YW2698", 100, 300, 520, 330), placed("1K4", 560, 290, 660, 340))).isEmpty())
        assertTrue(UpsNumber.findShort(listOf(placed("12345678901234", 100, 300, 520, 330), placed("115", 560, 290, 660, 340))).isEmpty())
    }
}

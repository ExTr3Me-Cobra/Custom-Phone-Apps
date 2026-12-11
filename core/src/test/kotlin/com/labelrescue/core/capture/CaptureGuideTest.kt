package com.labelrescue.core.capture

import com.labelrescue.core.barcode.Code128
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.synth.Synth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureGuideTest {
    private val values = Code128.impbValues("9234690275075500211709", "05641")
    private val W = 1080; private val H = 1440

    /**
     * A portrait frame: a white label of [scale] × the guide size, shifted by [dx],[dy] pixels, on a
     * brown box (or on [background]), with the barcode across 70% of the label's width.
     */
    private fun frame(scale: Double = 1.0, dx: Int = 0, dy: Int = 0, blur: Double = 0.0, background: Int = 95, shape: com.labelrescue.core.fusion.NormRect = CaptureGuide.DEFAULT_GUIDE): GrayImage {
        val f = GrayImage.filled(W, H, background)
        val g = shape.toPixels(W, H)
        val lw = (g.width * scale).toInt(); val lh = (g.height * scale).toInt()
        val lx = (W - lw) / 2 + dx; val ly = (H - lh) / 2 + dy
        for (y in ly until ly + lh) for (x in lx until lx + lw) if (x in 0 until W && y in 0 until H) f[x, y] = 225
        val module = lw * 0.7 / (values.size * 11 + 2 + 20)
        var bc = Synth.renderBarcode(values, module, height = (lh * 0.12).toInt())
        if (blur > 0) bc = Synth.blur(bc, blur)
        val bx = lx + (lw - bc.width) / 2; val by = ly + (lh * 0.6).toInt()
        for (y in 0 until bc.height) for (x in 0 until bc.width) {
            val xx = x + bx; val yy = y + by
            if (xx in 0 until W && yy in 0 until H) f[xx, yy] = bc[x, y]
        }
        return f
    }

    @Test fun readyWhenTheLabelFillsTheCornerMarks() {
        val g = CaptureGuide()
        g.evaluate(frame())
        val s = g.evaluate(frame())
        assertTrue(s.message, s.ready)
        assertTrue(s.aligned && s.focused)
        assertTrue("label found", s.label != null)
    }

    /** Like a real label: thick black rules across its full width, and a busy striped background. */
    private fun busy(stripes: Boolean): GrayImage {
        val f = frame(background = 95)
        val g = CaptureGuide.DEFAULT_GUIDE.toPixels(W, H)
        if (stripes) for (y in 0 until H) for (x in 0 until W) if (x !in g.left..g.right || y !in g.top..g.bottom) {
            f[x, y] = if ((x + y) / 40 % 2 == 0) 230 else 70
        }
        for (frac in listOf(0.2, 0.35, 0.5, 0.85)) {
            val y0 = g.top + (g.height * frac).toInt()
            for (y in y0 until y0 + 8) for (x in g.left until g.right) f[x, y] = 20
        }
        return f
    }

    @Test fun rulesAcrossTheLabelAndBusyBackgroundStillLineUp() {
        for (stripes in listOf(false, true)) {
            val g = CaptureGuide()
            g.evaluate(busy(stripes))
            val s = g.evaluate(busy(stripes))
            assertTrue("stripes=$stripes: ${s.message}", s.ready)
            assertTrue("no region as big as the label", s.regions.none { (it.right - it.left) * (it.bottom - it.top) > 0.25f })
        }
    }

    @Test fun landscapeLabelTurnsTheMarks() {
        val g = CaptureGuide()
        val wide = frame(shape = CaptureGuide.LANDSCAPE_GUIDE)
        var s = g.evaluate(wide)
        assertFalse("one frame doesn't turn the marks", s.landscape)
        repeat(CaptureGuide.ORIENTATION_FRAMES + 2) { s = g.evaluate(wide) }
        assertTrue(s.landscape)
        assertEquals(CaptureGuide.LANDSCAPE_GUIDE, s.guide)
        assertTrue(s.message, s.ready)
        // Back to a portrait label: the marks turn back.
        repeat(CaptureGuide.ORIENTATION_FRAMES + 2) { s = g.evaluate(frame()) }
        assertFalse(s.landscape)
        assertTrue(s.message, s.ready)
    }

    @Test fun onAWhiteBoxTheBarcodeDecides() {
        val g = CaptureGuide()
        g.evaluate(frame(background = 225))
        val s = g.evaluate(frame(background = 225))
        assertTrue(s.message, s.ready)
    }

    @Test fun tooFarOffCenterOrTooClose() {
        assertEquals(CaptureGuide.Issue.TOO_SMALL, CaptureGuide().evaluate(frame(scale = 0.6)).issue)
        assertEquals(CaptureGuide.Issue.OFF_CENTER, CaptureGuide().evaluate(frame(scale = 0.85, dx = 260)).issue)
        val close = CaptureGuide().evaluate(frame(scale = 1.3))
        assertFalse(close.ready)
    }

    @Test fun blurryAfterSharpIsNotReady() {
        val g = CaptureGuide()
        repeat(3) { g.evaluate(frame()) }
        val s = g.evaluate(frame(blur = 4.0))
        assertFalse(s.ready)
        assertEquals(CaptureGuide.Issue.BLURRY, s.issue)
    }

    @Test fun nothingInView() {
        val s = CaptureGuide().evaluate(GrayImage.filled(W, H, 180))
        assertEquals(CaptureGuide.Issue.NO_BARCODE, s.issue)
    }

    /** A UPS sticker: white paper with lines of text (no barcode) on a brown box. */
    private fun stickerFrame(shape: com.labelrescue.core.fusion.NormRect): GrayImage {
        val f = GrayImage.filled(W, H, 95)
        val g = shape.toPixels(W, H)
        for (y in g.top until g.bottom) for (x in g.left until g.right) f[x, y] = 225
        val wide = g.width > g.height
        for (k in 0 until 4) for (t in 0 until 6) for (j in 0 until (if (wide) g.width else g.height) * 7 / 10) {
            val along = j + (if (wide) g.width else g.height) / 10
            if ((j / 7) % 2 == 0) continue
            val across = (if (wide) g.height else g.width) * (3 + 2 * k) / 12 + t
            val x = if (wide) g.left + along else g.left + across
            val y = if (wide) g.top + across else g.top + along
            if (x in 0 until W && y in 0 until H) f[x, y] = 30
        }
        return f
    }

    @Test fun stickerModeLinesUpTheStickerAndTurnsUprightWhenHeldSideways() {
        val g = CaptureGuide(sticker = true)
        var s = g.evaluate(stickerFrame(CaptureGuide.STICKER_GUIDE))
        s = g.evaluate(stickerFrame(CaptureGuide.STICKER_GUIDE))
        assertEquals(CaptureGuide.STICKER_GUIDE, s.guide)
        assertTrue(s.message, s.aligned)
        val sideways = stickerFrame(CaptureGuide.STICKER_GUIDE_UPRIGHT)
        repeat(CaptureGuide.ORIENTATION_FRAMES + 2) { s = g.evaluate(sideways) }
        assertEquals(CaptureGuide.STICKER_GUIDE_UPRIGHT, s.guide)
        assertFalse(s.landscape)
        assertTrue(s.message, s.aligned)
    }

    @Test fun stickerModeWithNothingInView() {
        val s = CaptureGuide(sticker = true).evaluate(GrayImage.filled(W, H, 95))
        assertFalse(s.ready)
    }

    /**
     * The owner's UPS sticker (Dec 11): bold black text rows (P:SMALLS, ULD + D001, the 1Z line) cross
     * the lower half almost to the sticker's left edge, on a lighter box. Centred in the marks, it was
     * told "Move the sticker to the middle of the marks".
     */
    private fun boldStickerFrame(dx: Int = 0, dy: Int = 0, bg: Int = 150, margin: Double = 0.025): GrayImage {
        val f = GrayImage.filled(W, H, bg)
        val g = CaptureGuide.STICKER_GUIDE.toPixels(W, H)
        val l = g.left + dx; val t = g.top + dy
        for (y in t until t + g.height) for (x in l until l + g.width) if (x in 0 until W && y in 0 until H) f[x, y] = 230
        // Small text near the top, then three bold rows: letters 6% wide, 1% gaps, 9-11% tall.
        val rows = listOf(0.12 to 0.04, 0.20 to 0.04, 0.45 to 0.10, 0.60 to 0.11, 0.76 to 0.11)
        for ((top, hh) in rows) {
            val bold = hh > 0.05
            val lw = if (bold) 0.06 else 0.012; val gap = if (bold) 0.01 else 0.006
            var x0 = margin
            while (x0 + lw < 0.93) {
                for (y in (t + top * g.height).toInt() until (t + (top + hh) * g.height).toInt())
                    for (x in (l + x0 * g.width).toInt() until (l + (x0 + lw) * g.width).toInt())
                        if (x in 0 until W && y in 0 until H) f[x, y] = 20
                x0 += lw + gap
            }
        }
        return f
    }

    @Test fun boldTextRowsDoNotPushTheStickerOffCentre() {
        val g = CaptureGuide(sticker = true)
        var s = g.evaluate(boldStickerFrame())
        s = g.evaluate(boldStickerFrame())
        assertTrue(s.message, s.aligned)
        for (bg in listOf(95, 150, 190)) for (m in listOf(0.0, 0.01, 0.025)) {
            val gg = CaptureGuide(sticker = true)
            repeat(2) { s = gg.evaluate(boldStickerFrame(bg = bg, margin = m)) }
            assertTrue("box $bg, margin $m: ${s.message}", s.aligned)
        }
        // Really off-centre still is.
        val g2 = CaptureGuide(sticker = true)
        val sh = CaptureGuide.STICKER_GUIDE.toPixels(W, H)
        repeat(2) { s = g2.evaluate(boldStickerFrame(dy = sh.height * 3 / 10)) }
        assertFalse(s.message, s.aligned)
    }
}

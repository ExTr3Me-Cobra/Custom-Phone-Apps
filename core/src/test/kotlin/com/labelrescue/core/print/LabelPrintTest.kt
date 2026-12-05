package com.labelrescue.core.print

import com.labelrescue.core.usps.BarcodeImages
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelPrintTest {
    private val tracking = "9205590164917312751089"
    private val withZip = BarcodeImages.impb(tracking, "12345").width
    private val plain = BarcodeImages.impb(tracking).width

    @Test
    fun everyPresetFitsTheBarcodeWithWholeDotBars() {
        for (size in LabelSize.PRESETS) for (dpi in listOf(203, 300)) {
            val p = LabelPlanner.plan(size, dpi, withZip, plain)
            assertNotNull("${size.name} @ $dpi", p); p!!
            assertTrue(p.module >= 1)
            assertEquals(p.barW, (if (p.withZip) withZip else plain) * p.module)
            assertTrue("${size.name}: bars inside the margins", p.barX >= p.margin && p.barX + p.barW <= p.readW - p.margin)
            assertTrue("${size.name}: text and bars inside", p.titleY >= p.margin && p.numberY + p.numberH <= p.readH - p.margin)
            assertTrue(p.barY == p.titleY + p.titleH + (p.barY - p.titleY - p.titleH) && p.numberY > p.barY + p.barH - 1)
            assertEquals(p.rotated, size.alongMm > size.acrossMm)
        }
    }

    @Test
    fun smallDymoAddressLabelDropsTheZipOnlyWhenItMust() {
        val small = LabelSize.PRESETS.first { it.name.startsWith("DYMO 30252") }
        val p = LabelPlanner.plan(small, 203, withZip, plain)!!
        assertTrue(p.rotated)
        assertEquals(2, p.module) // 0.25 mm bars: the 3.5 in length holds the barcode at 2 dots per bar
        val tiny = LabelPlanner.plan(LabelSize("tiny", 12.0, 20.0), 203, withZip, plain)
        assertNull(tiny)
        val big = LabelPlanner.plan(LabelSize.PRESETS.first { it.name.startsWith("4 x 6") }, 203, withZip, plain)!!
        assertTrue(big.withZip); assertEquals(3, big.module) // capped at 0.38 mm
    }

    @Test
    fun packsBitsHighFirstEitherPolarity() {
        val img = MonoImage(10, 1, BooleanArray(10) { it == 0 || it == 9 })
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x40), img.packed(oneIsBlack = true).second)
        assertArrayEquals(byteArrayOf(0x7F, 0xBF.toByte()), img.packed(oneIsBlack = false).second)
        assertArrayEquals(byteArrayOf(0x40, 0x20), img.packed(oneIsBlack = true, leftPad = 1).second)
    }

    @Test
    fun tsplAndEscPosStreams() {
        val img = MonoImage(16, 2, BooleanArray(32) { it % 2 == 0 })
        val size = LabelSize("t", 28.6, 88.9)
        val t = String(PrinterCommands.tspl(img, size, PrintOptions()), Charsets.ISO_8859_1)
        assertTrue(t.startsWith("SIZE 28.6 mm,88.9 mm\r\nGAP 3 mm,0 mm\r\n"))
        assertTrue(t.contains("SHIFT 0\r\n"))
        assertTrue(t.contains("BITMAP 0,0,2,2,0,"))
        assertTrue(t.endsWith("\r\nPRINT 1,1\r\n"))
        // TSPL: 0 = black, so a black-first row is 0x55 per byte.
        val at = t.indexOf("BITMAP 0,0,2,2,0,") + "BITMAP 0,0,2,2,0,".length
        assertEquals(0x55, t[at].code)
        val e = PrinterCommands.escPos(img, PrintOptions(language = PrinterLanguage.ESC_POS))
        assertEquals(listOf(0x1B, 0x40, 0x1D, 0x76, 0x30, 0, 2, 0, 2, 0, 0xAA), e.take(11).map { it.toInt() and 0xFF })
        assertFalse(e.size < 2 + 8 + 4 + 2)
    }
}

class PrintProfileTest {
    @Test
    fun roundTripsAndDefaultsChangeNothing() {
        val p = PrintProfile(printerName = "JD-268BT", printerAddress = "AA:BB:CC:DD:EE:FF",
            label = LabelSize("Custom 1-1/4 x 4-3/8 in", 31.75, 111.1),
            options = PrintOptions(dpi = 300, gapMm = 2.5, alongMm = -1.5, invert = true),
            tweaks = LayoutTweaks(barDots = 3, barHeightPct = 80, titlePct = 0, numberPct = 120, digitSpacingPct = 10, offsetYMm = 0.5))
        assertEquals(p, PrintProfile.decode(p.encode()))
        assertNull(PrintProfile.decode("hello"))
        val d = PrintProfile.DEFAULT
        assertEquals("JD-268BT", d.printerName); assertEquals(31.75, d.label.acrossMm, 1e-9)
        val w = BarcodeImages.impb("9205590164917312751089", "12345").width
        assertEquals(LabelPlanner.plan(d.label, 203, w, null), LabelPlanner.plan(d.label, 203, w, null, LayoutTweaks()))
        val custom = LabelPlanner.plan(d.label, 203, w, null, LayoutTweaks(barDots = 1, titlePct = 0))!!
        assertEquals(1, custom.module); assertEquals(0, custom.titleH)
    }
}

class BarSizeTest {
    @Test
    fun widthAndHeightInMmAreTheSameAtAnyDpi() {
        val w = BarcodeImages.impb("9205590164917312751089", "12345").width
        val size = LabelSize("t", 31.75, 111.1)
        val t = LayoutTweaks(barWidthMm = 90.0, barHeightMm = 15.0)
        for (dpi in listOf(203, 300)) {
            val p = LabelPlanner.plan(size, dpi, w, null, t)!!
            assertEquals(90.0, p.barW * 25.4 / dpi, 0.15)
            assertEquals(15.0, p.barH * 25.4 / dpi, 0.15)
            assertEquals(p.barX, p.barEdge(0)); assertEquals(p.barX + p.barW, p.barEdge(p.modules))
        }
    }
}

class DataMatrixRowTest {
    @Test
    fun fourSquaresFitTheOwnersLabelAndRoundTrip() {
        val dm = BarcodeImages.immb("9361289684070567760347", "12345").width
        val w = BarcodeImages.impb("9361289684070567760347", "12345").width
        val t = LayoutTweaks(dataMatrix = true)
        val p = LabelPlanner.plan(LabelSize("o", 31.75, 111.1), 203, w, null, t, dm)!!
        assertEquals(4, p.dmCount); assertTrue(p.module >= 2)
        assertTrue(p.dmX(3) + dm * p.module <= p.readW - p.margin)
        val prof = PrintProfile(tweaks = t.copy(dmCount = 3, dmSizeMm = 9.5, dmGapMm = 2.0), options = PrintOptions(density = 6, speed = 2))
        assertEquals(prof, PrintProfile.decode(prof.encode()))
        assertTrue(String(PrinterCommands.tspl(MonoImage(8, 1, BooleanArray(8)), LabelSize("o", 31.75, 111.1), prof.options), Charsets.ISO_8859_1).contains("DENSITY 6\r\nSPEED 2\r\n"))
    }
}

class BuiltInLabelTest {
    @Test
    fun ownersBuiltInSetupPrintsFourDataMatrixSquares() {
        val d = PrintProfile.DEFAULT
        assertTrue(d.tweaks.dataMatrix); assertNull(d.printerAddress)
        for (zip in listOf(null, "12345")) {
            val dm = BarcodeImages.immb("9361289684070567760347", zip).width
            val p = LabelPlanner.plan(d.label, d.options.dpi, BarcodeImages.impb("9361289684070567760347", zip).width, null, d.tweaks, dm)!!
            assertEquals(4, p.dmCount)
            assertTrue(p.dmX(3) + dm * p.module <= p.readW && p.barY + p.barH <= p.numberY)
            println("BUILTIN zip=$zip side=${p.barH * 25.4 / 203} mm cell=${p.module} dots")
        }
    }
}

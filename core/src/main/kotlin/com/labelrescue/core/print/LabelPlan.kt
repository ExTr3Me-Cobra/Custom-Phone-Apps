package com.labelrescue.core.print

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * A label stock. [acrossMm]: the label's width across the print head (side to side as it comes
 * out of the printer); [alongMm]: its length in the feed direction.
 */
data class LabelSize(val name: String, val acrossMm: Double, val alongMm: Double) {
    companion object {
        /** Common sizes (DYMO numbers where they apply); the app also takes a measured custom size. */
        val PRESETS = listOf(
            LabelSize("USPS 2DPRNT, 1-1/4 x 4-3/8 in", 31.75, 111.1),
            LabelSize("DYMO 30252 address, 1-1/8 x 3-1/2 in", 28.6, 88.9),
            LabelSize("DYMO 30320 / 30330, 1 x 2-1/8 in", 25.4, 54.0),
            LabelSize("DYMO 30334, 2-1/4 x 1-1/4 in", 57.0, 32.0),
            LabelSize("DYMO 30256 shipping, 2-5/16 x 4 in", 59.0, 102.0),
            LabelSize("DYMO 99019, 2-5/16 x 7-1/2 in", 59.0, 190.0),
            LabelSize("2 x 1 in", 50.8, 25.4),
            LabelSize("4 x 6 in shipping", 101.6, 152.4),
        ).distinctBy { it.acrossMm to it.alongMm }
    }
}

/**
 * Where everything goes on one label, in printer dots. Drawing happens in the "reading" frame:
 * the barcode runs left to right along its long side ([readW] x [readH]). When the label is longer
 * in the feed direction than across, the reading frame is turned a quarter turn onto the label
 * ([rotated]), so the barcode runs along the label's length.
 */
data class LabelPlan(
    val dotsAcross: Int, val dotsAlong: Int, val rotated: Boolean,
    val readW: Int, val readH: Int,
    /** Dots per barcode module (narrowest bar). Whole dots, so every bar keeps its exact width. */
    val module: Int,
    /** False when only the shorter barcode (tracking number without the ZIP) fits. */
    val withZip: Boolean,
    val barX: Int, val barY: Int, val barW: Int, val barH: Int,
    val titleY: Int, val titleH: Int,
    val numberY: Int, val numberH: Int,
    val margin: Int,
    /** Horizontal move of the text (same as the bars'). */
    val dx: Int = 0,
    val digitSpacingPct: Int = 0,
    /** Modules in the barcode drawn (quiet zones included). */
    val modules: Int = 1,
    /** DataMatrix row: how many codes (0 = Code 128) and the space between them, dots. Cell size = [module]. */
    val dmCount: Int = 0,
    val dmGap: Int = 0,
    val barThin: Int = 0,
) {
    /** Left edge of DataMatrix code [i]. */
    fun dmX(i: Int): Int = barX + i * (modules * module + dmGap)
    /** Where module edge [i] (0..[modules]) falls, in dots: whole modules, or rounded when the width is set in mm. */
    fun barEdge(i: Int): Int = barX + if (barW == modules * module) i * module else Math.round(i.toDouble() * barW / modules).toInt()
}

/**
 * Fine adjustments on top of the automatic layout (owner's request: barcode and digit sizes,
 * spacing, position). Defaults change nothing.
 */
data class LayoutTweaks(
    /** Dots per narrowest bar; 0 = automatic (as wide as fits). Never wider than fits. */
    val barDots: Int = 0,
    /** Bar height, percent of the automatic height. */
    val barHeightPct: Int = 100,
    /** "USPS TRACKING #" size, percent; 0 hides it. */
    val titlePct: Int = 100,
    /** Number size, percent. */
    val numberPct: Int = 100,
    /** Extra space between the number's characters, percent of the text size (0-60). */
    val digitSpacingPct: Int = 0,
    /** Space between the text and the bars, mm. */
    val textGapMm: Double = 0.6,
    /** Edge margin, mm. */
    val marginMm: Double = 1.2,
    /** Moves everything on the label as read (right / down), mm. */
    val offsetXMm: Double = 0.0,
    val offsetYMm: Double = 0.0,
    /** Whole barcode width, mm (quiet zones included); 0 = automatic. Overrides [barDots]; the same at any dpi. */
    val barWidthMm: Double = 0.0,
    /** Bar height, mm; 0 = automatic ([barHeightPct]). The same at any dpi. */
    val barHeightMm: Double = 0.0,
    /** A row of DataMatrix codes instead of the Code 128 (an experiment for print quality). */
    val dataMatrix: Boolean = false,
    val dmCount: Int = 4,
    /** Each code's side, mm; 0 = as big as fits. */
    val dmSizeMm: Double = 0.0,
    val dmGapMm: Double = 3.0,
    /** Dots shaved off each black bar's right edge (thermal printers spread black into the white gaps). */
    val barThinDots: Int = 0,
) {
    /** The same label with the long barcode in place of the Data Matrix row, for a number that has no Data Matrix
     *  (international): bars in whole dots, as wide as on real labels. */
    fun longBarcode(): LayoutTweaks = if (dataMatrix) copy(dataMatrix = false, barDots = 0, barWidthMm = 0.0) else this
}

object LabelPlanner {
    /** The narrowest bar we print: 0.19 mm (0.0075 in). USPS wants 0.33 mm+; scanners read far less. */
    const val MIN_MODULE_MM = 0.19
    /** Widest automatic bar: 0.38 mm (3 dots at 203 dpi), like real USPS labels (spec allows up to 0.533). */
    const val MAX_MODULE_MM = 0.38

    fun dots(mm: Double, dpi: Int): Int = (mm / 25.4 * dpi).roundToInt()

    /**
     * Plans [size] at [dpi] for a barcode [modulesZip] modules wide (quiet zones included) or,
     * when that can't fit, [modulesPlain] (the same number without "420"+ZIP; null if there's no
     * ZIP version). Null when even that won't fit at the minimum bar width.
     */
    fun plan(size: LabelSize, dpi: Int, modulesZip: Int, modulesPlain: Int?, t: LayoutTweaks = LayoutTweaks(), dmModules: Int? = null): LabelPlan? {
        require(dpi in 100..600 && modulesZip > 0)
        val across = dots(size.acrossMm, dpi)
        val along = dots(size.alongMm, dpi)
        if (across < 40 || along < 40) return null
        val rotated = along > across
        val readW = if (rotated) along else across
        val readH = if (rotated) across else along
        val margin = maxOf(2, dots(t.marginMm.coerceIn(0.0, 10.0), dpi))
        val usableW = readW - 2 * margin
        val minModule = maxOf(1, ceil(MIN_MODULE_MM / 25.4 * dpi - 1e-9).toInt())
        val maxModule = maxOf(minModule, floor(MAX_MODULE_MM / 25.4 * dpi).toInt())
        fun moduleFor(n: Int) = if (t.barDots > 0) minOf(t.barDots, usableW / n) else minOf(maxModule, usableW / n)
        var withZip = true
        var modules = modulesZip
        val floorModule = if (t.barDots > 0) 1 else minModule
        if (moduleFor(modulesZip) < floorModule) {
            if (modulesPlain == null || moduleFor(modulesPlain) < floorModule) return null
            withZip = false; modules = modulesPlain
        }
        var module = moduleFor(modules)
        var barW = modules * module
        if (t.barWidthMm > 0) {
            // Exact width: bar edges rounded to the nearest dot (see LabelPlan.barEdge).
            val want = minOf(dots(t.barWidthMm, dpi), usableW)
            if (want < modulesZip && modulesPlain != null && withZip) { withZip = false; modules = modulesPlain }
            if (want < modules) return null
            barW = want; module = maxOf(1, want / modules)
        }
        val usableH = readH - 2 * margin
        // Text: title ~13%, number ~17% of the height (at most 3.5 / 4.5 mm), the bars the rest
        // (at most 25 mm: USPS's IMpb is 19-25 mm tall).
        val gap = maxOf(1, dots(t.textGapMm.coerceIn(0.0, 10.0), dpi))
        val autoTitle = minOf((usableH * 0.13).roundToInt(), dots(3.5, dpi))
        val autoNumber = minOf((usableH * 0.17).roundToInt(), dots(4.5, dpi))
        val titleH = (autoTitle * t.titlePct.coerceIn(0, 300) / 100.0).roundToInt()
        val numberH = (autoNumber * t.numberPct.coerceIn(20, 300) / 100.0).roundToInt()
        val titleGap = if (titleH > 0) gap else 0
        val room = usableH - titleH - numberH - titleGap - gap
        val autoBar = minOf(usableH - autoTitle - autoNumber - 2 * gap, dots(25.0, dpi))
        var barH = minOf(room, if (t.barHeightMm > 0) dots(t.barHeightMm, dpi) else (autoBar * t.barHeightPct.coerceIn(20, 300) / 100.0).roundToInt())
        var dmModule = 0; var dmGap = 0; var dmCount = 0
        if (t.dataMatrix && dmModules != null) {
            // A row of identical DataMatrix codes in place of the Code 128: whole dots per cell.
            dmCount = t.dmCount.coerceIn(1, 8); dmGap = dots(t.dmGapMm.coerceIn(0.0, 30.0), dpi)
            val maxSide = minOf(room, (usableW - (dmCount - 1) * dmGap) / dmCount)
            val want = if (t.dmSizeMm > 0) minOf(dots(t.dmSizeMm, dpi), maxSide) else maxSide
            dmModule = want / dmModules
            if (dmModule < 1) return null
            val side = dmModule * dmModules
            barH = side; barW = dmCount * side + (dmCount - 1) * dmGap; withZip = true; modules = dmModules; module = dmModule
        }
        if (barH < dots(3.0, dpi) && dmModule == 0) return null
        val used = titleH + titleGap + barH + gap + numberH
        val dx = dots(t.offsetXMm, dpi); val dy = dots(t.offsetYMm, dpi)
        val top = margin + (usableH - used) / 2 + dy
        return LabelPlan(
            dotsAcross = across, dotsAlong = along, rotated = rotated, readW = readW, readH = readH,
            module = module, withZip = withZip, modules = modules,
            barX = (readW - barW) / 2 + dx, barY = top + titleH + titleGap, barW = barW, barH = barH,
            titleY = top, titleH = titleH, numberY = top + titleH + titleGap + barH + gap, numberH = numberH,
            margin = margin, dx = dx, digitSpacingPct = t.digitSpacingPct.coerceIn(0, 60), dmCount = dmCount, dmGap = dmGap, barThin = t.barThinDots.coerceIn(0, 3),
        )
    }
}

package com.labelrescue.core.print

/**
 * A 1-bit label image in the printer's frame: [width] dots across the print head, [height] dots
 * along the feed, row by row, true = black.
 */
class MonoImage(val width: Int, val height: Int, val black: BooleanArray) {
    init { require(width > 0 && height > 0 && black.size == width * height) }
    operator fun get(x: Int, y: Int) = black[y * width + x]

    /** Rows packed 8 dots per byte, leftmost dot in the high bit; [oneIsBlack] picks the bit meaning. */
    fun packed(oneIsBlack: Boolean, leftPad: Int = 0): Pair<Int, ByteArray> {
        val w = width + leftPad
        val bpr = (w + 7) / 8
        val out = ByteArray(bpr * height)
        for (y in 0 until height) for (bx in 0 until bpr) {
            var v = 0
            for (bit in 0 until 8) {
                val x = bx * 8 + bit - leftPad
                val dot = x in 0 until width && this[x, y]
                if (dot == oneIsBlack) v = v or (0x80 ushr bit)
            }
            out[y * bpr + bx] = v.toByte()
        }
        return bpr to out
    }
}

/** How the label printer is talked to. Both are sent as one byte stream over Bluetooth. */
enum class PrinterLanguage(val title: String) {
    /** TSC's label language: most 4x6 thermal label printers (Jadens, iDPRT, Beeprt, ...). */
    TSPL("TSPL (label printers, try first)"),
    /** Epson's receipt language, raster image: many small and receipt-style thermal printers. */
    ESC_POS("ESC/POS (receipt-style printers)");
}

/** Print options the app keeps. [invert]: the printer reads the image bits the other way round. */
data class PrintOptions(
    val language: PrinterLanguage = PrinterLanguage.TSPL,
    val dpi: Int = 203,
    val gapMm: Double = 3.0,
    val shiftMm: Double = 0.0,
    /** Moves the print along the feed (+ later on the label, - earlier): TSPL SHIFT. */
    val alongMm: Double = 0.0,
    val invert: Boolean = false,
    /** Print darkness 0-15 (TSPL DENSITY); -1 = the printer's own setting. Lower if gaps between bars fill in. */
    val density: Int = -1,
    /** Print speed, inches per second (TSPL SPEED); 0 = the printer's own. Slower is usually sharper. */
    val speed: Int = 0,
    val copies: Int = 1,
)

object PrinterCommands {
    private fun mm(v: Double): String = if (v == Math.floor(v)) v.toInt().toString() else "%.1f".format(java.util.Locale.US, v)

    fun build(img: MonoImage, size: LabelSize, o: PrintOptions): ByteArray = when (o.language) {
        PrinterLanguage.TSPL -> tspl(img, size, o)
        PrinterLanguage.ESC_POS -> escPos(img, o)
    }

    /** TSPL: label size and gap, then the image as BITMAP (a 0 bit prints black in TSPL). */
    fun tspl(img: MonoImage, size: LabelSize, o: PrintOptions): ByteArray {
        val shift = LabelPlanner.dots(o.shiftMm, o.dpi)
        val (bpr, data) = img.packed(oneIsBlack = o.invert)
        val head = buildString {
            append("SIZE ${mm(size.acrossMm)} mm,${mm(size.alongMm)} mm\r\n")
            append("GAP ${mm(o.gapMm)} mm,0 mm\r\n")
            append("DIRECTION 1,0\r\n")
            append("REFERENCE ${maxOf(0, shift)},0\r\n")
            append("SHIFT ${LabelPlanner.dots(o.alongMm, o.dpi)}\r\n")
            if (o.density in 0..15) append("DENSITY ${o.density}\r\n")
            if (o.speed in 1..6) append("SPEED ${o.speed}\r\n")
            append("CLS\r\n")
            append("BITMAP 0,0,$bpr,${img.height},0,")
        }.toByteArray(Charsets.US_ASCII)
        val tail = "\r\nPRINT 1,${o.copies.coerceIn(1, 20)}\r\n".toByteArray(Charsets.US_ASCII)
        return head + data + tail
    }

    /** TSPL: the printer feeds a few labels and measures the label length and gap itself. */
    fun calibrate(size: LabelSize): ByteArray =
        "SIZE ${mm(size.acrossMm)} mm,${mm(size.alongMm)} mm\r\nGAPDETECT\r\nHOME\r\n".toByteArray(Charsets.US_ASCII)

    /** ESC/POS: initialise, raster image (GS v 0, a 1 bit prints black), feed to the next label. */
    fun escPos(img: MonoImage, o: PrintOptions): ByteArray {
        val pad = maxOf(0, LabelPlanner.dots(o.shiftMm, o.dpi))
        val (bpr, data) = img.packed(oneIsBlack = !o.invert, leftPad = pad)
        val out = java.io.ByteArrayOutputStream()
        repeat(o.copies.coerceIn(1, 20)) {
            out.write(byteArrayOf(0x1B, 0x40))                                 // ESC @
            out.write(byteArrayOf(0x1D, 0x76, 0x30, 0x00,                      // GS v 0, normal size
                (bpr and 0xFF).toByte(), (bpr shr 8).toByte(),
                (img.height and 0xFF).toByte(), (img.height shr 8).toByte()))
            out.write(data)
            out.write(byteArrayOf(0x1D, 0x0C))                                 // GS FF: to the next label
        }
        return out.toByteArray()
    }
}

/**
 * Everything the Print button uses, as one line of text the owner can export ("Copy settings")
 * and Claude can build in as the default, so a fresh install prints with one tap.
 * [printerName]: matched against the phone's paired devices (the address differs per phone).
 */
data class PrintProfile(
    val printerName: String? = null,
    val printerAddress: String? = null,
    /** "system" = Android printing. */
    val system: Boolean = false,
    val label: LabelSize = LabelSize.PRESETS.first(),
    val options: PrintOptions = PrintOptions(),
    val tweaks: LayoutTweaks = LayoutTweaks(),
) {
    fun encode(): String {
        val o = options; val t = tweaks
        val kv = linkedMapOf(
            "v" to "1",
            "printer" to (printerName ?: ""), "address" to (printerAddress ?: ""), "system" to if (system) "1" else "0",
            "label" to label.name, "across_mm" to fmt(label.acrossMm), "along_mm" to fmt(label.alongMm),
            "language" to o.language.name, "dpi" to o.dpi.toString(), "gap_mm" to fmt(o.gapMm),
            "shift_mm" to fmt(o.shiftMm), "along_shift_mm" to fmt(o.alongMm), "invert" to if (o.invert) "1" else "0", "density" to o.density.toString(), "speed" to o.speed.toString(),
            "bar_dots" to t.barDots.toString(), "bar_height_pct" to t.barHeightPct.toString(),
            "title_pct" to t.titlePct.toString(), "number_pct" to t.numberPct.toString(),
            "digit_spacing_pct" to t.digitSpacingPct.toString(), "text_gap_mm" to fmt(t.textGapMm),
            "margin_mm" to fmt(t.marginMm), "offset_x_mm" to fmt(t.offsetXMm), "offset_y_mm" to fmt(t.offsetYMm), "bar_width_mm" to fmt(t.barWidthMm), "bar_height_mm" to fmt(t.barHeightMm), "style" to if (t.dataMatrix) "datamatrix" else "code128", "dm_count" to t.dmCount.toString(), "dm_size_mm" to fmt(t.dmSizeMm), "dm_gap_mm" to fmt(t.dmGapMm), "bar_thin_dots" to t.barThinDots.toString(),
        )
        return "LRPRINT " + kv.entries.joinToString(";") { (k, v) -> "$k=" + v.replace(";", ",").replace("=", "-") }
    }

    companion object {
        private fun fmt(v: Double) = if (v == Math.floor(v)) v.toInt().toString() else "%.2f".format(java.util.Locale.US, v).trimEnd('0')

        /** Reads [encode]'s text; unknown or bad values fall back to defaults. Null if it isn't a profile. */
        fun decode(text: String): PrintProfile? {
            val body = text.trim().substringAfter("LRPRINT ", "").ifEmpty { return null }
            val m = body.split(';').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
            fun d(k: String, def: Double, r: ClosedFloatingPointRange<Double>) = m[k]?.toDoubleOrNull()?.takeIf { it in r } ?: def
            fun i(k: String, def: Int, r: IntRange) = m[k]?.toIntOrNull()?.takeIf { it in r } ?: def
            val dl = PrintOptions(); val dt = LayoutTweaks()
            val across = d("across_mm", LabelSize.PRESETS.first().acrossMm, 8.0..120.0)
            val along = d("along_mm", LabelSize.PRESETS.first().alongMm, 8.0..310.0)
            return PrintProfile(
                printerName = m["printer"]?.takeIf { it.isNotEmpty() },
                printerAddress = m["address"]?.takeIf { Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}").matches(it) },
                system = m["system"] == "1",
                label = LabelSize(m["label"]?.takeIf { it.isNotEmpty() } ?: "Custom", across, along),
                options = PrintOptions(
                    language = runCatching { PrinterLanguage.valueOf(m["language"] ?: "") }.getOrDefault(dl.language),
                    dpi = i("dpi", dl.dpi, 100..600), gapMm = d("gap_mm", dl.gapMm, 0.0..10.0),
                    shiftMm = d("shift_mm", dl.shiftMm, 0.0..60.0), alongMm = d("along_shift_mm", dl.alongMm, -30.0..30.0),
                    invert = m["invert"] == "1", density = i("density", dl.density, -1..15), speed = i("speed", dl.speed, 0..6),
                ),
                tweaks = LayoutTweaks(
                    barDots = i("bar_dots", dt.barDots, 0..12), barHeightPct = i("bar_height_pct", dt.barHeightPct, 20..300),
                    titlePct = i("title_pct", dt.titlePct, 0..300), numberPct = i("number_pct", dt.numberPct, 20..300),
                    digitSpacingPct = i("digit_spacing_pct", dt.digitSpacingPct, 0..60), textGapMm = d("text_gap_mm", dt.textGapMm, 0.0..10.0),
                    marginMm = d("margin_mm", dt.marginMm, 0.0..10.0), offsetXMm = d("offset_x_mm", dt.offsetXMm, -30.0..30.0),
                    offsetYMm = d("offset_y_mm", dt.offsetYMm, -30.0..30.0),
                    barWidthMm = d("bar_width_mm", dt.barWidthMm, 0.0..300.0), barHeightMm = d("bar_height_mm", dt.barHeightMm, 0.0..100.0),
                    dataMatrix = m["style"] == "datamatrix", dmCount = i("dm_count", dt.dmCount, 1..8),
                    dmSizeMm = d("dm_size_mm", dt.dmSizeMm, 0.0..100.0), dmGapMm = d("dm_gap_mm", dt.dmGapMm, 0.0..30.0), barThinDots = i("bar_thin_dots", dt.barThinDots, 0..3),
                ),
            )
        }

        /**
         * The one print setup the app uses (owner's exported settings, Dec 5, DataMatrix row chosen):
         * JD-268BT, USPS 2DPRNT labels. Only the printer choice is saved per phone.
         */
        const val BUILT_IN = "LRPRINT v=1;printer=JD-268BT;system=0;label=USPS 2DPRNT, 1-1/4 x 4-3/8 in;across_mm=31.75;along_mm=111.1;" +
            "language=TSPL;dpi=203;gap_mm=3;shift_mm=0;along_shift_mm=0;invert=0;density=5;speed=1;bar_dots=12;bar_height_pct=90;" +
            "title_pct=100;number_pct=75;digit_spacing_pct=0;text_gap_mm=1.4;margin_mm=1.2;offset_x_mm=0;offset_y_mm=0;" +
            "bar_width_mm=101.09;bar_height_mm=17.14;style=datamatrix;dm_count=4;dm_size_mm=18.02;dm_gap_mm=7;bar_thin_dots=0"
        val DEFAULT: PrintProfile get() = decode(BUILT_IN) ?: PrintProfile()
    }
}

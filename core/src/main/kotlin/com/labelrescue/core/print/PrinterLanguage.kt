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

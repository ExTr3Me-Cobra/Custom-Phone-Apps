package com.labelrescue.core.barcode

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reader Shape Guard (Dec 25; the owner's crashes and freezes of Dec 18-24). ML Kit's barcode library ended its process
 * (abort inside libbarhopper) on the Bar Straightener's copy of a damaged barcode: 60 px high and 3,750 to 4,954 px wide.
 *
 * Measured, not guessed (ML Kit Shape Lab, module mlkitlab, workflow mlkit-shape-lab.yml: 2,075 pictures, each read in a
 * process of its own on an emulator, once with the phone's arm64 library and once with the x86_64 one; both agree on
 * every picture):
 *  - the reader ends on ANY lying picture wider than 42 times its height, whatever is on it (a blank one too): 42 to 1
 *    is fine and 43 to 1 ends it at every height from 32 to 300 px; an upright picture never ends it (to 100 to 1), nor
 *    does size (16,000 x 400 and 6,000 x 4,000 are fine);
 *  - a picture with a side under 32 px is refused with an error;
 *  - on a low strip the reader finds no barcode even when it survives: of 48 readable 60-high strips (clean, worn, pale
 *    print; 1,200 to 8,000 px wide) it read 0 as they were and 0 as build 626's guard handed them over (squeezed, paper
 *    above and below), but 48 of 48 once the strip itself was stretched to an eighth of its length in height.
 * So: a picture more than [ROOMY] times longer than it is across is stretched across until it is [ROOMY] to 1 (straight
 * bars lose nothing by it, slanted ones get more upright); beyond [LONG] px it is first squeezed along its length; a
 * picture left with a side under [SMALLEST] px gets paper around it; any other picture longer than [LONGEST] px is made
 * smaller as a whole. What goes to the reader is therefore never thinner than about [ROOMY] to 1: far inside the line.
 * Boxes of what the reader finds are put back into the given image's own pixels.
 */
object ReaderShape {
    /** The reader ends beyond 42 to 1 (lying). Nothing this guard hands over may come near it. */
    const val ENDS_BEYOND = 42
    const val ROOMY = 8
    const val LONG = 8000
    const val LONGEST = 3072
    const val SMALLEST = 36

    class Fitted(val image: GrayImage, private val fx: Double, private val fy: Double, private val dx: Int, private val dy: Int, private val w: Int, private val h: Int) {
        /** A box found in [image], in the pixels of the image that was fitted. */
        fun back(b: IntRect): IntRect {
            val l = ((b.left - dx) / fx).roundToInt().coerceIn(0, w); val r = ((b.right - dx) / fx).roundToInt().coerceIn(0, w)
            val t = ((b.top - dy) / fy).roundToInt().coerceIn(0, h); val bt = ((b.bottom - dy) / fy).roundToInt().coerceIn(0, h)
            return IntRect(l, t, r, bt)
        }
    }

    fun thin(w: Int, h: Int): Boolean = max(w, h) > ROOMY.toLong() * min(w, h)
    private fun even(n: Int) = n + (n and 1)

    /** Null = the image is fine as it is. */
    fun fit(img: GrayImage): Fitted? {
        val w = img.width; val h = img.height
        if (w < 1 || h < 1) return null
        var nw = w; var nh = h
        if (thin(w, h)) {
            if (w >= h) { nw = min(even(w), LONG); nh = even(ceil(nw / ROOMY.toDouble()).toInt()) }
            else { nh = min(even(h), LONG); nw = even(ceil(nh / ROOMY.toDouble()).toInt()) }
        } else if (max(w, h) > LONGEST) {
            val f = LONGEST.toDouble() / max(w, h)
            nw = max(2, even((w * f).toInt())); nh = max(2, even((h * f).toInt()))
        }
        val pw = max(nw, SMALLEST); val ph = max(nh, SMALLEST)
        if (pw == w && ph == h) return null
        val sc = if (nw == w && nh == h) img else img.scaled(nw, nh)
        if (pw == nw && ph == nh) return Fitted(sc, nw.toDouble() / w, nh.toDouble() / h, 0, 0, w, h)
        // Paper: the image's own light level, so the added rows read as more of the same paper.
        val hist = IntArray(256)
        for (v in sc.data) hist[v.toInt() and 0xFF]++
        var acc = 0L; var paper = 255
        val need = sc.data.size * 0.95
        for (i in 0..255) { acc += hist[i]; if (acc >= need) { paper = i; break } }
        val dx = (pw - nw) / 2; val dy = (ph - nh) / 2
        val out = GrayImage.filled(pw, ph, paper)
        for (y in 0 until nh) System.arraycopy(sc.data, y * nw, out.data, (y + dy) * pw + dx, nw)
        return Fitted(out, nw.toDouble() / w, nh.toDouble() / h, dx, dy, w, h)
    }
}

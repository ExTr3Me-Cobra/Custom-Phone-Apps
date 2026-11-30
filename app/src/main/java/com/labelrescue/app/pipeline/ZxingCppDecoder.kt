package com.labelrescue.app.pipeline

import com.labelrescue.core.barcode.BarcodeDecoder
import com.labelrescue.core.barcode.BarcodeKind
import com.labelrescue.core.barcode.BarcodeRead
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import zxingcpp.BarcodeReader

/**
 * zxing-cpp (Apache-2.0): the maintained C++ ZXing, generally more tolerant of blur and damage
 * than the Java port, for Code 128 and DataMatrix. A third full decoder next to ML Kit and ZXing.
 */
class ZxingCppDecoder : BarcodeDecoder {
    private val reader = BarcodeReader().apply {
        options.formats = setOf(BarcodeReader.Format.CODE_128, BarcodeReader.Format.DATA_MATRIX, BarcodeReader.Format.MAXI_CODE)
        options.tryHarder = true
        options.tryRotate = true
        options.tryInvert = true
        options.tryDownscale = true
        options.tryDenoise = true
    }

    @Synchronized
    override fun decode(img: GrayImage): List<BarcodeRead> {
        // zxing-cpp 3.1.1 read just past the end of the image on a phone (native crash, fault on a
        // page boundary). The image goes in with a white border and zxing-cpp is told to read
        // only its inner part, so any overread lands in the border, not unmapped memory.
        val bmp = Images.toBitmap(padded(img))
        val crop = android.graphics.Rect(PAD - QUIET, PAD - QUIET, PAD + img.width + QUIET, PAD + img.height + QUIET)
        return try {
            com.labelrescue.app.data.NativeWatch.track("zxing-cpp [${img.width}x${img.height}]") { reader.read(bmp, crop, 0) }.mapNotNull { r ->
                val text = r.text ?: return@mapNotNull null
                val kind = when (r.format) {
                    BarcodeReader.Format.CODE_128 -> BarcodeKind.CODE_128
                    BarcodeReader.Format.DATA_MATRIX -> BarcodeKind.DATA_MATRIX
                    else -> BarcodeKind.OTHER
                }
                val p = r.position
                val box = p?.let {
                    val xs = listOf(it.topLeft.x, it.topRight.x, it.bottomLeft.x, it.bottomRight.x)
                    val ys = listOf(it.topLeft.y, it.topRight.y, it.bottomLeft.y, it.bottomRight.y)
                    // Positions are in the crop: back to the image (the crop starts QUIET px before it).
                    IntRect(xs.min() - QUIET, ys.min() - QUIET, xs.max() - QUIET, ys.max() - QUIET)
                }
                BarcodeRead(kind, text, "zxing-cpp", box)
            }
        } catch (e: Throwable) {
            emptyList()
        } finally {
            bmp.recycle()
        }
    }

    private fun padded(img: GrayImage): GrayImage {
        val out = GrayImage.filled(img.width + 2 * PAD, img.height + 2 * PAD, 255)
        for (y in 0 until img.height) System.arraycopy(img.data, y * img.width, out.data, (y + PAD) * out.width + PAD, img.width)
        return out
    }

    private companion object {
        /** White border added around the image, and how much of it zxing-cpp sees (quiet zone). */
        const val PAD = 48
        const val QUIET = 16
    }
}

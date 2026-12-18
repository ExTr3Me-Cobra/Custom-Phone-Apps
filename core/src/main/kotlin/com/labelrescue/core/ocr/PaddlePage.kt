package com.labelrescue.core.ocr

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.NetRunner
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Whole-page OCR with PaddleOCR (PP-OCRv5 mobile): the text detector finds the lines anywhere in
 * the image, the line recognizer reads each one, and the result has line, word and character
 * boxes in image coordinates, like ML Kit's.
 *
 * [detector] is the fixed-shape detector: input [SIZE, SIZE, 3] (NHWC, ImageNet normalized),
 * output a [SIZE, SIZE] text probability map. Each image is scaled to fit and padded with paper.
 */
class PaddlePage(private val detector: NetRunner, private val rec: TextRecognizer) : TextRecognizer {

    override fun recognize(img: GrayImage): OcrPage = readBoxes(img, detect(img))

    /** The line recognizer alone (one cut-out line in, its text out): Sideways Label Check. */
    val lineReader: TextRecognizer get() = rec

    /**
     * Reads the lines in [boxes] (from [detect] on an image of the same size and place) without a
     * detector pass. Audit A3: the CLAHE page reuses the gray page's boxes.
     */
    fun readBoxes(img: GrayImage, boxes: List<IntRect>): OcrPage {
        val lines = ArrayList<OcrLine>()
        for (b0 in boxes) {
            val b = b0.intersect(IntRect(0, 0, img.width, img.height))
            if (b.isEmpty) continue
            val page = rec.recognize(img.crop(b))
            for (l in page.lines) {
                fun sh(r: IntRect?) = r?.let { IntRect(it.left + b.left, it.top + b.top, it.right + b.left, it.bottom + b.top) }
                val els = l.elements.map { e -> OcrElement(e.text, e.confidence, sh(e.box), e.symbols.map { s -> OcrSymbol(s.text, s.confidence, sh(s.box)) }) }
                lines += OcrLine(l.text, l.confidence, b, 0f, els)
            }
        }
        return OcrPage(lines.sortedBy { it.box?.top ?: 0 })
    }

    /** Text line boxes: probability map thresholded, connected components, grown back (DBNet "unclip"). */
    fun detect(img: GrayImage): List<IntRect> {
        val s = min(SIZE.toDouble() / img.width, SIZE.toDouble() / img.height)
        val w = max(1, (img.width * s).roundToInt()).coerceAtMost(SIZE); val h = max(1, (img.height * s).roundToInt()).coerceAtMost(SIZE)
        val small = img.scaled(w, h)
        val input = FloatArray(SIZE * SIZE * 3)
        // Same float math as (v / 255f - MEAN[c]) / STD[c] per pixel, looked up per gray level.
        val pad = FloatArray(3) { c -> (1f - MEAN[c]) / STD[c] }
        val sd = small.data
        for (y in 0 until SIZE) {
            var o = y * SIZE * 3
            for (x in 0 until SIZE) {
                if (x < w && y < h) {
                    val g = (sd[y * w + x].toInt() and 0xFF) * 3
                    input[o] = LUT[g]; input[o + 1] = LUT[g + 1]; input[o + 2] = LUT[g + 2]
                } else { input[o] = pad[0]; input[o + 1] = pad[1]; input[o + 2] = pad[2] }
                o += 3
            }
        }
        val prob = detector.run(input, SIZE, SIZE)
        val on = BooleanArray(w * h) { prob[(it / w) * SIZE + it % w] > 0.3f }
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val out = ArrayList<IntRect>()
        for (i in on.indices) {
            if (!on[i] || seen[i]) continue
            var sp = 0; stack[sp++] = i; seen[i] = true
            var l = w; var r = 0; var t = h; var b = 0; var n = 0; var score = 0.0
            while (sp > 0) {
                val p = stack[--sp]; val x = p % w; val y = p / w
                l = min(l, x); r = max(r, x); t = min(t, y); b = max(b, y); n++; score += prob[y * SIZE + x]
                if (x > 0) { val q = p - 1; if (on[q] && !seen[q]) { seen[q] = true; stack[sp++] = q } }
                if (x < w - 1) { val q = p + 1; if (on[q] && !seen[q]) { seen[q] = true; stack[sp++] = q } }
                if (y > 0) { val q = p - w; if (on[q] && !seen[q]) { seen[q] = true; stack[sp++] = q } }
                if (y < h - 1) { val q = p + w; if (on[q] && !seen[q]) { seen[q] = true; stack[sp++] = q } }
            }
            if (n < 12 || score / n < 0.6 || b - t < 3) continue
            val bw = r - l + 1; val bh = b - t + 1
            val d = (bw * bh * 1.5 / (2.0 * (bw + bh))).roundToInt()
            val box = IntRect(((l - d) / s).roundToInt(), ((t - d) / s).roundToInt(), ((r + 1 + d) / s).roundToInt(), ((b + 1 + d) / s).roundToInt())
                .intersect(IntRect(0, 0, img.width, img.height))
            if (box.width >= 8 && box.height >= 8) out += box
        }
        return out
    }

    companion object {
        const val SIZE = 960
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        /** Detector input value for each gray level and channel: (g / 255f - MEAN[c]) / STD[c]. */
        internal val LUT = FloatArray(256 * 3) { i -> (i / 3 / 255f - MEAN[i % 3]) / STD[i % 3] }
    }
}

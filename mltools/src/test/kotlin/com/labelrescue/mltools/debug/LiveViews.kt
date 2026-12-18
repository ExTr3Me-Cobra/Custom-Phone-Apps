package com.labelrescue.mltools.debug

import com.labelrescue.core.fusion.RecoveryOutput
import com.labelrescue.core.fusion.Source
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.mltools.LiveFeed
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Job-specific live pictures for the PC runner window (owner, Dec 6: every photo test showed the same
 * whole label; each job should show what IT is doing). Small pictures cut in the scan worker
 * ([Snap.of], so whole frames are never kept) and drawn here: the evidence grid (each tool's reading of
 * each digit, green = the true digit, red = a wrong one), the number line, the Digit Crops with their
 * fused digit, the barcode the solver works on, and the label with the found boxes.
 */
internal object LiveViews {
    enum class Focus { NUMBER, DIGITS, BARCODE, BOXES, FULL }

    /** What a job's window shows: its close-up, the tool row/columns to outline, and its own count. */
    class View(val focus: Focus, val caption: String, val highlight: Source? = null, val cols: IntRange? = null,
               val statLabel: String? = null, val stat: ((RecoveryOutput) -> Boolean)? = null)

    fun forTool(tool: String): View = when (tool) {
        "same-label-digit-matcher" -> View(Focus.DIGITS, "Digit Crops (the matcher compares these)", Source.SELF_TEMPLATE,
            statLabel = "Matcher had a say") { o -> o.perSource[Source.SELF_TEMPLATE]?.any { it != null } == true }
        "damaged-barcode-solver" -> View(Focus.BARCODE, "the barcode the solver works on", Source.BARCODE_PARTIAL,
            statLabel = "Solver read digits") { o -> o.partial != null }
        "data-matrix-repair" -> View(Focus.FULL, "label (its square code is what is repaired)", Source.DATAMATRIX,
            statLabel = "Found by the square code") { o -> o.fullDecodeBy?.contains("DataMatrix") == true }
        "first-2-digit-finder" -> View(Focus.NUMBER, "number line (first 2 digits outlined)", cols = 0..1)
        "shipper-digit-patterns" -> View(Focus.NUMBER, "number line (shipper's usual start outlined)", cols = 0..9)
        "learned-barcode-positions" -> View(Focus.BOXES, "barcode search (blue barcode, green digits)",
            statLabel = "Barcode found") { o -> o.barcodeArea != null }
        "smudge-cleaner-model" -> View(Focus.DIGITS, "Digit Crops (cleaned before reading)", Source.DIGIT_MODEL)
        "layout-guess-model" -> View(Focus.BOXES, "barcode and digit boxes found")
        "sureness" -> View(Focus.NUMBER, "number line")
        else -> View(Focus.NUMBER, "number line")
    }

    /** Title Case name for the window ("damaged-barcode-solver" -> "Damaged Barcode Solver"; "all-on" -> "Every Tool"). */
    fun title(tool: String) = if (tool == "all-on") "Every Tool" else tool.split('-').joinToString(" ") { w -> if (w.all { it.isDigit() }) w else w.replaceFirstChar { it.uppercase() } }

    /** The small pictures one scan needs, cut from its frames inside the worker. */
    class Snap(val number: GrayImage?, val digits: List<GrayImage>, val barcode: GrayImage?, val label: GrayImage,
               val boxes: List<Pair<IntRect, Int>>) {
        companion object {
            fun of(out: RecoveryOutput, frames: List<GrayImage>, focus: Focus): Snap? {
                if (!LiveFeed.on || frames.isEmpty()) return null
                val locs = out.locations.toSortedMap()
                val f0 = locs.values.groupingBy { it.frame }.eachCount().maxByOrNull { it.value }?.key ?: 0
                val fr = frames.getOrElse(f0) { frames[0] }
                val numBox = locs.values.filter { it.frame == f0 }.map { it.box }.reduceOrNull { a, b ->
                    IntRect(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom)) }
                val number = if (focus == Focus.NUMBER || focus == Focus.DIGITS) numBox?.let { cut(fr, pad(it, 0.25, 0.6), 720) } else null
                val digits = if (focus == Focus.DIGITS) locs.values.filter { it.frame == f0 }.map { cut(fr, pad(it.box, 0.15, 0.15), 64) } else emptyList()
                val bc = out.barcodeArea
                val barcode = if (focus == Focus.BARCODE && bc != null) cut(frames.getOrElse(bc.frame) { frames[0] }, pad(bc.box, 0.05, 0.3), 720) else null
                val label = cut(frames[0], IntRect(0, 0, frames[0].width, frames[0].height), 460)
                val s = 460.0 / max(frames[0].width, frames[0].height)
                fun sc(r: IntRect) = IntRect((r.left * s).toInt(), (r.top * s).toInt(), (r.right * s).toInt(), (r.bottom * s).toInt())
                val boxes = ArrayList<Pair<IntRect, Int>>()
                if (focus == Focus.BOXES) {
                    bc?.let { boxes += sc(it.box) to 0x3b82f6 }
                    locs.values.forEach { boxes += sc(it.box) to 0x22c55e }
                }
                return Snap(number, digits, barcode, label, boxes)
            }
        }
    }

    private fun pad(r: IntRect, fx: Double, fy: Double): IntRect {
        val dx = (r.width * fx).toInt(); val dy = (r.height * fy).toInt()
        return IntRect(r.left - dx, r.top - dy, r.right + dx, r.bottom + dy)
    }

    /** Cuts [box] (clamped) out of [img], scaled so its longer side is at most [maxSide]. */
    fun cut(img: GrayImage, box: IntRect, maxSide: Int): GrayImage {
        val l = box.left.coerceIn(0, img.width - 1); val t = box.top.coerceIn(0, img.height - 1)
        val r = box.right.coerceIn(l + 1, img.width); val b = box.bottom.coerceIn(t + 1, img.height)
        val s = min(1.0, maxSide.toDouble() / max(r - l, b - t))
        val w = max(1, ((r - l) * s).roundToInt()); val h = max(1, ((b - t) * s).roundToInt())
        val out = GrayImage(w, h)
        for (y in 0 until h) for (x in 0 until w) out[x, y] = img[min(r - 1, l + (x / s).toInt()), min(b - 1, t + (y / s).toInt())]
        return out
    }

    // --- drawing ---
    class Canvas(val w: Int, val h: Int, bg: Int = 0x151a22) {
        val px = IntArray(w * h) { bg }
        fun fill(x0: Int, y0: Int, x1: Int, y1: Int, c: Int) {
            for (y in max(0, y0) until min(h, y1)) for (x in max(0, x0) until min(w, x1)) px[y * w + x] = c
        }
        fun outline(x0: Int, y0: Int, x1: Int, y1: Int, c: Int, t: Int = 2) {
            fill(x0, y0, x1, y0 + t, c); fill(x0, y1 - t, x1, y1, c); fill(x0, y0, x0 + t, y1, c); fill(x1 - t, y0, x1, y1, c)
        }
        fun gray(img: GrayImage, x0: Int, y0: Int, dw: Int = img.width, dh: Int = img.height) {
            for (y in 0 until dh) for (x in 0 until dw) {
                val v = img[min(img.width - 1, x * img.width / dw), min(img.height - 1, y * img.height / dh)]
                if (x0 + x in 0 until w && y0 + y in 0 until h) px[(y0 + y) * w + x0 + x] = (v shl 16) or (v shl 8) or v
            }
        }
        fun text(s: String, x0: Int, y0: Int, scale: Int, c: Int) {
            var x = x0
            for (ch in s.uppercase()) {
                val g = FONT[ch] ?: FONT['?']!!
                for (row in 0 until 5) for (col in 0 until 3) if ((g[row] shr (2 - col)) and 1 == 1) fill(x + col * scale, y0 + row * scale, x + (col + 1) * scale, y0 + (row + 1) * scale, c)
                x += 4 * scale
            }
        }
        fun write(name: String) = LiveFeed.rgb(name, w, h, px)
    }

    /** Each tool's best digit per position (rows), against the true number; outlines the job's tool/columns. */
    fun grid(out: RecoveryOutput, truth: String, top: String, view: View): Canvas? {
        val f = out.format ?: return null
        val n = f.length; val off = f.routingLength
        if (out.slots.size != n) return null
        val names = linkedMapOf(Source.OCR to "TEXT", Source.OCR2 to "TEXT 2", Source.DIGIT_MODEL to "DIGIT", Source.BARCODE_PARTIAL to "BARCODE",
            Source.SELF_TEMPLATE to "MATCHER", Source.DATAMATRIX to "SQUARE")
        val rows = names.keys.filter { s -> out.perSource[s]?.any { it != null } == true || s == view.highlight }
        val cell = 22; val lw = 96; val w = lw + n * cell + 8; val h = (2 + rows.size) * cell + 12
        val c = Canvas(w, h)
        fun truthAt(i: Int) = if (i >= off) truth.getOrNull(i - off) else null
        val y0 = 6
        c.text("TRUE", 6, y0 + 4, 3, 0x9aa7b8)
        c.text("ANSWER", 6, y0 + cell + 4, 2, 0x9aa7b8)
        for (i in 0 until n) {
            val x = lw + i * cell
            truthAt(i)?.let { c.text(it.toString(), x + 5, y0 + 4, 3, 0xe6edf3) }
            val a = top.getOrNull(i - off)?.takeIf { i >= off } ?: out.slots[i].best
            val ok = truthAt(i) == null || a == truthAt(i)
            c.fill(x + 1, y0 + cell + 1, x + cell - 1, y0 + 2 * cell - 1, if (ok) 0x14532d else 0x7f1d1d)
            c.text(a.toString(), x + 5, y0 + cell + 4, 3, 0xffffff)
        }
        rows.forEachIndexed { r, s ->
            val y = y0 + (2 + r) * cell
            c.text(names[s]!!, 6, y + 6, 2, if (s == view.highlight) 0xfacc15 else 0x9aa7b8)
            val list = out.perSource[s]
            for (i in 0 until n) {
                val x = lw + i * cell
                val d = list?.getOrNull(i) ?: continue
                val t = truthAt(i)
                val col = when { d.bestP < 0.3 -> 0x2a3240; t == null || d.best == t -> 0x166534; else -> 0xb91c1c }
                c.fill(x + 1, y + 1, x + cell - 1, y + cell - 1, col)
                c.text(d.best.toString(), x + 5, y + 4, 3, if (d.bestP < 0.3) 0x6b7280 else 0xffffff)
            }
            if (s == view.highlight) c.outline(lw - 2, y, lw + n * cell + 2, y + cell, 0xfacc15)
        }
        view.cols?.let { cr -> c.outline(lw + (off + cr.first) * cell - 1, 2, lw + (off + cr.last + 1) * cell + 1, h - 2, 0xfacc15) }
        return c
    }

    /** Digit Crops in a row with the fused digit under each (green right, red wrong). */
    fun wall(snap: Snap, out: RecoveryOutput, truth: String, top: String): Canvas? {
        if (snap.digits.isEmpty()) return null
        val f = out.format ?: return null; val off = f.routingLength
        val keys = out.locations.toSortedMap().filter { it.value.frame == out.locations.values.groupingBy { l -> l.frame }.eachCount().maxByOrNull { e -> e.value }?.key }.keys.toList()
        val ch = 56; val cw = 40; val per = min(keys.size, snap.digits.size)
        val c = Canvas(8 + per * (cw + 4), ch + 34)
        for (k in 0 until per) {
            val i = keys[k]; val x = 6 + k * (cw + 4)
            c.gray(snap.digits[k], x, 4, cw, ch)
            val a = top.getOrNull(i - off) ?: out.slots.getOrNull(i)?.best ?: '?'
            val t = if (i >= off) truth.getOrNull(i - off) else null
            c.fill(x, ch + 8, x + cw, ch + 30, if (t == null || a == t) 0x14532d else 0x7f1d1d)
            c.text(a.toString(), x + 14, ch + 12, 3, 0xffffff)
        }
        return c
    }

    fun boxes(snap: Snap): Canvas {
        val c = Canvas(snap.label.width, snap.label.height)
        c.gray(snap.label, 0, 0)
        for ((r, col) in snap.boxes) c.outline(r.left, r.top, r.right, r.bottom, col, 2)
        return c
    }

    /** Writes the job's pictures; returns the panel list for LiveFeed.update. */
    fun panels(view: View, snap: Snap?, out: RecoveryOutput, truth: String, top: String): List<Pair<String, String>> {
        if (snap == null) return emptyList()
        val p = ArrayList<Pair<String, String>>()
        when (view.focus) {
            Focus.NUMBER -> snap.number?.let { Canvas(it.width, it.height).apply { gray(it, 0, 0) }.write("focus.ppm"); p += "focus.ppm" to view.caption }
            Focus.DIGITS -> wall(snap, out, truth, top)?.let { it.write("focus.ppm"); p += "focus.ppm" to view.caption }
            Focus.BARCODE -> snap.barcode?.let { Canvas(it.width, it.height).apply { gray(it, 0, 0) }.write("focus.ppm"); p += "focus.ppm" to view.caption }
            Focus.BOXES -> { boxes(snap).write("focus.ppm"); p += "focus.ppm" to view.caption }
            Focus.FULL -> { Canvas(snap.label.width, snap.label.height).apply { gray(snap.label, 0, 0) }.write("focus.ppm"); p += "focus.ppm" to view.caption }
        }
        grid(out, truth, top, view)?.let { it.write("grid.ppm"); p += "grid.ppm" to "each tool's digit reads (green right, red wrong)" }
        return p
    }

    /** One Digit Crop being cut: its box on [LiveViews.cutter]'s photo, the 32x32 cut (CharCrop ink 0..1) and its digit. */
    class Cut(val box: IntRect, val crop: FloatArray?, val digit: Char?, val colour: Int = 0xfacc15)

    /**
     * Crop cutter view (Dec 18: CropsFromPhotoTest, HandCropTest, ReportCardDigitCropperTest): the number line of the photo
     * being cut, a box drawn round each digit, and under it the Digit Crops as saved, each with its digit. Written as
     * [name] only when the runner window is on; display only (the saved files are cut before this and never from it).
     */
    fun cutter(img: GrayImage, cuts: List<Cut>, name: String = "cut.ppm"): Boolean {
        if (!LiveFeed.on || cuts.isEmpty()) return false
        val u = cuts.map { it.box }.reduce { a, b -> a.union(b) }
        // A single box (hand recrop) gets its neighbours as context: at least 4 box heights wide.
        val area = pad(u, 0.08, 0.9).let { r -> val cx = (r.left + r.right) / 2; val half = max(r.width, 4 * u.height) / 2
            IntRect(cx - half, r.top, cx + half, r.bottom) }.let { r -> IntRect(r.left.coerceIn(0, img.width - 1), r.top.coerceIn(0, img.height - 1),
            r.right.coerceIn(1, img.width), r.bottom.coerceIn(1, img.height)) }
        if (area.isEmpty) return false
        val line = cut(img, area, 760)
        val s = line.width.toDouble() / area.width
        val cw = 34; val per = max(1, min(cuts.size, (line.width - 8) / (cw + 4)))
        val rows = (cuts.size + per - 1) / per
        val w = max(line.width + 12, 8 + per * (cw + 4)); val top = 6 + line.height + 8
        val c = Canvas(w, top + rows * (cw + 26) + 4)
        c.gray(line, 6, 6)
        for (k in cuts) {
            val b = k.box
            c.outline(6 + ((b.left - area.left) * s).toInt(), 6 + ((b.top - area.top) * s).toInt(),
                6 + ((b.right - area.left) * s).toInt(), 6 + ((b.bottom - area.top) * s).toInt(), k.colour, 1)
        }
        val n = com.labelrescue.core.ml.CharCrop.SIZE
        cuts.forEachIndexed { i, k ->
            val x = 6 + (i % per) * (cw + 4); val y = top + (i / per) * (cw + 26)
            val g = GrayImage(n, n)
            k.crop?.let { cr -> for (j in 0 until minOf(cr.size, n * n)) g[j % n, j / n] = 255 - (cr[j] * 255).toInt().coerceIn(0, 255) }
                ?: run { for (j in 0 until n * n) g[j % n, j / n] = 60 }
            c.gray(g, x, y, cw, cw)
            c.fill(x, y + cw + 2, x + cw, y + cw + 22, if (k.colour == 0xef4444) 0x7f1d1d else 0x1f2937)
            k.digit?.let { c.text(it.toString(), x + 11, y + cw + 5, 3, 0xffffff) }
        }
        c.write(name)
        return true
    }

    private val FONT: Map<Char, IntArray> = mapOf(
        '0' to intArrayOf(7, 5, 5, 5, 7), '1' to intArrayOf(2, 6, 2, 2, 7), '2' to intArrayOf(7, 1, 7, 4, 7), '3' to intArrayOf(7, 1, 7, 1, 7),
        '4' to intArrayOf(5, 5, 7, 1, 1), '5' to intArrayOf(7, 4, 7, 1, 7), '6' to intArrayOf(7, 4, 7, 5, 7), '7' to intArrayOf(7, 1, 2, 2, 2),
        '8' to intArrayOf(7, 5, 7, 5, 7), '9' to intArrayOf(7, 5, 7, 1, 7), 'A' to intArrayOf(2, 5, 7, 5, 5), 'B' to intArrayOf(6, 5, 6, 5, 6),
        'C' to intArrayOf(7, 4, 4, 4, 7), 'D' to intArrayOf(6, 5, 5, 5, 6), 'E' to intArrayOf(7, 4, 6, 4, 7), 'F' to intArrayOf(7, 4, 6, 4, 4),
        'G' to intArrayOf(7, 4, 5, 5, 7), 'H' to intArrayOf(5, 5, 7, 5, 5), 'I' to intArrayOf(7, 2, 2, 2, 7), 'J' to intArrayOf(1, 1, 1, 5, 7),
        'K' to intArrayOf(5, 5, 6, 5, 5), 'L' to intArrayOf(4, 4, 4, 4, 7), 'M' to intArrayOf(5, 7, 7, 5, 5), 'N' to intArrayOf(6, 5, 5, 5, 5),
        'O' to intArrayOf(7, 5, 5, 5, 7), 'P' to intArrayOf(7, 5, 7, 4, 4), 'Q' to intArrayOf(7, 5, 5, 7, 1), 'R' to intArrayOf(6, 5, 6, 5, 5),
        'S' to intArrayOf(7, 4, 7, 1, 7), 'T' to intArrayOf(7, 2, 2, 2, 2), 'U' to intArrayOf(5, 5, 5, 5, 7), 'V' to intArrayOf(5, 5, 5, 5, 2),
        'W' to intArrayOf(5, 5, 7, 7, 5), 'X' to intArrayOf(5, 5, 2, 5, 5), 'Y' to intArrayOf(5, 5, 2, 2, 2), 'Z' to intArrayOf(7, 1, 2, 4, 7),
        ' ' to intArrayOf(0, 0, 0, 0, 0), '?' to intArrayOf(7, 1, 2, 0, 2), '-' to intArrayOf(0, 0, 7, 0, 0), '.' to intArrayOf(0, 0, 0, 0, 2),
        ':' to intArrayOf(0, 2, 0, 2, 0), '%' to intArrayOf(5, 1, 2, 4, 5),
    )
}

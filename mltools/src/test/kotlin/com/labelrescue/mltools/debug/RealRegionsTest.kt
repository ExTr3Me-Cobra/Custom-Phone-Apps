package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.DetectedRegion
import com.labelrescue.core.ml.RegionModel
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.core.usps.ImpbParser
import com.labelrescue.mltools.DatasetWriter
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Region-detector training samples from the owner's real label photos, labelled automatically:
 * BARCODE where ZXing decoded the label's own number, TRACKING_TEXT the text line holding most of
 * the true digits, SERVICE_BANNER a line naming a USPS service, ZIP 5-digit ZIP lines. Photos stay
 * private: PHOTOS = photos.list ("path|truth", paths relative to its folder), OUT = folder (inside
 * the private photos repo) for regions_real.lrd + regions_real.files.txt.
 */
class RealRegionsTest {
    private val services = Regex("GROUND ADVANTAGE|PRIORITY MAIL|PARCEL SELECT|MEDIA MAIL|FIRST[- ]CLASS|PRESORTED|LIBRARY MAIL|EXPRESS", RegexOption.IGNORE_CASE)

    /**
     * ZXing gives a 1D barcode as the one scan line it read (a box 1 px tall), which left every real
     * barcode mask empty. Grow it up and down while the rows still show the same bars: each row,
     * thresholded at the line's own mid-grey, must agree with the read line on >= 80% of its pixels.
     */
    internal fun barArea(img: GrayImage, b: IntRect): IntRect {
        if (b.bottom - b.top > 8) return b
        val l = max(0, b.left); val r = min(img.width, b.right); if (r - l < 20) return b
        val y0 = ((b.top + b.bottom) / 2).coerceIn(0, img.height - 1)
        val line = IntArray(r - l) { img[l + it, y0] }
        val mid = (line.max() + line.min()) / 2
        val ref = BooleanArray(line.size) { line[it] < mid }
        fun same(y: Int) = (0 until ref.size).count { (img[l + it, y] < mid) == ref[it] } >= 0.8 * ref.size
        val cap = (0.6 * (r - l)).roundToInt()
        var top = y0; while (top > 0 && y0 - top < cap && same(top - 1)) top--
        var bot = y0; while (bot < img.height - 1 && bot - y0 < cap && same(bot + 1)) bot++
        return IntRect(l, top, r, bot + 1)
    }

    @Test fun build() {
        val list = System.getenv("PHOTOS")?.let { File(it) }; val out = System.getenv("OUT")?.let { File(it) }
        assumeTrue(list != null && out != null)
        out!!.mkdirs()
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val page = PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()), PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
        val zx = ZxingDecoder()
        val g = RegionModel.INPUT / RegionModel.STRIDE
        val kinds = DetectedRegion.Kind.entries
        val names = StringBuilder()
        DatasetWriter(File(out, "regions_real.lrd"), mapOf("kind" to "regions", "h" to RegionModel.INPUT, "w" to RegionModel.INPUT, "c" to 1, "label" to listOf(g, g, RegionModel.KINDS))).use { w ->
            var liveN = 0
            // Photos with hand-drawn white blanking boxes teach a layout that real labels don't have (owner Q, Dec 7).
            val blanked = File(list!!.parentFile, "blanked.list").takeIf { it.exists() }?.readLines()
                ?.filter { !it.startsWith("#") }?.map { it.substringBefore("|") }?.toSet() ?: emptySet()
            for (row in list.readLines()) {
                val (rel, truth) = row.split("|").let { it[0] to it.getOrElse(1) { "" } }
                if (truth.length !in setOf(13, 22, 26)) continue
                if (rel in blanked) continue
                if (com.labelrescue.mltools.ExamSplit.isExam(truth)) continue // exam photos are never trained on
                val f = File(list.parentFile, rel); if (!f.exists()) continue
                val bi = ImageIO.read(f) ?: continue
                val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
                val img = GrayImage.fromArgb(bi.width, bi.height, px).limited(1440)
                liveN++
                com.labelrescue.mltools.LiveFeed.gray("photo.ppm", img, 420)
                com.labelrescue.mltools.LiveFeed.update("Mark Where The Barcode And Number Are On Your Photos", "Photo $liveN ($rel)", null,
                    listOf(Triple("Photos looked at", "$liveN", "#e6edf3"), Triple("Samples kept", "${w.count}", "#22c55e")), listOf("photo.ppm" to "now marking"))
                val boxes = HashMap<DetectedRegion.Kind, MutableList<IntRect>>()
                for (r in zx.decode(img)) if (r.box != null && ImpbParser.extractFromPayload(r.text).any { it.tracking == truth } || (r.box != null && r.text.endsWith(truth)))
                    boxes.getOrPut(DetectedRegion.Kind.BARCODE) { ArrayList() } += barArea(img, r.box!!)
                for (l in page.recognize(img).lines) {
                    val b = l.box ?: continue
                    val d = l.text.filter { it.isDigit() }
                    if (d.length >= truth.length * 0.6 && truth.windowed(6).count { it in d } >= 3) boxes.getOrPut(DetectedRegion.Kind.TRACKING_TEXT) { ArrayList() } += b
                    else if (services.containsMatchIn(l.text)) boxes.getOrPut(DetectedRegion.Kind.SERVICE_BANNER) { ArrayList() } += b
                    else if (Regex("(?<!\\d)\\d{5}(-\\d{4})?(?!\\d)").containsMatchIn(l.text) && l.text.length < 40) boxes.getOrPut(DetectedRegion.Kind.ZIP) { ArrayList() } += b
                }
                // Only photos where both the barcode and the number line were found: their masks are trustworthy.
                if (boxes[DetectedRegion.Kind.BARCODE].isNullOrEmpty() || boxes[DetectedRegion.Kind.TRACKING_TEXT].isNullOrEmpty()) continue
                val s = min(RegionModel.INPUT.toDouble() / img.width, RegionModel.INPUT.toDouble() / img.height)
                val small = img.scaled(max(1, (img.width * s).roundToInt()), max(1, (img.height * s).roundToInt()))
                val x = ByteArray(RegionModel.INPUT * RegionModel.INPUT) { 255.toByte() }
                for (yy in 0 until small.height) for (xx in 0 until small.width) x[yy * RegionModel.INPUT + xx] = small[xx, yy].toByte()
                val mask = ByteArray(g * g * kinds.size)
                val cell = RegionModel.STRIDE / s
                for ((k, kind) in kinds.withIndex()) for (r in boxes[kind].orEmpty()) for (cy in 0 until g) for (cx in 0 until g) {
                    val ix = min(r.right.toDouble(), (cx + 1) * cell) - max(r.left.toDouble(), cx * cell)
                    val iy = min(r.bottom.toDouble(), (cy + 1) * cell) - max(r.top.toDouble(), cy * cell)
                    if (ix > 0 && iy > 0 && ix * iy >= 0.25 * cell * cell) mask[(cy * g + cx) * kinds.size + k] = 1
                }
                w.add(x, mask); names.append(rel).append('\n')
            }
            println("real region samples: ${w.count}")
        }
        File(out, "regions_real.files.txt").writeText(names.toString())
    }
}

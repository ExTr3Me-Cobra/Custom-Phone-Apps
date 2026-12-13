package com.labelrescue.mltools.debug

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.LabelCorners
import com.labelrescue.core.image.LabelCorners.Pt
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.math.max

/**
 * How the Label Corner Finder behaves on torn labels: for each whole-label photo in PHOTOS (one path per line) that it
 * warps, paint background over a corner, a chunk of a side, or a strip along the bottom, and find the corners again.
 * Writes OUT/torn.txt (photo|variant|warp/none|corner error % of the label diagonal vs the undamaged outline|why) and
 * OUT/torn/<n>_<variant>.png (damaged photo, outline drawn) for an eye check.
 */
class TornLabelTest {
    @Test fun torn() {
        val list = System.getenv("PHOTOS")?.let(::File); val out = System.getenv("OUT")?.let(::File)
        assumeTrue(list != null && out != null)
        File(out, "torn").mkdirs()
        val rep = StringBuilder()
        var n = 0
        for (p in list!!.readLines().map { it.trim() }.filter { it.isNotEmpty() }) {
            val bi = ImageIO.read(File(p)) ?: continue
            val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val img = GrayImage.fromArgb(bi.width, bi.height, px)
            val q0 = LabelCorners.find(img) ?: continue
            n++
            val c = q0.points
            val cx = c.sumOf { it.x } / 4; val cy = c.sumOf { it.y } / 4
            // Background tone: median just outside the label.
            val ring = ArrayList<Int>()
            for (k in 0 until 4) for (t in 0..20) {
                val a = c[k]; val b = c[(k + 1) % 4]
                val x = a.x + (b.x - a.x) * t / 20.0; val y = a.y + (b.y - a.y) * t / 20.0
                val ox = cx + (x - cx) * 1.08; val oy = cy + (y - cy) * 1.08
                if (ox >= 0 && oy >= 0 && ox < img.width && oy < img.height) ring += img[ox.toInt(), oy.toInt()]
            }
            val bg = ring.sorted().let { if (it.isEmpty()) 90 else it[it.size / 2] }
            val diag = hypot(c[0].x - c[2].x, c[0].y - c[2].y)
            val short = minOf(q0.outW, q0.outH).toDouble()
            fun lerp(a: Pt, b: Pt, t: Double) = Pt(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
            fun inPoly(poly: List<Pt>, x: Double, y: Double): Boolean {
                var inside = false; var j = poly.size - 1
                for (i in poly.indices) {
                    val a = poly[i]; val b = poly[j]
                    if ((a.y > y) != (b.y > y) && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) inside = !inside
                    j = i
                }
                return inside
            }
            fun paint(poly: List<Pt>): GrayImage {
                val im = img.copy()
                // Slightly beyond the label so no paper rim is left.
                val grown = poly.map { Pt(cx + (it.x - cx) * 1.0, cy + (it.y - cy) * 1.0) }
                val x0 = max(0, grown.minOf { it.x }.toInt() - 2); val x1 = minOf(img.width - 1, grown.maxOf { it.x }.toInt() + 2)
                val y0 = max(0, grown.minOf { it.y }.toInt() - 2); val y1 = minOf(img.height - 1, grown.maxOf { it.y }.toInt() + 2)
                for (y in y0..y1) for (x in x0..x1) if (inPoly(grown, x + 0.5, y + 0.5)) im[x, y] = bg
                return im
            }
            fun outward(a: Pt, s: Double) = Pt(cx + (a.x - cx) * s, cy + (a.y - cy) * s)
            val variants = LinkedHashMap<String, List<Pt>>()
            for ((k, name) in listOf("corner_tl", "corner_tr", "corner_br", "corner_bl").withIndex()) {
                val a = c[k]; val prev = c[(k + 3) % 4]; val next = c[(k + 1) % 4]
                val f = 0.30 * short
                val p1 = lerp(a, prev, f / hypot(prev.x - a.x, prev.y - a.y)); val p2 = lerp(a, next, f / hypot(next.x - a.x, next.y - a.y))
                variants[name] = listOf(outward(p1, 1.06), outward(a, 1.06), outward(p2, 1.06), lerp(p1, p2, 0.5))
            }
            for ((k, name) in listOf(0 to "chunk_top", 1 to "chunk_right")) {
                val a = c[k]; val b = c[(k + 1) % 4]
                val m0 = lerp(a, b, 0.35); val m1 = lerp(a, b, 0.65)
                val depth = 0.15 * short
                val inx = cx - (m0.x + m1.x) / 2; val iny = cy - (m0.y + m1.y) / 2; val il = hypot(inx, iny)
                val d0 = Pt(m0.x + inx / il * depth, m0.y + iny / il * depth); val d1 = Pt(m1.x + inx / il * depth * 0.6, m1.y + iny / il * depth * 0.6)
                variants[name] = listOf(outward(m0, 1.06), outward(m1, 1.06), d1, d0)
            }
            // Strip torn off along the bottom (side bl-br), 12% of the height.
            run {
                val t = 0.12
                val l = lerp(c[3], c[0], t); val r = lerp(c[2], c[1], t)
                variants["strip_bottom"] = listOf(l, r, outward(c[2], 1.06), outward(c[3], 1.06))
            }
            for ((name, poly) in variants) {
                val im = paint(poly)
                var why = ""
                val q = LabelCorners.find(im, { why = it })
                val err = q?.points?.zip(c)?.maxOf { (a, b) -> hypot(a.x - b.x, a.y - b.y) }?.let { it / diag * 100 }
                rep.append("$p|$name|${if (q != null) "warp" else "none"}|${err?.let { "%.1f".format(it) } ?: "-"}|$why\n")
                val f = 600.0 / max(im.width, im.height)
                val o = BufferedImage((im.width * f).toInt(), (im.height * f).toInt(), BufferedImage.TYPE_INT_RGB)
                val sm = im.scaled(o.width, o.height)
                for (y in 0 until o.height) for (x in 0 until o.width) { val v = sm[x, y]; o.setRGB(x, y, (v shl 16) or (v shl 8) or v) }
                val g2 = o.createGraphics(); g2.stroke = BasicStroke(2f)
                if (q != null) {
                    g2.color = Color(0, 200, 0)
                    val pts = q.points
                    for (k in 0 until 4) g2.drawLine((pts[k].x * f).toInt(), (pts[k].y * f).toInt(), (pts[(k + 1) % 4].x * f).toInt(), (pts[(k + 1) % 4].y * f).toInt())
                }
                g2.dispose()
                ImageIO.write(o, "png", File(out, "torn/${n}_$name.png"))
            }
        }
        File(out, "torn.txt").writeText(rep.toString())
        println("TORN photos=$n")
    }
}

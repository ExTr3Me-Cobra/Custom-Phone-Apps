package com.labelrescue.mltools.debug

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.LabelCorners
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Label Corner Finder eye check: for every photo in LIST (photos.list), the photo with the found corners drawn
 * (green outline, or a red "no warp" reason) next to the warped label, 4 photos per numbered sheet, to OUT.
 * OUT/index.txt: sheet slot -> photo path, result. Local debugging; sheets hold real labels, keep them private.
 */
class LabelCornersSheetTest {
    @Test fun sheets() {
        val list = System.getenv("LIST")?.let(::File); val out = System.getenv("OUT")?.let(::File)
        assumeTrue(list != null && out != null)
        out!!.mkdirs()
        val rows = list!!.readLines().mapNotNull { r -> r.split("|").first().trim().takeIf { it.isNotEmpty() } }
            .map { File(it).let { f -> if (f.isAbsolute) f else File(list.parentFile, it) } }.filter { it.exists() && ImageIO.read(it) != null }.distinct()
        val cell = 420; val perSheet = 4
        val index = StringBuilder()
        var found = 0
        for ((s, chunk) in rows.chunked(perSheet).withIndex()) {
            val sheet = BufferedImage(cell * 2, cell * chunk.size, BufferedImage.TYPE_INT_RGB)
            val g = sheet.createGraphics(); g.color = Color.WHITE; g.fillRect(0, 0, sheet.width, sheet.height)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 20)
            for ((i, f) in chunk.withIndex()) {
                val id = "${s + 1}.${i + 1}"
                val img: GrayImage = PhotoKit.load(f)
                var why = ""
                val t0 = System.nanoTime()
                var cand: LabelCorners.Quad? = null
                var q = LabelCorners.find(img, { why = it }) { cand = it }
                var mesh = false
                // MESH=1: photos without an outline try the Printed Line Mesh (blue outline, segments drawn).
                var segs: List<com.labelrescue.core.image.LineMesh.Seg> = emptyList()
                if (q == null && System.getenv("MESH") != null) {
                    var mw = ""
                    q = com.labelrescue.core.image.LineMesh.find(img, { mw = it }) { segs = it }
                    why = "$why / mesh: $mw"; mesh = q != null
                }
                val ms = (System.nanoTime() - t0) / 1_000_000
                val k = cell.toDouble() / maxOf(img.width, img.height)
                g.drawImage(toBi(img.scaled((img.width * k).toInt().coerceAtLeast(1), (img.height * k).toInt().coerceAtLeast(1))), 0, i * cell, null)
                if (q != null) {
                    found++
                    g.color = if (mesh) Color.BLUE else Color.GREEN; g.stroke = BasicStroke(3f)
                    if (mesh) {
                        val ks = k
                        g.color = Color.MAGENTA; g.stroke = BasicStroke(1f)
                        for (sg in segs) g.drawLine((sg.a.x * ks).toInt(), (sg.a.y * ks).toInt() + i * cell, (sg.b.x * ks).toInt(), (sg.b.y * ks).toInt() + i * cell)
                        g.color = Color.BLUE; g.stroke = BasicStroke(3f)
                    }
                    val p = q.points
                    for (j in 0 until 4) {
                        val a = p[j]; val b = p[(j + 1) % 4]
                        g.drawLine((a.x * k).toInt(), (a.y * k).toInt() + i * cell, (b.x * k).toInt(), (b.y * k).toInt() + i * cell)
                    }
                    g.color = Color.RED; g.fillOval((q.tl.x * k).toInt() - 6, (q.tl.y * k).toInt() + i * cell - 6, 12, 12)
                    val wImg = LabelCorners.warp(img, q)
                    val kw = cell.toDouble() / maxOf(wImg.width, wImg.height)
                    g.drawImage(toBi(wImg.scaled((wImg.width * kw).toInt().coerceAtLeast(1), (wImg.height * kw).toInt().coerceAtLeast(1))), cell, i * cell, null)
                } else {
                    cand?.let { c ->
                        g.color = Color.ORANGE; g.stroke = BasicStroke(3f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(10f, 6f), 0f)
                        val p = c.points
                        for (j in 0 until 4) { val a = p[j]; val b = p[(j + 1) % 4]; g.drawLine((a.x * k).toInt(), (a.y * k).toInt() + i * cell, (b.x * k).toInt(), (b.y * k).toInt() + i * cell) }
                    }
                    g.color = Color.RED; g.drawString("NO WARP", cell + 20, i * cell + 40)
                    g.font = Font(Font.SANS_SERIF, Font.PLAIN, 14); g.drawString(why.take(55), cell + 20, i * cell + 70); g.font = Font(Font.SANS_SERIF, Font.BOLD, 20)
                }
                g.color = Color.BLUE; g.drawString(id, 8, i * cell + 26)
                g.color = Color.BLACK; g.drawLine(0, i * cell, sheet.width, i * cell)
                index.append("$id|${f.path}|${if (q != null) (if (mesh) "mesh" else "warp") else "none"}|$why|${ms}ms\n")
            }
            ImageIO.write(sheet, "png", File(out, "sheet_%03d.png".format(s + 1)))
        }
        File(out, "index.txt").writeText(index.toString())
        println("label corners: $found of ${rows.size} photos warped; sheets in $out")
    }

    private fun toBi(img: GrayImage): BufferedImage {
        val bi = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until img.height) for (x in 0 until img.width) { val v = img[x, y]; bi.setRGB(x, y, (v shl 16) or (v shl 8) or v) }
        return bi
    }
}

package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.LabelCorners
import com.labelrescue.core.ups.UpsNumber
import com.labelrescue.core.usps.CheckDigits
import com.labelrescue.core.usps.ImpbParser
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Are our "true numbers" really true? Collects every truth (private photos.list, confirmed_numbers.csv of every
 * archived export, Data Matrix Crop names, real_crops / damaged exam / retired exam / UPS crops / cases.txt) and flags:
 *  - BADCHECK: check digit (USPS mod 10, S10, UPS 1Z) fails;
 *  - PREFIX: one truth is the start of another (the 22-of-26 mistake);
 *  - CONFLICT (photos only, PHOTOS=private repo root): a barcode or Data Matrix on the photo (or its straightened copy)
 *    decodes a valid number that differs from the truth; AGREE when one equals it.
 * Writes OUT/truth_audit.txt.
 */
class TruthAuditTest {
    @Test fun run() {
        val priv = System.getenv("PHOTOS")?.let(::File); val out = System.getenv("OUT")?.let(::File)
        assumeTrue(priv != null && out != null); out!!.mkdirs()
        val src = LinkedHashMap<String, MutableSet<String>>()   // truth -> where it came from
        fun add(t: String, where: String) { val n = t.trim().uppercase(); if (n.length >= 10) src.getOrPut(n) { linkedSetOf() } += where }
        val photos = File(priv, "photos.list").readLines().mapNotNull { l -> l.split("|").takeIf { it.size >= 2 && it[1].isNotBlank() }?.let { it[0] to it[1].trim() } }
        photos.forEach { add(it.second, "photo:${it.first}") }
        File(priv, "exports").listFiles()?.forEach { e -> File(e, "confirmed_numbers.csv").takeIf { it.exists() }?.readLines()?.drop(1)?.forEach { l ->
            l.split(",").firstOrNull { c -> c.trim().let { it.length >= 20 && (it.all(Char::isDigit) || it.startsWith("1Z")) } }?.let { add(it, "confirmed:${e.name}") } } }
        File(priv, "datamatrix").list()?.forEach { add(it.substringBefore("_"), "dm:$it") }
        val repo = File("..")
        File(repo, "training/real_crops/labels.csv").readLines().drop(1).forEach { add(it.split(",").last(), "real_crops") }
        listOf("training/real_damaged_test", "training/exam_retired").forEach { d -> File(repo, d).list()?.filter { it.endsWith(".png") }?.forEach { add(it.substringBefore("_"), d.substringAfterLast("/")) } }
        File(repo, "training/ups_crops/labels.csv").readLines().drop(1).forEach { add(it.split(",").last(), "ups_crops") }
        File(repo, "mltools/src/test/resources/real/cases.txt").readLines().filter { !it.startsWith("#") && it.contains("|") }.forEach { add(it.split("|")[1], "cases") }

        fun valid(t: String) = when {
            t.startsWith("1Z") -> UpsNumber.isValid(t)
            t.length == 13 && t[0].isLetter() -> CheckDigits.isValidS10(t)
            t.all(Char::isDigit) -> CheckDigits.isValidMod10(t)
            else -> false
        }
        val rep = StringBuilder("truths: ${src.size}\n")
        for ((t, w) in src) if (!valid(t)) rep.append("BADCHECK $t  <- ${w.take(4)}\n")
        val all = src.keys.toList()
        for (a in all) for (b in all) if (a != b && b.startsWith(a)) rep.append("PREFIX $a is the start of $b  <- ${src[a]!!.take(3)} / ${src[b]!!.take(3)}\n")

        val zx = ZxingDecoder(); var agree = 0; var none = 0; var conflict = 0
        for ((p, truth) in photos) {
            val f = File(priv, p); if (!f.exists()) continue
            val bi = runCatching { ImageIO.read(f) }.getOrNull() ?: continue
            val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val img = GrayImage.fromArgb(bi.width, bi.height, px)
            val ims = mutableListOf(img, img.scaledBy(0.5))
            LabelCorners.find(img)?.let { ims += LabelCorners.warp(img, it) }
            val got = linkedSetOf<String>()
            for (im in ims) for (r in runCatching { zx.decode(im) }.getOrDefault(emptyList())) {
                ImpbParser.extractFromPayload(r.text).forEach { got += it.tracking }
                Regex("1Z[0-9A-Z]{16}").findAll(r.text.uppercase()).map { it.value }.filter(UpsNumber::isValid).forEach { got += it }
            }
            if (!truth.startsWith("1Z")) got.removeAll { it.startsWith("1Z") }   // UPS number on a dual USPS/UPS label
            when {
                truth.uppercase() in got -> agree++
                got.isEmpty() -> none++
                else -> { conflict++; rep.append("CONFLICT $p truth=$truth decoded=$got\n") }
            }
            if (truth.uppercase() in got && got.size > 1) rep.append("ALSO $p truth=$truth decoded=$got\n")
        }
        rep.append("photos: agree $agree, no decode $none, conflict $conflict\n")
        File(out, "truth_audit.txt").writeText(rep.toString())
        println(rep)
    }
}

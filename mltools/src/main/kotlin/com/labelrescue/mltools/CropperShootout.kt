package com.labelrescue.mltools

import com.labelrescue.core.fusion.DigitGrid
import com.labelrescue.core.fusion.DigitLocator
import com.labelrescue.core.fusion.DigitMarks
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.NetRunner
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.usps.LayoutFamily
import com.labelrescue.core.usps.TrackingFormat
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Digit Cropper shoot-out: every way of placing the digit boxes, on the same saved inputs (Layout Tool cache: the
 * number line's surroundings, the true boxes, the text reader's boxes, the barcode's box), as photographed and with
 * trouble added (few reader boxes, damage, a torn end). Graded per digit against the true box:
 * strict = centre within a quarter pitch and a quarter digit height; loose = within half.
 *   java ... CropperShootoutKt <cache dir> [locator.lrw] [digit_classifier.lrw] [only=<method,...>] [dump=<dir>]
 */
private class Row(val id: String, val name: String, val truth: String, val kind: String, val img: GrayImage, val truthBoxes: List<IntRect>,
                  val reader: List<IntRect?>, val bar: IntRect?, val app: List<IntRect?>, val charMap: GrayImage?)

private fun box(s: String): IntRect? = if (s == "-" || s.isBlank()) null else s.split(",").map { it.trim().toInt() }.let { IntRect(it[0], it[1], it[2], it[3]) }
private fun boxes(s: String): List<IntRect?> = if (s == "-" || s.isBlank()) emptyList() else s.split(";").map(::box)
private fun med(v: List<Double>) = v.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }

fun main(args: Array<String>) {
    val dir = File(args[0])
    val locNet: NetRunner? = args.getOrNull(1)?.takeIf { File(it).exists() }?.let { RefNet.load(File(it).readBytes()).runner() }
    val digNet: NetRunner? = args.getOrNull(2)?.takeIf { File(it).exists() }?.let { RefNet.load(File(it).readBytes()).runner() }
    val only = args.firstOrNull { it.startsWith("only=") }?.substring(5)?.split(",")?.toSet()
    val dump = args.firstOrNull { it.startsWith("dump=") }?.substring(5)?.let { File(it).apply { mkdirs() } }
    val rows = File(dir, "index.txt").readLines().filter { it.isNotBlank() }.map { l ->
        val p = l.split("|")
        val bi = ImageIO.read(File(dir, "${p[0]}.png")); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
        Row(p[0], p[1], p[2], p[3], GrayImage.fromArgb(bi.width, bi.height, px), boxes(p[5]).map { it!! }, boxes(p[6]), box(p[7]), boxes(p[8]),
            File(dir, "${p[0]}.craft.png").takeIf { it.exists() }?.let { f -> val b2 = ImageIO.read(f); val q = IntArray(b2.width * b2.height); b2.getRGB(0, 0, b2.width, b2.height, q, 0, b2.width); GrayImage.fromArgb(b2.width, b2.height, q) })
    }
    println("rows: ${rows.size} (intact ${rows.count { it.kind == "intact" }}, damaged ${rows.count { it.kind == "damaged" }}); with reader boxes ${rows.count { r -> r.reader.count { it != null } >= 2 }}")

    // Barcode-Anchored Spacing: where the number line sits relative to the barcode, learned from the other labels of the design.
    // The barcode's own left and right ends, measured from its bars just above the number line (the saved area box is loose).
    fun barEnds(r: Row): IntRect? {
        val t = r.truthBoxes; val h = med(t.map { it.height.toDouble() }); val top = t.minOf { it.top }
        val y1 = (top - 0.9 * h).toInt(); val y0 = max(0, (top - 2.4 * h).toInt()); if (y1 - y0 < 6) return null
        val img = r.img
        val bar = BooleanArray(img.width) { x -> var c = 0; for (y in y0 until y1) if (img[x, y] < 110) c++; c >= 0.8 * (y1 - y0) }
        // The widest stretch of bars with no blank wider than 1.5 digit heights inside.
        var best: IntRect? = null; var x = 0
        while (x < img.width) {
            if (!bar[x]) { x++; continue }
            var e = x; var last = x
            while (e < img.width && e - last <= 1.5 * h) { if (bar[e]) last = e; e++ }
            if (best == null || last - x > best.width) best = IntRect(x, y0, last + 1, y1)
            x = last + 1
        }
        return best?.takeIf { it.width > 8 * h && it.left > 2 && it.right < img.width - 2 }
    }
    val ends = rows.associate { it.id to barEnds(it) }
    println("barcode ends measured on ${ends.values.count { it != null }} of ${rows.size} labels")
    class Rel(val a: Double, val b: Double, val cy: Double, val hh: Double, val gap: Double)
    fun rel(r: Row): Rel? {
        val bar = ends[r.id] ?: return null; val bw = bar.width.toDouble(); if (bw < 20) return null
        val t = r.truthBoxes; val n = t.size
        val groups = TrackingFormat.groups(n); val starts = HashSet<Int>().also { s -> var i = 0; for (g in groups) { i += g; if (i < n) s += i } }
        val steps = (1 until n).map { i -> it(i, t) }
        val inG = med((1 until n).filter { it !in starts }.map { steps[it - 1] }); val atG = med(starts.map { steps[it - 1] })
        return Rel((t[0].centerX - bar.left) / bw, (t[n - 1].centerX - bar.left) / bw, (t.map { (it.top + it.bottom) / 2.0 }.average() - bar.bottom) / bw, med(t.map { it.height.toDouble() }) / bw,
            if (inG > 0) (atG / inG - 1).coerceIn(0.0, 1.5) else 0.5)
    }
    val rels = rows.associate { it.id to rel(it) }
    fun barcodeBoxes(r: Row): List<IntRect>? {
        val bar = ends[r.id] ?: return null; val bw = bar.width.toDouble()
        val fam = LayoutFamily.of(r.truth); val n = r.truth.length
        val same = rows.filter { it.id != r.id && it.truth != r.truth && it.truth.length == n && LayoutFamily.of(it.truth) == fam }.mapNotNull { rels[it.id] }
        if (System.getenv("DBG") != null) rels[r.id]?.let { me -> println("REL ${r.name} fam $fam n $n pool ${same.size}: a %.3f b %.3f cy %.3f hh %.3f gap %.2f".format(me.a, me.b, me.cy, me.hh, me.gap)) }
        val pool = same.takeIf { it.size >= 2 } ?: rows.filter { it.id != r.id && it.truth != r.truth && it.truth.length == n }.mapNotNull { rels[it.id] }
        if (pool.size < 2) return null
        val a = med(pool.map { it.a }); val b = med(pool.map { it.b }); val cy = med(pool.map { it.cy }); val hh = med(pool.map { it.hh }); val gap = med(pool.map { it.gap })
        val groups = TrackingFormat.groups(n); val starts = HashSet<Int>().also { s -> var i = 0; for (g in groups) { i += g; if (i < n) s += i } }
        val pitch = (b - a) * bw / (n - 1 + gap * starts.size)
        var x = bar.left + a * bw; val yc = bar.bottom + cy * bw; val h = hh * bw
        return (0 until n).map { i ->
            if (i > 0) x += pitch * (if (i in starts) 1 + gap else 1.0)
            IntRect((x - pitch / 2).roundToInt(), (yc - h / 2).roundToInt(), (x + pitch / 2).roundToInt(), (yc + h / 2).roundToInt())
        }
    }

    fun groupsOf(n: Int) = TrackingFormat.groups(n)
    val methods = LinkedHashMap<String, (Row, GrayImage, List<IntRect?>, Boolean) -> List<IntRect?>?>()
    methods["Current Digit Cropper (app)"] = { r, _, _, asIs -> if (asIs) r.app else null }
    methods["(true boxes, for reference)"] = { r, _, _, _ -> r.truthBoxes }
    methods["Digit Grid (current core)"] = { r, img, rd, _ ->
        if (rd.size < r.truth.length) null else DigitGrid.fit(img, r.truth.length, rd) { rd[it] != null }?.let { g -> DigitGrid.shiftByGaps(img, g) ?: g }
    }
    if (locNet != null) methods["Digit Locator Model + Fit"] = { r, img, rd, _ -> DigitLocator.locateFromBoxes(locNet, img, rd, r.truth.length, groupsOf(r.truth.length)) { if (System.getenv("DBG") != null) println("WHY ${r.name}: $it (reader boxes ${rd.count { b -> b != null }}, heights ${rd.filterNotNull().map { b -> b.height }.sorted()}, true h ${r.truthBoxes[0].height})") }?.boxes }
    methods["Ink + Fit"] = { r, img, rd, _ -> DigitLocator.locateFromBoxes({ s: GrayImage -> DigitMarks.ink(s) }, img, rd, r.truth.length, groupsOf(r.truth.length))?.boxes }
    if (digNet != null) methods["Sliding Digit Reader + Fit"] = { r, img, rd, _ -> DigitLocator.locateFromBoxes({ s: GrayImage -> DigitMarks.sliding(digNet, s) }, img, rd, r.truth.length, groupsOf(r.truth.length))?.boxes }
    // Downloaded character detector: its character-centre map (dark = centre), read along the strip. As photographed only.
    val charMarker = { st: GrayImage ->
        val m = st.width / DigitLocator.STRIDE; val h = st.height
        val col = FloatArray(m) { j -> var best = 0; for (v in h / 4 until 3 * h / 4) for (u in j * 2..j * 2 + 1) best = max(best, 255 - st[u, v]); best / 255f }
        // Only the peaks count (the map is a soft blob per character).
        val heat = FloatArray(m) { j -> val a = col[max(0, j - 1)]; val c = col[min(m - 1, j + 1)]; if (col[j] >= a && col[j] >= c) col[j] else col[j] * 0.5f }
        DigitLocator.Marks(heat, FloatArray(m), FloatArray(m) { ((h - DigitLocator.DIGIT) / 2 / h).toFloat() }, FloatArray(m) { ((h + DigitLocator.DIGIT) / 2 / h).toFloat() })
    }
    methods["Downloaded Character Detector + Fit"] = { r, _, rd, asIs -> if (!asIs || r.charMap == null) null else DigitLocator.locateFromBoxes(charMarker, r.charMap, rd, r.truth.length, groupsOf(r.truth.length))?.boxes }
    methods["Barcode-Anchored Spacing"] = { r, _, _, _ -> barcodeBoxes(r) }
    if (locNet != null) methods["Locator, else Barcode-Anchored line"] = { r, img, rd, _ ->
        DigitLocator.locateFromBoxes(locNet, img, rd, r.truth.length, groupsOf(r.truth.length))?.boxes
            ?: barcodeBoxes(r)?.let { bb -> DigitLocator.locateFromBoxes(locNet, img, bb, r.truth.length, groupsOf(r.truth.length))?.boxes }
    }

    val reader = digNet?.let { com.labelrescue.core.ml.DigitModel(it) }
    class Tally { var read = 0; var digits = 0; var strict = 0; var loose = 0; var labels = 0; var allStrict = 0; var allLoose = 0; var none = 0; val bad = ArrayList<String>() }
    val conditions = listOf("as photographed", "few reader boxes (6 in a row)", "damage added (intact labels)", "left third torn off (intact labels)",
        "seen at an angle: spacing shrinks by a third along the line (intact labels)", "wavy: line bends up and down by a third of a digit (intact labels)")
    val out = StringBuilder()
    for ((ci, cond) in conditions.withIndex()) for (kind in listOf("intact", "damaged")) {
        if (ci >= 2 && kind == "damaged") continue
        val tallies = methods.keys.filter { only == null || only.any { o -> it.startsWith(o) } }.associateWith { Tally() }
        for (r in rows.filter { it.kind == kind }) {
            val rnd = Random(r.id.hashCode() * 31 + ci)
            val n = r.truth.length; var t = r.truthBoxes
            val th = med(t.map { it.height.toDouble() })
            val pitch = med(t.zipWithNext().map { (a, b) -> (b.centerX - a.centerX).toDouble() }.filter { it > 0 })
            var img = r.img; var rd = r.reader
            val line = IntRect(t.minOf { it.left }, t.minOf { it.top }, t.maxOf { it.right }, t.maxOf { it.bottom })
            when (ci) {
                1 -> { val have = rd.indices.filter { rd[it] != null }; if (have.size > 6) { val s = rnd.nextInt(have.size - 5); val keep = have.subList(s, s + 6).toSet(); rd = rd.mapIndexed { i, b -> b.takeIf { i in keep } } } }
                2 -> {
                    img = img.copy()
                    repeat(3 + rnd.nextInt(6)) { val lw = 1 + rnd.nextInt(max(1, (th * 0.12).toInt())); val x0 = line.left + rnd.nextInt(max(1, line.width - lw))
                        for (x in x0 until min(img.width, x0 + lw)) for (y in max(0, line.top - 4) until min(img.height, line.bottom + 4)) img[x, y] = max(img[x, y], 215 + rnd.nextInt(12)) }
                    img = Damage.heavy(img, line, rnd, 2)
                    img = com.labelrescue.core.synth.Synth.fade(img, 0.2 + rnd.nextDouble() * 0.35)
                    rd = rd.map { b -> b?.takeIf { rnd.nextBoolean() }?.let { val j = (th * 0.15).toInt() + 1; IntRect(it.left + rnd.nextInt(-j, j + 1), it.top + rnd.nextInt(-j, j + 1), it.right + rnd.nextInt(-j, j + 1), it.bottom + rnd.nextInt(-j, j + 1)) } }
                }
                4, 5 -> {
                    // new picture(x, y) = old picture(sx(x), y + wy(x)); boxes move the other way.
                    val w = img.width; val a = if (ci == 4) 0.2 * (if (rnd.nextBoolean()) 1 else -1) else 0.0
                    val amp = if (ci == 5) th / 3 else 0.0; val lam = th * (9 + rnd.nextDouble() * 8); val ph = rnd.nextDouble() * 6.28
                    fun sx(x: Double) = x * (1 - a) + a * x * x / w                 // monotone for |a| < 1; ends stay put
                    fun wy(x: Double) = amp * kotlin.math.sin(2 * Math.PI * x / lam + ph)
                    fun inv(xs: Double): Double { var lo = 0.0; var hi = w.toDouble(); repeat(40) { val m = (lo + hi) / 2; if (sx(m) < xs) lo = m else hi = m }; return (lo + hi) / 2 }
                    val src = img; val dst = GrayImage(w, src.height)
                    for (y in 0 until src.height) for (x in 0 until w) dst[x, y] = src.sample(sx(x + 0.5) - 0.5, y + wy(x + 0.5), 235).roundToInt().coerceIn(0, 255)
                    img = dst
                    fun mv(b: IntRect): IntRect { val l = inv(b.left.toDouble()); val rr = inv(b.right.toDouble()); val dy = wy((l + rr) / 2)
                        return IntRect(l.roundToInt(), (b.top - dy).roundToInt(), rr.roundToInt(), (b.bottom - dy).roundToInt()) }
                    t = t.map(::mv); rd = rd.map { it?.let(::mv) }
                }
                3 -> {
                    img = img.copy(); val cut = line.left + line.width / 3
                    for (y in 0 until img.height) for (x in 0 until min(img.width, cut + rnd.nextInt(5))) img[x, y] = 228 + rnd.nextInt(10)
                    rd = rd.map { b -> b?.takeIf { it.left > cut } }
                }
            }
            for ((name, tally) in tallies) {
                val got = runCatching { methods[name]!!(r, img, rd, ci == 0) }.getOrElse { println("$name ${r.name}: $it"); null }
                val asIsOnly = name.startsWith("Current") || name.startsWith("Downloaded")
                if (asIsOnly && ci != 0) continue
                if (got == null) tally.none++
                tally.labels++
                val pitch = med(t.zipWithNext().map { (a, b) -> (b.centerX - a.centerX).toDouble() }.filter { it > 0 })
                var s = 0; var l = 0
                val g = CharArray(n) { i ->
                    val b = got?.getOrNull(i) ?: return@CharArray 'M'
                    val dx = abs(b.centerX - t[i].centerX).toDouble(); val dy = abs((b.top + b.bottom - t[i].top - t[i].bottom) / 2.0)
                    if (dx <= pitch / 4 && dy <= th / 4) { s++; l++; 'H' } else if (dx <= pitch / 2 && dy <= th / 2) { l++; 'h' } else 'O'
                }
                tally.digits += n; tally.strict += s; tally.loose += l
                // What it is all for: does the Digit Reader read the true digit from this box?
                if (reader != null && got != null) for (i in 0 until n) { val b = got.getOrNull(i)?.intersect(IntRect(0, 0, img.width, img.height)) ?: continue
                    if (b.width < 3 || b.height < 3) continue
                    val pr = reader.classify(img, b); var bk = 0; for (k in 1 until 10) if (pr[k] > pr[bk]) bk = k
                    if (bk == r.truth[i] - '0') tally.read++ }
                if (s == n) tally.allStrict++; if (l == n) tally.allLoose++
                if (l < n) tally.bad += "${r.name}:${String(g)}"
                if (l < n / 2 && got != null && System.getenv("DBG") != null) println("DBG $cond $name ${r.name}: true x ${t.first().centerX}..${t.last().centerX} y ${t.first().centerY} h ${th.toInt()} pitch %.1f | got x ${got.first()?.centerX}..${got.last()?.centerX} y ${got.first()?.centerY}..${got.last()?.centerY} h ${got.first()?.height} | reader ${rd.count { it != null }} boxes x ${rd.filterNotNull().minOfOrNull { it.centerX }}..${rd.filterNotNull().maxOfOrNull { it.centerX }} h ${rd.filterNotNull().map { it.height }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }} | img ${img.width}x${img.height}".format(pitch))
                if (dump != null && got != null && (ci == 0 && l < n || System.getenv("DUMPALL") != null && r.id.toInt() % 7 == 3 && ci in setOf(0, 2, 5))) dumpRow(dump, "c${ci}_$name", r, img, got)
            }
        }
        out.append("\n== $cond, $kind labels ==\n")
        out.append("%-38s %7s %8s %8s %10s %10s %6s %7s\n".format("method", "labels", "strict%", "loose%", "all strict", "all loose", "none", "read%"))
        for ((name, t) in tallies) if (t.labels > 0) out.append("%-38s %7d %8.1f %8.1f %10d %10d %6d %7.1f\n".format(name, t.labels, 100.0 * t.strict / max(1, t.digits), 100.0 * t.loose / max(1, t.digits), t.allStrict, t.allLoose, t.none, 100.0 * t.read / max(1, t.digits)))
        for ((name, t) in tallies) out.append("  misses $name: ${t.bad.take(40).joinToString(" ")}\n")
    }
    println(out)
    File(dir, "shootout.txt").writeText(out.toString())
}

private fun it(i: Int, t: List<IntRect>) = (t[i].centerX - t[i - 1].centerX).toDouble()

private fun dumpRow(dir: File, method: String, r: Row, img: GrayImage, got: List<IntRect?>) {
    val t = r.truthBoxes; val h = t.maxOf { it.height }
    val area = IntRect(max(0, t.minOf { it.left } - 4 * h), max(0, t.minOf { it.top } - 2 * h), min(img.width, t.maxOf { it.right } + 4 * h), min(img.height, t.maxOf { it.bottom } + 2 * h))
    val c = img.crop(area)
    val bi = java.awt.image.BufferedImage(c.width, c.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
    for (y in 0 until c.height) for (x in 0 until c.width) { val v = c[x, y]; bi.setRGB(x, y, (v shl 16) or (v shl 8) or v) }
    val g = bi.createGraphics()
    fun draw(b: IntRect, col: java.awt.Color) { g.color = col; g.drawRect(b.left - area.left, b.top - area.top, b.width, b.height) }
    t.forEach { draw(it, java.awt.Color(0, 170, 0)) }; got.filterNotNull().forEach { draw(it, java.awt.Color.RED) }
    g.dispose()
    ImageIO.write(bi, "png", File(dir, "${method.take(12).replace(' ', '_')}_${r.id}.png"))
}

package com.labelrescue.mltools

import com.labelrescue.core.fusion.DigitLocator
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.synth.Synth
import com.labelrescue.core.usps.TrackingFormat
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Real practice strips for the Digit Locator Model: the number lines of the owner's intact, non-exam labels
 * (Layout Tool cache: true box of every digit), each cut many times the way the app cuts its strip, with the
 * app's errors (height, offset, tilt, which digits the reader boxed) and added damage.
 *   java ... LocatorRealKt <cache dir> <out .lrd> [strips per label]
 * The strips are number-line-only pictures; the output stays out of the public repo unless reviewed.
 */
fun main(args: Array<String>) {
    val dir = File(args[0]); val per = args.getOrNull(2)?.toInt() ?: 40
    val W = LocatorData.W; val H = DigitLocator.H
    var labels = 0
    DatasetWriter(File(args[1]), mapOf("kind" to "locator", "h" to H, "w" to W, "c" to 1, "label" to listOf(W / DigitLocator.STRIDE, DigitLocator.CHANNELS))).use { out ->
        for (l in File(dir, "index.txt").readLines().filter { it.isNotBlank() }) {
            val p = l.split("|")
            // Intact labels, and (Dec 22) damaged ones whose every digit box was set by hand (training/layout_hand_truth.txt, method
            // "hand" in the Layout Tool cache): each hand-boxed label then teaches the Digit Locator. Never an exam package.
            val handFull = p[3] != "intact" && p.getOrNull(4) == "hand" && p[5].split(";").none { it == "-" }
            if ((p[3] != "intact" && !handFull) || ExamSplit.isExam(p[2]) || ExamSplit.isDamagedExam(p[2])) continue   // damaged-exam labels are test material
            val bi = ImageIO.read(File(dir, "${p[0]}.png")); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val img = GrayImage.fromArgb(bi.width, bi.height, px)
            val t = p[5].split(";").map { s -> s.split(",").map { it.toInt() }.let { IntRect(it[0], it[1], it[2], it[3]) } }
            val n = t.size
            val starts = HashSet<Int>().also { s -> var i = 0; for (g in TrackingFormat.groups(n)) { i += g; if (i < n) s += i } }
            val h = t.map { it.height }.sorted()[n / 2].toDouble()
            val rnd = Random(p[0].hashCode())
            labels++
            repeat(per) {
                // The digits the reader "boxed": a random run; the strip is cut along them.
                val i0 = rnd.nextInt(n - 3); val i1 = min(n - 1, i0 + 3 + rnd.nextInt(n))
                val off = (rnd.nextDouble() * 2 - 1) * 0.3 * h
                val dy1 = (rnd.nextDouble() * 2 - 1) * 0.02 * (t[i1].centerX - t[i0].centerX)
                val x0 = t[i0].centerX.toDouble(); val y0 = (t[i0].top + t[i0].bottom) / 2.0 + off
                val x1 = t[i1].centerX.toDouble(); val y1 = (t[i1].top + t[i1].bottom) / 2.0 + off + dy1
                val st = DigitLocator.strip(img, x0, y0, x1, y1, h * (0.75 + rnd.nextDouble() * 0.6), 2.0 + rnd.nextDouble() * 9) ?: return@repeat
                // A 704-wide window of it (or the strip padded with paper).
                val sw = st.img.width; val shift = if (sw > W) rnd.nextInt(sw - W + 1) else 0
                var s = GrayImage.filled(W, H, 235)
                for (v in 0 until H) for (u in 0 until min(W, sw)) s[u, v] = st.img[u + shift, v]
                val len = hypot(st.ux, st.uy)
                val boxes = t.map { b ->
                    fun uOf(x: Double, y: Double) = ((x - st.ox) * st.ux + (y - st.oy) * st.uy) / (st.k * len) - shift
                    fun vOf(x: Double, y: Double) = H / 2.0 + (-(x - st.ox) * st.uy + (y - st.oy) * st.ux) / (st.k * len)
                    val cy = (b.top + b.bottom) / 2.0; val cx = (b.left + b.right) / 2.0
                    doubleArrayOf(uOf(b.left.toDouble(), cy), vOf(cx, b.top.toDouble()), uOf(b.right.toDouble(), cy), vOf(cx, b.bottom.toDouble()))
                }
                val keep = boxes.indices.filter { (boxes[it][0] + boxes[it][2]) / 2 in 0.0..W.toDouble() }
                val map = keep.withIndex().associate { (k, i) -> i to k }
                val gs = starts.filter { it in map && (it - 1) in map }.map { map[it]!! }.toSet()
                // Damage (two strips in five stay as photographed).
                if (rnd.nextInt(5) >= 2) {
                    if (rnd.nextInt(2) == 0) repeat(1 + rnd.nextInt(6)) { val lw = 1 + rnd.nextInt(3); val xx = rnd.nextInt(W - lw); for (x in xx until xx + lw) for (y in 0 until H) s[x, y] = max(s[x, y], 225 + rnd.nextInt(10)) }
                    s = Damage.heavy(s, IntRect(0, H / 5, W, 4 * H / 5), rnd, rnd.nextInt(3))
                    if (rnd.nextInt(3) == 0) s = Synth.fade(s, rnd.nextDouble() * 0.5)
                    s = Synth.noise(s, 1.0 + rnd.nextDouble() * 6, rnd)
                    s = DigitLocator.normalized(s)
                }
                out.add(s.data.copyOf(), DigitLocator.targets(W, keep.map { boxes[it] }, gs))
            }
        }
        println("locator real strips: ${out.count} from $labels labels")
    }
}

package com.labelrescue.mlkitlab

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.oned.Code128Writer
import com.labelrescue.core.barcode.ReaderShape
import com.labelrescue.core.image.GrayImage
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Random
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * ML Kit Shape Lab: which picture shapes Google's barcode reader takes, and which end it.
 * Every picture is read in the probe process; a row per picture goes to logcat (tag MLKITLAB):
 *   ROW|group|kind|width|height|result|ms|note      result = READ (right number) / OTHER (another text) / NONE / DIED / HUNG / ERROR
 * LAB_PLAN (instrumentation argument) picks the plan: "map" (default) or a later one.
 */
@RunWith(AndroidJUnit4::class)
class ShapeLabTest {
    private val ctx: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val args: Bundle get() = InstrumentationRegistry.getArguments()
    private val replies = LinkedBlockingQueue<Bundle>()
    private val events = LinkedBlockingQueue<String>()
    private val thread = HandlerThread("lab-replies").apply { start() }
    private val inbox by lazy { Messenger(Handler(thread.looper) { m: Message -> replies.add(Bundle(m.data)); true }) }
    @Volatile private var out: Messenger? = null
    private var conn: ServiceConnection? = null

    private fun bind(): Boolean {
        unbind()
        events.clear()
        val c = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName?, b: IBinder?) { out = Messenger(b); events.add("up") }
            override fun onServiceDisconnected(n: ComponentName?) { out = null; events.add("down") }
            override fun onBindingDied(n: ComponentName?) { out = null; events.add("down") }
        }
        conn = c
        ctx.bindService(Intent(ctx, ProbeService::class.java), c, Context.BIND_AUTO_CREATE)
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 20_000) { if (events.poll(500, TimeUnit.MILLISECONDS) == "up") return true }
        return false
    }

    private fun unbind() { conn?.let { runCatching { ctx.unbindService(it) } }; conn = null; out = null }

    private fun killProbe() {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.runningAppProcesses?.filter { it.processName.endsWith(":probe") }?.forEach { android.os.Process.killProcess(it.pid) }
    }

    private var nextId = 1
    private val file by lazy { File(ctx.cacheDir, "probe.gray") }

    /** READ / OTHER / NONE / DIED / HUNG / ERROR, milliseconds, note. */
    private fun read(img: GrayImage, truth: String): Triple<String, Long, String> {
        if (out == null && !bind()) return Triple("ERROR", 0, "probe did not start")
        file.writeBytes(img.data)
        replies.clear(); events.clear()
        val id = nextId++
        val m = Message.obtain().apply { data = Bundle().apply { putInt("id", id); putInt("w", img.width); putInt("h", img.height); putString("path", file.path) }; replyTo = inbox }
        try { out!!.send(m) } catch (e: Throwable) { out = null; return Triple("DIED", 0, "send failed") }
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 120_000) {
            val r = replies.poll(100, TimeUnit.MILLISECONDS)
            if (r != null && r.getInt("id") == id) {
                r.getString("error")?.let { return Triple("ERROR", 0, it) }
                val text = r.getString("text") ?: ""
                val digits = text.filter { it.isDigit() }
                val res = if (r.getInt("n") == 0) "NONE" else if (truth.isNotEmpty() && digits.contains(truth)) "READ" else "OTHER"
                return Triple(res, r.getLong("ms"), if (res == "OTHER") text.take(40) else "")
            }
            if (events.poll() == "down") { Thread.sleep(300); bind(); return Triple("DIED", System.currentTimeMillis() - t0, "") }
        }
        killProbe(); Thread.sleep(500); bind()
        return Triple("HUNG", 120_000, "")
    }

    // ---- pictures ----
    private val PAPER = 215; private val INK = 40
    private val NUMBER = "92612909815790581391384091"
    private val bars: BooleanArray by lazy { Code128Writer().encode("\u00f142005641\u00f1$NUMBER") }

    private fun clean(w: Int, h: Int, seed: Long = 1): GrayImage {
        val quiet = 10; val total = bars.size + 2 * quiet
        val row = ByteArray(w) { x -> val m = (x.toLong() * total / w).toInt() - quiet; (if (m in bars.indices && bars[m]) INK else PAPER).toByte() }
        val rnd = Random(seed); val d = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) d[y * w + x] = ((row[x].toInt() and 0xFF) + rnd.nextInt(13) - 6).coerceIn(0, 255).toByte()
        return GrayImage(w, h, d)
    }

    /** A wiped band in the middle, a smear across, speckles: no reader can decode it, so every repair path of the reader runs. */
    private fun damaged(w: Int, h: Int): GrayImage {
        val g = clean(w, h, 2); val d = g.data; val rnd = Random(3)
        for (y in 0 until h) for (x in (w * 0.44).toInt() until (w * 0.56).toInt()) d[y * w + x] = (PAPER + rnd.nextInt(9) - 4).toByte()
        for (y in 0 until h) { val x0 = (w * 0.70 + (y - h / 2) * 0.6).toInt(); for (x in max(0, x0) until min(w, x0 + max(6, w / 60))) d[y * w + x] = (120 + rnd.nextInt(40)).toByte() }
        repeat(w * h / 400) { d[rnd.nextInt(w * h)] = rnd.nextInt(256).toByte() }
        return g
    }

    /** The right 40% printed faint and the whole strip blurred sideways. */
    private fun faded(w: Int, h: Int): GrayImage {
        val g = clean(w, h, 4); val d = g.data
        for (y in 0 until h) for (x in (w * 0.6).toInt() until w) { val v = d[y * w + x].toInt() and 0xFF; d[y * w + x] = (PAPER - (PAPER - v) * 0.22).toInt().toByte() }
        val o = d.copyOf(); val r = max(1, w / 1200)
        for (y in 0 until h) for (x in r until w - r) { var s = 0; for (k in -r..r) s += o[y * w + x + k].toInt() and 0xFF; d[y * w + x] = (s / (2 * r + 1)).toByte() }
        return g
    }

    private fun blank(w: Int, h: Int): GrayImage { val rnd = Random(5); return GrayImage(w, h, ByteArray(w * h) { (PAPER + rnd.nextInt(13) - 6).toByte() }) }

    private val realStrip: GrayImage by lazy {
        val b = InstrumentationRegistry.getInstrumentation().context.assets.open("strip_4954x60.png").use { BitmapFactory.decodeStream(it) }
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        GrayImage(b.width, b.height, ByteArray(px.size) { (px[it] and 0xFF).toByte() })
    }
    private val REAL_TRUTH = "9334620622400000193574"

    private fun resize(s: GrayImage, w: Int, h: Int): GrayImage {
        if (w == s.width && h == s.height) return s
        val d = ByteArray(w * h)
        for (y in 0 until h) {
            val fy = (y + 0.5) * s.height / h - 0.5; val y0 = fy.toInt().coerceIn(0, s.height - 1); val y1 = min(s.height - 1, y0 + 1); val ty = (fy - y0).coerceIn(0.0, 1.0)
            for (x in 0 until w) {
                val fx = (x + 0.5) * s.width / w - 0.5; val x0 = fx.toInt().coerceIn(0, s.width - 1); val x1 = min(s.width - 1, x0 + 1); val tx = (fx - x0).coerceIn(0.0, 1.0)
                fun p(xx: Int, yy: Int) = (s.data[yy * s.width + xx].toInt() and 0xFF).toDouble()
                d[y * w + x] = ((p(x0, y0) * (1 - tx) + p(x1, y0) * tx) * (1 - ty) + (p(x0, y1) * (1 - tx) + p(x1, y1) * tx) * ty).toInt().toByte()
            }
        }
        return GrayImage(w, h, d)
    }

    private fun pad(s: GrayImage, h: Int): GrayImage {
        if (h <= s.height) return s
        val d = ByteArray(s.width * h) { PAPER.toByte() }; val top = (h - s.height) / 2
        for (y in 0 until s.height) System.arraycopy(s.data, y * s.width, d, (top + y) * s.width, s.width)
        return GrayImage(s.width, h, d)
    }

    private fun turn(s: GrayImage): GrayImage {
        val d = ByteArray(s.width * s.height)
        for (y in 0 until s.height) for (x in 0 until s.width) d[x * s.height + (s.height - 1 - y)] = s.data[y * s.width + x]
        return GrayImage(s.height, s.width, d)
    }

    private fun make(kind: String, w: Int, h: Int): Pair<GrayImage, String> = when (kind) {
        "clean" -> clean(w, h) to NUMBER
        "damaged" -> damaged(w, h) to NUMBER
        "faded" -> faded(w, h) to NUMBER
        "blank" -> blank(w, h) to ""
        else -> resize(realStrip, w, h) to REAL_TRUTH
    }

    private var rows = 0; private var died = 0
    private fun row(group: String, kind: String, img: GrayImage, truth: String, note: String = "") {
        val (res, ms, n) = read(img, truth)
        rows++; if (res == "DIED") died++
        Log.i("MLKITLAB", "ROW|$group|$kind|${img.width}|${img.height}|$res|$ms|${listOf(note, n).filter { it.isNotEmpty() }.joinToString(" ")}")
    }

    @Test fun lab() {
        val plan = args.getString("LAB_PLAN") ?: "map"
        Log.i("MLKITLAB", "START|$plan|${android.os.Build.SUPPORTED_ABIS.joinToString(",")}|sdk ${android.os.Build.VERSION.SDK_INT}")
        check(bind()) { "probe did not start" }
        row("warm", "clean", clean(1200, 200), NUMBER)
        when (plan) {
            "map" -> map()
            "fix" -> fix()
            "verify" -> verify()
            else -> error("unknown LAB_PLAN $plan")
        }
        Log.i("MLKITLAB", "END|$plan|rows $rows|died $died")
        unbind()
    }

    private val WIDTHS = intArrayOf(1200, 2000, 2436, 2600, 2800, 3000, 3200, 3400, 3600, 3750, 3970, 4096, 4500, 4954, 6000, 8000)

    /** The map: does the emulator's reader die like the phone's, and where is the line. */
    private fun map() {
        // 1. The very strip that ended the phone's reader, three times.
        repeat(3) { row("real-asis", "real", realStrip, REAL_TRUTH, "try ${it + 1}") }
        // 2. Every kind stretched to every shape.
        for (kind in listOf("real", "damaged", "faded", "clean", "blank")) for (h in intArrayOf(30, 60, 90, 120, 200, 400, 1000)) for (w in WIDTHS)
            make(kind, w, h).let { (img, t) -> row("stretch", kind, img, t) }
        // 3. A 60-high strip with paper above and below.
        for (kind in listOf("real", "damaged")) for (h in intArrayOf(120, 200, 310, 400, 620, 1000)) for (w in WIDTHS)
            make(kind, w, 60).let { (img, t) -> row("padded", kind, pad(img, h), t, "strip 60 high") }
        // 4. Turned upright (bars lying).
        for (kind in listOf("real", "damaged")) for (w in intArrayOf(2436, 3000, 3750, 4954))
            make(kind, w, 60).let { (img, t) -> row("turned", kind, turn(img), t) }
        // 5. What the Reader Shape Guard of build 626 hands over, beside squeeze-only and pad-only.
        for (kind in listOf("real", "damaged")) for (w in intArrayOf(2436, 3000, 3750, 3970, 4786, 4954, 6000, 8000)) {
            val (img, t) = make(kind, w, 60)
            row("guard", kind, ReaderShape.fit(img)?.image ?: img, t, "from ${w}x60")
            row("squeeze-only", kind, resize(img, min(w, 2400), 60), t, "from ${w}x60")
            row("pad-only", kind, pad(img, (w + 7) / 8), t, "from ${w}x60")
        }
    }

    /** Worn print: grainy and a little blurred, still decodable. */
    private fun worn(w: Int, h: Int): GrayImage {
        val g = clean(w, h, 6); val d = g.data; val rnd = Random(7)
        val o = d.copyOf()
        for (y in 0 until h) for (x in 1 until w - 1) { val v = ((o[y * w + x - 1].toInt() and 0xFF) + 2 * (o[y * w + x].toInt() and 0xFF) + (o[y * w + x + 1].toInt() and 0xFF)) / 4; d[y * w + x] = (v + rnd.nextInt(51) - 25).coerceIn(0, 255).toByte() }
        return g
    }

    /** Grey print on grey paper. */
    private fun pale(w: Int, h: Int): GrayImage {
        val g = clean(w, h, 8); val d = g.data
        for (i in d.indices) { val v = d[i].toInt() and 0xFF; d[i] = (120 + (v - INK) * 70 / (PAPER - INK)).coerceIn(0, 255).toByte() }
        return g
    }

    private fun src(kind: String, w: Int, h: Int): Pair<GrayImage, String> = when (kind) {
        "worn" -> worn(w, h) to NUMBER
        "pale" -> pale(w, h) to NUMBER
        else -> make(kind, w, h)
    }

    /**
     * Second plan, after the map showed the reader ends on any picture wider than about 42 times its height, whatever is
     * on it, and reads no barcode on a low strip even when it survives:
     * (1) where exactly the line is, at every size, lying and upright; (2) odd and extreme sizes;
     * (3) which hand-over of a 60-high straightened strip lets the reader READ it.
     */
    private fun fix() {
        // 1. The line, lying.
        for (kind in listOf("blank", "clean")) for (h in intArrayOf(32, 40, 48, 60, 64, 100, 150, 200, 300)) for (r in intArrayOf(30, 36, 38, 40, 41, 42, 43, 44, 46, 50, 64))
            src(kind, h * r, h).let { (img, t) -> row("line-$r", kind, img, t) }
        // 1b. The line, upright.
        for (kind in listOf("blank", "clean")) for (h in intArrayOf(32, 60, 90, 120, 200)) for (r in intArrayOf(30, 40, 43, 50, 64, 100))
            src(kind, h * r, h).let { (img, t) -> row("upright-$r", kind, turn(img), t) }
        // 2. Odd and extreme sizes.
        for ((w, h) in listOf(32 to 32, 33 to 33, 32 to 1300, 1300 to 32, 1344 to 32, 1400 to 32, 4001 to 101, 3999 to 99, 10000 to 400, 12000 to 300, 12000 to 280, 16000 to 400, 6000 to 4000, 640 to 16, 31 to 31, 2 to 2))
            for (kind in listOf("blank", "clean")) src(kind, w, h).let { (img, t) -> row("extreme", kind, img, t) }
        // 3. Hand-overs of a 60-high strip.
        for (kind in listOf("clean", "worn", "pale", "faded", "real", "damaged")) for (w in WIDTHS) {
            val (img, t) = src(kind, w, 60)
            if (w <= 60 * 38) row("h-asis", kind, img, t, "from ${w}x60")
            row("h-guard626", kind, ReaderShape.fit(img)?.image ?: img, t, "from ${w}x60")
            row("h-pad8", kind, pad(img, w / 8), t, "from ${w}x60")
            row("h-pad4", kind, pad(img, w / 4), t, "from ${w}x60")
            row("h-tall16", kind, resize(img, w, max(60, w / 16)), t, "from ${w}x60")
            row("h-tall8", kind, resize(img, w, max(60, w / 8)), t, "from ${w}x60")
            row("h-tall4", kind, resize(img, w, max(60, w / 4)), t, "from ${w}x60")
            row("h-tall2", kind, resize(img, w, max(60, w / 2)), t, "from ${w}x60")
            val cw = min(w, 2400)
            row("h-cap2400-tall4", kind, resize(img, cw, max(60, cw / 4)), t, "from ${w}x60")
            val c2 = min(w, 1600)
            row("h-cap1600-tall4", kind, resize(img, c2, max(60, c2 / 4)), t, "from ${w}x60")
            row("h-tall4-pad", kind, pad(resize(img, w, max(60, w / 4)), max(60, w / 4) + max(60, w / 4) / 2), t, "from ${w}x60")
        }
    }

    /**
     * Third plan: the Reader Shape Guard as shipped, on every shape that ended the reader, on shapes at random, and on
     * every readable strip. Wanted: no DIED, no ERROR, and the readable strips READ.
     */
    private fun verify() {
        fun guarded(group: String, kind: String, img: GrayImage, t: String) {
            val f = ReaderShape.fit(img)?.image ?: img
            row(group, kind, f, t, "from ${img.width}x${img.height}")
        }
        // Every shape of the first two plans that ended the reader or was refused.
        for (kind in listOf("blank", "real")) for (h in intArrayOf(2, 16, 30, 32, 40, 48, 60, 64, 90, 100, 120, 150, 200, 300)) for (r in intArrayOf(8, 9, 20, 42, 43, 44, 50, 64, 130))
            if (h * r <= 16000) src(kind, h * r, h).let { (img, t) -> guarded("was-fatal", kind, img, t); guarded("was-fatal-upright", kind, turn(img), t) }
        // Shapes at random.
        val rnd = Random(11)
        repeat(300) { val w = 2 + rnd.nextInt(9000); val h = 2 + rnd.nextInt(if (it % 3 == 0) 2000 else 150); val kind = if (it % 2 == 0) "blank" else "clean"
            src(kind, w, h).let { (img, t) -> guarded("random", kind, img, t) } }
        // Readable strips of every height the Bar Straightener and the barcode crops give.
        for (kind in listOf("clean", "worn", "pale", "faded")) for (h in intArrayOf(40, 60, 90, 120, 185)) for (w in WIDTHS)
            src(kind, w, h).let { (img, t) -> guarded("strip-$h", kind, img, t); if (w <= 38 * h) row("strip-$h-unguarded", kind, img, t) }
        // The strip that ended the phone's reader, as the guard hands it over, ten times.
        repeat(10) { guarded("real-guarded", "real", realStrip, REAL_TRUTH) }
    }
}

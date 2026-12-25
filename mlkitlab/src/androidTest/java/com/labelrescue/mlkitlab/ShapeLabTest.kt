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

    /** Filled in after the map is read: the candidate hand-over rules, each on every shape that died. */
    private fun fix() {
        for (kind in listOf("real", "damaged", "faded", "clean")) for (w in WIDTHS) {
            val (img, t) = make(kind, w, 60)
            row("guard", kind, ReaderShape.fit(img)?.image ?: img, t, "from ${w}x60")
        }
    }
}

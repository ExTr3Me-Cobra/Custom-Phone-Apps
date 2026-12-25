package com.labelrescue.app.pipeline

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import com.labelrescue.app.data.CrashLog
import com.labelrescue.core.barcode.BarcodeKind
import com.labelrescue.core.barcode.BarcodeRead
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * ML Kit's barcode reader in a process of its own (Dec 24; like the text reader's helpers, [OcrServiceBase]). Its native
 * library (libbarhopper) stopped the whole app several times (Dec 18, 19, build 576): here only the helper dies, that one
 * read comes back empty, the ZXing readers and the rest of the scan carry on, and Android starts the helper again.
 * Same protocol as the text helpers: the image travels as a file of gray bytes, the reads come back as JSON.
 */
class BarcodeService : Service() {
    private lateinit var worker: HandlerThread
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        // ML Kit sets itself up only in the app's main process (its start-up provider does not run here): do it by hand,
        // or every read in this process would fail (review, Dec 24).
        runCatching { com.google.mlkit.common.MlKit.initialize(applicationContext) }
        worker = HandlerThread("barcode-helper").apply { start() }
        messenger = Messenger(object : Handler(worker.looper) {
            override fun handleMessage(msg: Message) {
                val reply = msg.replyTo ?: return
                val data = msg.data
                val out = Message.obtain(null, BarcodeProcess.MSG_RESULT, msg.arg1, 0)
                val r = runCatching {
                    val img = GrayImage(data.getInt(BarcodeProcess.KEY_W), data.getInt(BarcodeProcess.KEY_H), File(data.getString(BarcodeProcess.KEY_PATH)!!).readBytes())
                    BarcodeProcess.toJson(MlKitBarcode.readHere(img))
                }
                // A read that could not run at all (ML Kit not set up, image file gone) is told apart from "nothing found":
                // the app notes it (the next export shows it) and rests this reader.
                out.data = Bundle().apply {
                    r.onSuccess { putString(BarcodeProcess.KEY_JSON, it) }
                    r.onFailure { putString(BarcodeProcess.KEY_ERR, (it.javaClass.simpleName + ": " + it.message).take(200)) }
                }
                runCatching { reply.send(out) }
            }
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder
    override fun onDestroy() { worker.quitSafely(); super.onDestroy() }
}

/** The app's side of [BarcodeService]: one helper, one read at a time. */
class BarcodeProcess private constructor(private val ctx: Context) : ServiceConnection {
    @Volatile private var messenger: Messenger? = null
    @Volatile private var bound = false
    @Volatile private var pending: CountDownLatch? = null
    @Volatile private var connected = CountDownLatch(1)
    private val reply = AtomicReference<String?>(null)
    private val error = AtomicReference<String?>(null)
    /** The helper died while reading: when, and how often lately. The image that did it is never read inside the app. */
    @Volatile private var diedAt = 0L
    @Volatile private var deaths = 0
    /** Three deaths within five minutes: the reader rests (reads come back empty, the ZXing readers stay on) until this time. */
    @Volatile private var deadUntil = 0L
    @Volatile private var answered = false
    private val seq = java.util.concurrent.atomic.AtomicInteger()
    private val replies = HandlerThread("barcode-replies").apply { start() }
    private val replyMessenger = Messenger(object : Handler(replies.looper) {
        override fun handleMessage(msg: Message) {
            if (msg.arg1 != seq.get()) return          // a late answer to a read that was given up
            error.set(msg.data?.getString(KEY_ERR))
            reply.set(msg.data?.getString(KEY_JSON)); pending?.countDown()
        }
    })

    private val bindLock = Any()
    /** After the helper could not be reached: no new try (and no waiting) until this time; this reader gives nothing meanwhile. */
    @Volatile private var restUntil = 0L

    @Volatile private var boundAt = 0L

    /** Own lock, never the read's: the main thread calls this at start / on resume and must not wait behind a read.
     *  A bind that has not connected for 3 s (Android holds back the restart of a helper that died) is made afresh:
     *  an explicit bind starts the process whatever the restart delay. */
    fun warmUp() = synchronized(bindLock) {
        if (bound && messenger == null && System.currentTimeMillis() - boundAt > 3_000) { runCatching { ctx.unbindService(this) }; bound = false }
        if (bound) return@synchronized
        connected = CountDownLatch(1); boundAt = System.currentTimeMillis()
        bound = runCatching { ctx.bindService(Intent(ctx, BarcodeService::class.java), this, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
    }

    private fun rebind() { synchronized(bindLock) { if (bound) runCatching { ctx.unbindService(this) }; bound = false; messenger = null }; warmUp() }

    /** This reader gives nothing for [restMs] (the ZXing readers stay on), the helper is bound afresh, one note. A scan's image is never read inside the app instead. */
    private fun unreachable(why: String, restMs: Long = 10_000): List<BarcodeRead> {
        restUntil = System.currentTimeMillis() + restMs
        CrashLog.note("ML Kit barcode helper $why; that reader gives nothing for ${restMs / 1000} s (the ZXing readers stay on; never read inside the app), helper bound afresh")
        rebind()
        return emptyList()
    }

    override fun onBindingDied(name: ComponentName?) { synchronized(bindLock) { if (bound) runCatching { ctx.unbindService(this) }; bound = false; messenger = null } }

    override fun onServiceConnected(name: ComponentName?, service: IBinder?) { messenger = service?.let { Messenger(it) }; connected.countDown() }

    override fun onServiceDisconnected(name: ComponentName?) {
        // The helper process died. Only a death mid-read is a crash (Android may also stop an idle helper).
        connected = CountDownLatch(1); messenger = null       // the new latch first: a reader must never find "no helper" with the old, open latch
        pending?.let {
            val now = System.currentTimeMillis()
            deaths = if (now - diedAt < 5 * 60_000L) deaths + 1 else 1
            diedAt = now
            if (deaths >= 3) deadUntil = now + 30 * 60_000L
            reply.set(null); it.countDown()
            CrashLog.note("ML Kit barcode helper died while reading (${deaths}x); that read is empty, the scan goes on" + if (deaths >= 3) "; that reader rests for 30 minutes (the ZXing readers stay on)" else " (helper restarts)")
        }
    }

    /**
     * The reads. An empty list = read and nothing found, the helper died on it, or the helper could not be reached or could
     * not read: a scan's image is never read inside the app instead (Dec 25: that fallback let the strip that had just ended
     * the helper twice end the app).
     */
    @Synchronized fun decode(img: GrayImage): List<BarcodeRead> {
        val now = System.currentTimeMillis()
        if (now < deadUntil || now < restUntil) return emptyList()
        warmUp()
        if (!bound) return unreachable("not reachable (bind refused)")
        val justDied = now - diedAt < 2 * 60_000L
        // Right after a death the helper is still coming back: a short wait, then this read is empty and the bind is made afresh.
        if (messenger == null && !connected.await(if (justDied) 1_500 else 5_000, TimeUnit.MILLISECONDS))
            return unreachable(if (justDied) "not back yet after it died" else "not reachable (no connection in 5 s)", if (justDied) 5_000 else 10_000)
        val m = messenger ?: return unreachable("not reachable (no connection)")
        val f = File(ctx.cacheDir, "barcode_helper.gray")
        if (runCatching { f.writeBytes(img.data) }.isFailure) {
            restUntil = System.currentTimeMillis() + 10 * 60_000L
            CrashLog.note("ML Kit barcode helper: the image file could not be written; that reader gives nothing for ten minutes (the ZXing readers stay on)")
            return emptyList()
        }
        val done = CountDownLatch(1)
        val id = seq.incrementAndGet()             // first: from here on a late answer to the read before is turned away
        reply.set(null); error.set(null); pending = done
        val msg = Message.obtain(null, MSG_READ, id, 0).apply {
            replyTo = replyMessenger
            data = Bundle().apply { putString(KEY_PATH, f.path); putInt(KEY_W, img.width); putInt(KEY_H, img.height) }
        }
        try {
            if (runCatching { m.send(msg) }.isFailure) return unreachable("not reachable (send failed)")
            // Waits through interrupts, like the text helpers: the helper finishes its read either way.
            var interrupted = false
            val end = System.currentTimeMillis() + 20_000
            while (true) {
                try { if (done.await(maxOf(1, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS) || System.currentTimeMillis() >= end) break } catch (e: InterruptedException) { interrupted = true }
            }
            if (interrupted) Thread.currentThread().interrupt()
            error.get()?.let { e ->
                restUntil = System.currentTimeMillis() + 10 * 60_000L
                CrashLog.note("ML Kit barcode helper could not read ($e); that reader gives nothing for ten minutes (the ZXing readers stay on)")
                return emptyList()
            }
            // No answer and no death in 20 s: the helper hangs. Not waited for again and again.
            if (reply.get() == null && done.count > 0L) return unreachable("gave no answer in 20 s", 60_000)
            if (reply.get() != null && !answered) { answered = true; CrashLog.note("ML Kit barcode helper answered its first read (own process works)") }
            return fromJson(reply.get() ?: "")
        } finally { pending = null }
    }

    companion object {
        const val MSG_READ = 1
        const val MSG_RESULT = 2
        const val KEY_PATH = "path"; const val KEY_W = "w"; const val KEY_H = "h"; const val KEY_JSON = "json"; const val KEY_ERR = "err"
        @Volatile private var instance: BarcodeProcess? = null
        fun get(ctx: Context): BarcodeProcess = instance ?: synchronized(this) { instance ?: BarcodeProcess(ctx.applicationContext).also { instance = it } }
        /** Set once the app has started (MainActivity); null only before that. */
        fun orNull(): BarcodeProcess? = instance

        fun toJson(reads: List<BarcodeRead>): String = JSONArray().apply {
            for (r in reads) put(JSONObject().apply {
                put("k", r.kind.name); put("t", r.text); put("s", r.decoder)
                put("b", r.box?.let { JSONArray(listOf(it.left, it.top, it.right, it.bottom)) } ?: JSONObject.NULL)
            })
        }.toString()

        fun fromJson(s: String): List<BarcodeRead> {
            if (s.isEmpty()) return emptyList()
            val a = JSONArray(s)
            return (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                BarcodeRead(BarcodeKind.valueOf(o.getString("k")), o.getString("t"), o.getString("s"),
                    o.optJSONArray("b")?.let { IntRect(it.getInt(0), it.getInt(1), it.getInt(2), it.getInt(3)) })
            }
        }
    }
}

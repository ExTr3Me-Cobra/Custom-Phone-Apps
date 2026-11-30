package com.labelrescue.app.pipeline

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
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ocr.OcrPage
import com.labelrescue.core.ocr.TextRecognizer
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The scan's text recognition, spread over helper processes ([OcrServiceBase]) so several
 * images are read at once without ever sharing one ML Kit pipeline (which crashed the app).
 *
 * Starts with 6 helpers. If a helper dies while reading (a crash in ML Kit's native code), that
 * read comes back empty, the scan goes on, and the pool steps down to 4, then 2, then 1 helpers.
 * The level is remembered until the app is updated.
 */
class OcrProcessPool private constructor(private val ctx: Context) : TextRecognizer {

    private inner class Helper(val index: Int) : ServiceConnection {
        @Volatile var messenger: Messenger? = null
        @Volatile var bound = false
        @Volatile var pending: CountDownLatch? = null
        val reply = AtomicReference<String?>(null)
        private val ready = CountDownLatch(1)
        private var connected = CountDownLatch(1)

        fun bind() {
            if (bound) return
            connected = CountDownLatch(1)
            bound = ctx.bindService(Intent(ctx, SERVICES[index]), this, Context.BIND_AUTO_CREATE)
        }

        fun unbind() { if (bound) runCatching { ctx.unbindService(this) }; bound = false; messenger = null }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            messenger = service?.let { Messenger(it) }
            connected.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // The helper process died: whatever it was reading is lost.
            // Only a death mid-read counts as a crash (Android may also stop an idle helper).
            messenger = null
            pending?.let { reply.set(null); it.countDown(); crashed(index) }
        }

        fun await(ms: Long) = connected.await(ms, TimeUnit.MILLISECONDS)
    }

    private val helpers = List(SERVICES.size) { Helper(it) }
    private val idle = ArrayBlockingQueue<Helper>(SERVICES.size)
    private val active = HashSet<Helper>()
    private val prefs = ctx.getSharedPreferences("ocr_pool", Context.MODE_PRIVATE)
    private val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    @Volatile var level: Int = startLevel(); private set
    private val replies = HandlerThread("ocr-replies").apply { start() }
    private val replyMessenger = Messenger(object : Handler(replies.looper) {
        override fun handleMessage(msg: Message) {
            val h = helpers.getOrNull(msg.arg1) ?: return
            h.reply.set(msg.data?.getString(OcrServiceBase.KEY_JSON))
            h.pending?.countDown()
        }
    })

    private fun startLevel(): Int {
        if (prefs.getString("version", "") != version) prefs.edit().putString("version", version).putInt("level", LEVELS.first()).apply()
        return prefs.getInt("level", LEVELS.first())
    }

    /** Binds the helpers for the current level (they start their processes in the background). */
    @Synchronized fun warmUp() {
        for (h in helpers) {
            if (h.index < level) {
                h.bind()
                // Queued once when it joins; after that it returns itself when a read ends.
                if (active.add(h)) idle.offer(h)
            } else if (active.remove(h)) { idle.remove(h); h.unbind() }
        }
    }

    @Synchronized private fun crashed(index: Int) {
        val next = LEVELS.firstOrNull { it < level } ?: 1
        CrashLog.note("OCR helper ${index + 1} died while reading; helpers $level -> ${minOf(level, next)}")
        if (next < level) { level = next; prefs.edit().putInt("level", level).apply() }
        // Restart it (Android restarts bound services itself; this covers an unbind) if still in use.
        warmUp()
    }

    override fun recognize(img: GrayImage): OcrPage {
        warmUp()
        val h = idle.poll(60, TimeUnit.SECONDS) ?: return OcrPage(emptyList())
        try {
            if (h.messenger == null && !h.await(10_000)) return OcrPage(emptyList())
            val m = h.messenger ?: return OcrPage(emptyList())
            // The image travels as a file (Binder transactions are limited to about 1 MB).
            val f = File(ctx.cacheDir, "ocr_${h.index}.gray")
            f.writeBytes(img.data)
            val done = CountDownLatch(1)
            h.reply.set(null); h.pending = done
            val msg = Message.obtain(null, OcrServiceBase.MSG_READ, h.index, 0).apply {
                replyTo = replyMessenger
                data = Bundle().apply { putString(OcrServiceBase.KEY_PATH, f.path); putInt(OcrServiceBase.KEY_W, img.width); putInt(OcrServiceBase.KEY_H, img.height) }
            }
            if (runCatching { m.send(msg) }.isFailure) return OcrPage(emptyList())
            // Waits through interrupts: the helper finishes its read either way.
            var interrupted = false
            val end = System.currentTimeMillis() + 30_000
            while (true) {
                try { if (done.await(maxOf(1, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS) || System.currentTimeMillis() >= end) break } catch (e: InterruptedException) { interrupted = true }
            }
            if (interrupted) Thread.currentThread().interrupt()
            h.pending = null
            return OcrServiceBase.fromJson(h.reply.get() ?: "")
        } finally {
            h.pending = null
            synchronized(this) { if (h in active) idle.offer(h) }
        }
    }

    companion object {
        /** Helpers at once: start high, step down after each crash. */
        val LEVELS = intArrayOf(6, 4, 2, 1)
        private val SERVICES = listOf(OcrService1::class.java, OcrService2::class.java, OcrService3::class.java, OcrService4::class.java, OcrService5::class.java, OcrService6::class.java)
        @Volatile private var instance: OcrProcessPool? = null
        fun get(ctx: Context): OcrProcessPool = instance ?: synchronized(this) { instance ?: OcrProcessPool(ctx.applicationContext).also { instance = it } }
    }
}

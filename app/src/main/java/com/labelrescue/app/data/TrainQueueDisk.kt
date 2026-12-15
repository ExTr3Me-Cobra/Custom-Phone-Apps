package com.labelrescue.app.data

import android.content.Context
import com.labelrescue.core.image.GrayImage
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

/**
 * Developer Mode (owner, Dec 15): each scan waiting for (or running) its background Training Pass is also kept in
 * private storage, so a pass lost when Android closes the app runs at the next start. It covers its tracks: a scan's
 * folder is deleted when its pass ends or the scan is discarded, leftovers that can't run are deleted at the next start
 * (and noted in crash_logs/training_passes.txt, which the export sends), and a successful export clears the folder.
 *
 * Folder per scan: train_queue/<scan id>/ with frames.bin and meta.properties (written last: no meta = the save
 * didn't finish). Every write holds this object's lock, and meta is built inside it, so the newest fields always win.
 */
object TrainQueueDisk {
    private fun root(ctx: Context) = File(ctx.filesDir, "train_queue")
    private fun dir(ctx: Context, id: String) = File(root(ctx), id.filter { it.isLetterOrDigit() || it == '-' || it == '_' })

    /** Saves a queued scan; [meta] runs inside the lock (null: the scan was discarded meanwhile, nothing is saved). */
    @Synchronized
    fun save(ctx: Context, id: String, frames: List<GrayImage>, meta: () -> Map<String, String>?): Boolean = runCatching {
        val d = dir(ctx, id)
        if (meta() == null) return false
        d.mkdirs()
        val tmp = File(d, "frames.tmp")
        DataOutputStream(BufferedOutputStream(tmp.outputStream(), 1 shl 16)).use { o ->
            o.writeInt(frames.size)
            for (f in frames) { o.writeInt(f.width); o.writeInt(f.height); o.write(f.data, 0, f.width * f.height) }
        }
        if (!tmp.renameTo(File(d, "frames.bin"))) error("rename failed")
        writeMetaLocked(d, meta() ?: run { d.deleteRecursively(); return false })
        true
    }.getOrElse { runCatching { dir(ctx, id).deleteRecursively() }; false }

    /** Rewrites a saved scan's fields (confirmed number, Training Pass attempts); a scan not saved yet is skipped. */
    @Synchronized
    fun update(ctx: Context, id: String, meta: () -> Map<String, String>?) {
        runCatching {
            val d = dir(ctx, id)
            if (!File(d, "meta.properties").exists()) return
            val m = meta() ?: run { d.deleteRecursively(); return }
            writeMetaLocked(d, m)
        }
    }

    private fun writeMetaLocked(d: File, m: Map<String, String>) {
        val p = Properties(); m.forEach { (k, v) -> p.setProperty(k, v) }
        val tmp = File(d, "meta.tmp")
        tmp.outputStream().use { p.store(it, null) }
        if (!tmp.renameTo(File(d, "meta.properties"))) error("rename failed")
    }

    @Synchronized
    fun delete(ctx: Context, id: String) { runCatching { dir(ctx, id).deleteRecursively() } }

    @Synchronized
    fun clear(ctx: Context) { runCatching { root(ctx).deleteRecursively() } }

    class Saved(val id: String, val dir: File, val meta: Map<String, String>?)

    /** Every scan folder left from before this start, oldest queued first (meta null: its save didn't finish). */
    @Synchronized
    fun leftovers(ctx: Context): List<Saved> = root(ctx).listFiles { f -> f.isDirectory }.orEmpty().map { d ->
        val m = runCatching {
            File(d, "meta.properties").takeIf { it.exists() && File(d, "frames.bin").exists() }?.inputStream()?.use { s ->
                Properties().apply { load(s) }.let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }
            }
        }.getOrNull()
        Saved(d.name, d, m)
    }.sortedBy { it.meta?.get("queuedMs")?.toLongOrNull() ?: 0L }

    /** A saved scan's photos (null: unreadable). */
    fun frames(ctx: Context, id: String): List<GrayImage>? = runCatching {
        DataInputStream(BufferedInputStream(File(dir(ctx, id), "frames.bin").inputStream(), 1 shl 16)).use { i ->
            val n = i.readInt()
            require(n in 1..64)
            List(n) {
                val w = i.readInt(); val h = i.readInt()
                require(w in 1..20_000 && h in 1..20_000)
                GrayImage(w, h, ByteArray(w * h).also { i.readFully(it) })
            }
        }
    }.getOrNull()

    /** One line per app start that found leftovers (resumed and lost Training Passes); exported with the crash logs. */
    fun note(ctx: Context, line: String) {
        runCatching {
            val d = File(ctx.filesDir, "crash_logs").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            File(d, "training_passes.txt").appendText("$stamp $line\n")
        }
    }
}

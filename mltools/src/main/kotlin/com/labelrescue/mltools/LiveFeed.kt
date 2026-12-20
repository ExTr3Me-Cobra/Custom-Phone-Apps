package com.labelrescue.mltools

import com.labelrescue.core.image.GrayImage
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Live view for the PC runner's dashboard (tools/pc-runner/DESIGN.md v10, item 4), same format as
 * training/livefeed.py: $LR_OUT/live/live.txt (title, step, progress, stat.N, panel.N) plus PPM/PGM
 * pictures, each written under a dot-name and renamed so the box never sends half a file. Does
 * nothing when LR_OUT is not set. Display only.
 */
object LiveFeed {
    private val dir: File? = System.getenv("LR_OUT")?.let { File(it, "live") }
    val on get() = dir != null
    private val results = ArrayList<Int>()     // 1 right, 2 right number not first, 0 wrong (label strip)

    // The runner's stall watch counts any new file as progress, so an unchanged view must not be rewritten: on Dec 17 a hung
    // practice-data step redrew the same "65931 of 66000" every 2 s and the watch never fired.
    private val last = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private fun write(name: String, bytes: ByteArray) {
        val d = dir ?: return
        val h = bytes.contentHashCode() * 31 + bytes.size
        if (last.put(name, h) == h) return
        d.mkdirs()
        val tmp = File(d, ".$name"); tmp.writeBytes(bytes)
        Files.move(tmp.toPath(), File(d, name).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** A grey picture scaled to fit maxSide (nearest neighbour). */
    /** A colour picture (0xRRGGBB pixels), for job-specific live views. */
    fun rgb(name: String, w: Int, h: Int, px: IntArray) {
        if (!on) return
        val b = ByteArray(w * h * 3)
        for (i in px.indices) { b[3 * i] = (px[i] shr 16).toByte(); b[3 * i + 1] = (px[i] shr 8).toByte(); b[3 * i + 2] = px[i].toByte() }
        write(name, "P6\n$w $h\n255\n".toByteArray() + b)
    }

    fun gray(name: String, img: GrayImage, maxSide: Int = 480) {
        if (!on) return
        val s = minOf(1.0, maxSide.toDouble() / max(img.width, img.height))
        val w = max(1, (img.width * s).roundToInt()); val h = max(1, (img.height * s).roundToInt())
        val px = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) px[y * w + x] = img[minOf(img.width - 1, (x / s).toInt()), minOf(img.height - 1, (y / s).toInt())].toByte()
        write(name, "P5\n$w $h\n255\n".toByteArray() + px)
    }

    /** A plain ASCII text file (other characters dropped), e.g. the runner window's label theatre. */
    fun text(name: String, s: String) {
        if (!on) return
        write(name, s.filter { it == '\n' || it.code in 32..126 }.toByteArray(Charsets.US_ASCII))
    }

    /** Adds one label's outcome to the strip of coloured squares (green right, orange in the list, red wrong). */
    fun strip(name: String, rank: Int, total: Int) {
        if (!on) return
        // A tall block (owner, Dec 6: it sits beside the portrait label picture).
        results += if (rank == 1) 1 else if (rank > 1) 2 else 0
        val cell = 18; val pad = 3; val cols = minOf(20, max(1, kotlin.math.ceil(kotlin.math.sqrt(total * 0.6)).toInt())); val rows = (max(total, results.size) + cols - 1) / cols
        val w = cols * (cell + pad) + pad; val h = rows * (cell + pad) + pad
        val px = ByteArray(w * h * 3)
        fun fill(x0: Int, y0: Int, x1: Int, y1: Int, c: Int) {
            for (y in y0 until y1) for (x in x0 until x1) { val o = 3 * (y * w + x); px[o] = (c shr 16).toByte(); px[o + 1] = (c shr 8).toByte(); px[o + 2] = c.toByte() }
        }
        fill(0, 0, w, h, 0x151a22)
        for (i in 0 until max(total, results.size)) {
            val c = when (results.getOrNull(i)) { 1 -> 0x22c55e; 2 -> 0xf59e0b; 0 -> 0xef4444; else -> 0x2a3240 }
            val x = pad + (i % cols) * (cell + pad); val y = pad + (i / cols) * (cell + pad)
            fill(x, y, x + cell, y + cell, c)
        }
        write(name, "P6\n$w $h\n255\n".toByteArray() + px)
    }

    /** live.txt: stats = (label, value, #colour), panels = (file, caption). */
    /** This stage's stall limit for the runner's watch (seconds, 120..1800; it can only shorten the job kind's limit). */
    fun stallLimit(seconds: Int) { if (on) write("stall.txt", "$seconds\n".toByteArray(Charsets.US_ASCII)) }

    /** Counts update() calls, so ScanWatch can tell whether the running test writes its own view (owner, Dec 20). */
    @Volatile var updates = 0L
        private set

    fun update(title: String, step: String, progress: Double?, stats: List<Triple<String, String, String>>, panels: List<Pair<String, String>>) {
        if (!on) return
        updates++
        fun clean(s: String) = s.replace('\n', ' ').filter { it.code in 32..126 }.take(200)
        val sb = StringBuilder("title=${clean(title)}\nstep=${clean(step)}\n")
        progress?.let { sb.append("progress=${"%.3f".format(java.util.Locale.US, it.coerceIn(0.0, 1.0))}\n") }
        stats.forEachIndexed { i, (l, v, c) -> sb.append("stat.$i=${clean(l)}|${clean(v)}|$c\n") }
        panels.forEachIndexed { i, (f, c) -> sb.append("panel.$i=$f|${clean(c)}\n") }
        write("live.txt", sb.toString().toByteArray(Charsets.US_ASCII))
    }
}

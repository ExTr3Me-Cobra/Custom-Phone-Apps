package com.labelrescue.mltools.debug

import com.labelrescue.core.fusion.RecoveryOutput
import com.labelrescue.core.fusion.Step2View
import com.labelrescue.core.fusion.UpsLive
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.mltools.LiveFeed
import kotlin.math.roundToInt

/**
 * The runner window's label theatre (owner, Dec 16: the Animated view should look like the app's scan: the label
 * itself, something happening on it, the digits flying off in a wave as they are gathered). One "featured" scan at a
 * time: its label goes to live/theatre.ppm, what it is doing to live/theatre.txt (phase, Step 2's barcode area and
 * cleanup with its cleaned copy in live/step2.ppm, UPS votes), and when it ends, where each digit was found, the
 * digits with their sureness and whether the answer was right. Pictures stay on the PC (DESIGN.md v10).
 *
 * Display only, answers untouched: only the pipeline's step2/upsLive views are used (side-effect free), and only on the
 * featured scan. Its live-digit view is never set: its snapshot runs combine(), which can change a scan's answer.
 * The end-of-scan work (judging, cutting) runs on this thread, not the scan's, so scan times stay as they were.
 */
internal object Theatre {
    private class Show(val scan: ScanWatch.Scan, val id: Int) {
        @Volatile var step2: Step2View? = null
        @Volatile var step2Seq = 0
        @Volatile var ups: UpsLive? = null
        @Volatile var out: RecoveryOutput? = null
        @Volatile var endedAt = 0L
        var frame = -1
        var step2Written = 0
        var end: String? = null
    }

    @Volatile private var cur: Show? = null
    private var ids = 0
    /** theatre.txt as last written, without its clock: an unchanged scene is not rewritten, so a hung scan does not feed the box's stall watch. */
    private var lastKey: String? = null
    private var fails = 0
    private var thread: Thread? = null
    private const val HOLD_MS = 4_500L

    @Synchronized fun start(running: () -> Collection<ScanWatch.Scan>) {
        if (!LiveFeed.on || thread != null) return
        thread = Thread {
            try { while (true) { runCatching { tick(running()) }.onFailure { if (fails++ < 3) println("theatre: $it") }; Thread.sleep(500) } } catch (_: InterruptedException) { }
        }.apply { isDaemon = true; name = "scan-theatre"; start() }
    }

    @Synchronized fun stop() { thread?.interrupt(); thread = null }

    /** Called by ScanWatch as any scan ends (cheap: only notes it). */
    fun ended(s: ScanWatch.Scan, out: RecoveryOutput?) {
        val c = cur ?: return
        if (c.scan !== s) return
        s.unfeature()
        c.out = out; c.endedAt = System.currentTimeMillis()
    }

    private fun tick(running: Collection<ScanWatch.Scan>) {
        var c = cur
        val now = System.currentTimeMillis()
        if (c == null || (c.endedAt > 0 && now - c.endedAt > HOLD_MS)) {
            // The newest scan with frames: the window then shows it from its start.
            val next = running.filter { it.frames != null && !it.ended }.minByOrNull { it.secs() }
            if (next != null) {
                val n = Show(next, ++ids)
                next.feature({ v -> n.step2 = v; n.step2Seq++ }, { u -> n.ups = u })
                cur = n
                // It may have ended between the check and now: then it is never told, so keep the old show.
                if (next.ended) { next.unfeature(); cur = c } else c = n
            }
        }
        c ?: return
        val fr = c.scan.frames ?: return
        val sb = StringBuilder()
        sb.append("id=").append(c.id).append('\n')
        sb.append("name=").append(c.scan.name.take(60)).append('\n')
        if (c.endedAt > 0 && c.end == null) c.end = finish(c, fr)
        if (c.frame < 0) { c.frame = 0; LiveFeed.gray("theatre.ppm", fr[0], 640) }
        val f = fr.getOrElse(c.frame) { fr[0] }
        sb.append("img=theatre.ppm|").append(f.width).append('|').append(f.height).append('|').append(c.frame).append('\n')
        sb.append("phase=").append(c.scan.phase.take(80)).append('\n')
        sb.append("pct=").append(c.scan.pct).append('\n')
        sb.append("frames=").append(fr.size).append('\n')
        c.step2?.let { v ->
            if (c.step2Written != c.step2Seq) { c.step2Written = c.step2Seq; LiveFeed.gray("step2.ppm", v.image, 360) }
            sb.append("step2=").append(v.frame + 1).append('|').append(v.area).append('|').append(v.areas).append('|')
                .append(v.cleanup).append('|').append(v.cleanups).append('|').append(v.name.take(40).replace('|', '/'))
                .append('|').append(if (v.twoD) 1 else 0).append('|').append(c.step2Written).append('\n')
        }
        c.ups?.let { u ->
            sb.append("ups=").append(u.vote.map { if (it in '0'..'9' || it in 'A'..'Z') it else '.' }.joinToString(""))
                .append('|').append(u.agree.joinToString(",") { (it * 100).roundToInt().toString() })
                .append('|').append(u.reads.size).append('|').append(if (u.barcode != null) 1 else 0).append('\n')
        }
        c.end?.let { sb.append(it) }
        val key = sb.toString()
        if (key == lastKey) return
        lastKey = key
        sb.append("secs=").append("%.1f".format(java.util.Locale.US, c.scan.secs())).append('\n')
        LiveFeed.text("theatre.txt", sb.toString())
    }

    /** End lines: where each digit was found on the shown frame, the digits, the answer and whether it was right. */
    private fun finish(c: Show, fr: List<GrayImage>): String {
        val sb = StringBuilder("end=1\n")
        val out = c.out
        if (out == null) { sb.append("result=").append(if (c.scan.cut) "hung" else "error").append('\n'); return sb.toString() }
        val locs = out.locations.toSortedMap()
        val f0 = locs.values.groupingBy { it.frame }.eachCount().maxByOrNull { it.value }?.key ?: 0
        if (f0 != c.frame && f0 in fr.indices) { c.frame = f0; LiveFeed.gray("theatre.ppm", fr[f0], 640) }
        val img = fr.getOrElse(c.frame) { fr[0] }
        fun norm(r: IntRect) = listOf(r.left * 10000 / img.width, r.top * 10000 / img.height, r.right * 10000 / img.width, r.bottom * 10000 / img.height)
            .joinToString(",") { it.coerceIn(0, 10000).toString() }
        val fmt = out.format
        val off = fmt?.routingLength ?: 0
        if (fmt != null && out.slots.size == fmt.length) {
            val printed = out.slots.drop(off)
            sb.append("num=").append(printed.joinToString("") { it.best.toString() }).append('\n')
            sb.append("sure=").append(printed.joinToString(",") { (it.bestP * 100).roundToInt().toString() }).append('\n')
        }
        for ((k, l) in locs) if (l.frame == c.frame && k in 0..40) {
            sb.append("box.").append(k).append('=').append(norm(l.box)).append('|').append(if (l.blank) 1 else 0).append('|').append(if (l.estimated) 1 else 0).append('\n')
        }
        out.barcodeArea?.let { b -> if (b.frame == c.frame) sb.append("bar=").append(norm(b.box)).append('\n') }
        val ups = out.ups.firstOrNull()
        when {
            out.format == null && ups != null -> sb.append("top=").append(ups.tracking.take(40)).append("|100\nresult=ups\n")
            else -> {
                val truth = c.scan.truth
                val (rank, top, conf) = if (truth != null) PhotoKit.judge(out, truth) else Triple(-1, out.fullDecode?.tracking ?: "-", 0)
                sb.append("top=").append(top.take(40)).append('|').append(conf).append('\n')
                sb.append("how=").append(PhotoKit.how(out).take(30)).append('\n')
                sb.append("result=").append(when { truth == null -> "done"; rank == 1 -> "right"; rank > 1 -> "inlist"; else -> "wrong" }).append('\n')
                if (rank > 1) sb.append("rank=").append(rank).append('\n')
            }
        }
        return sb.toString()
    }
}

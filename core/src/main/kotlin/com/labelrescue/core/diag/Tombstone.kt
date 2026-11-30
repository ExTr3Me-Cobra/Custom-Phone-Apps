package com.labelrescue.core.diag

/**
 * Turns Android's native crash record (a "tombstone", protobuf, from ApplicationExitInfo's trace)
 * into readable text: the signal and fault address, the crashing thread's backtrace (library +
 * offset, function when known), the other threads that were inside app libraries, and the
 * process's last log lines. Field numbers from AOSP's debuggerd tombstone.proto.
 * Anything it can't parse is skipped: a damaged record gives a shorter report, never an error.
 */
object Tombstone {
    private class Frame(val relPc: Long, val pc: Long, val function: String, val functionOffset: Long, val file: String, val buildId: String)
    private class Thread(val id: Long, val name: String, val frames: List<Frame>, val notes: List<String>)

    fun decode(bytes: ByteArray, maxLogLines: Int = 120): String {
        val top = fields(bytes, 0, bytes.size)
        val sb = StringBuilder()
        val tid = top.num(6)
        sb.append("build ").append(top.str(2, bytes)).append('\n')
        sb.append("time ").append(top.str(4, bytes)).append(", pid ").append(top.num(5)).append(", crashing thread ").append(tid)
            .append(", process up ").append(top.num(20)).append(" s\n")
        top.msg(10)?.let { (o, e) ->
            val s = fields(bytes, o, e)
            sb.append("signal ").append(s.str(2, bytes)).append(" (").append(s.num(1)).append("), code ").append(s.str(4, bytes))
            if (s.num(8) != 0L) sb.append(", fault address 0x").append(java.lang.Long.toHexString(s.num(9)))
            sb.append('\n')
        }
        top.str(14, bytes).takeIf { it.isNotEmpty() }?.let { sb.append("abort message: ").append(it).append('\n') }
        for ((o, e) in top.msgs(15)) fields(bytes, o, e).str(1, bytes).takeIf { it.isNotEmpty() }?.let { sb.append("cause: ").append(it).append('\n') }
        val threads = top.msgs(16).mapNotNull { (o, e) -> fields(bytes, o, e).msg(2)?.let { (to, te) -> thread(bytes, to, te) } }
        val crashing = threads.firstOrNull { it.id == tid }
        if (crashing != null) {
            sb.append("\nCRASHING THREAD ").append(crashing.id).append(" \"").append(crashing.name).append("\":\n")
            appendFrames(sb, crashing)
        }
        val app = threads.filter { it !== crashing && it.frames.any { f -> appLib(f.file) } }
        if (app.isNotEmpty()) {
            sb.append("\nOther threads inside app libraries at the time:\n")
            for (t in app) { sb.append("thread ").append(t.id).append(" \"").append(t.name).append("\":\n"); appendFrames(sb, t, 12) }
        }
        sb.append("\nAll threads: ").append(threads.joinToString { "${it.id} ${it.name}" }).append('\n')
        val logs = top.msgs(18).flatMap { (o, e) ->
            val b = fields(bytes, o, e); val buf = b.str(1, bytes)
            b.msgs(2).map { (lo, le) -> val m = fields(bytes, lo, le); "${m.str(1, bytes)} $buf ${m.num(3)} ${"VDIWEF".getOrElse(m.num(4).toInt() - 2) { '?' }} ${m.str(5, bytes)}: ${m.str(6, bytes).trimEnd()}" }
        }
        if (logs.isNotEmpty()) {
            sb.append("\nLast log lines of the app (").append(minOf(logs.size, maxLogLines)).append(" of ").append(logs.size).append("):\n")
            logs.takeLast(maxLogLines).forEach { sb.append(it).append('\n') }
        }
        return sb.toString()
    }

    private fun appLib(file: String) = "base.apk" in file || "com.labelrescue" in file

    private fun appendFrames(sb: StringBuilder, t: Thread, max: Int = 40) {
        for (n in t.notes) sb.append("  note: ").append(n).append('\n')
        for ((i, f) in t.frames.take(max).withIndex()) {
            sb.append("  #").append(i.toString().padStart(2, '0')).append(" pc ").append(java.lang.Long.toHexString(f.relPc).padStart(8, '0')).append("  ")
                .append(f.file.substringAfterLast('!').substringAfterLast('/'))
            if (f.function.isNotEmpty()) sb.append(" (").append(f.function.take(160)).append('+').append(f.functionOffset).append(')')
            if (f.buildId.isNotEmpty() && appLib(f.file)) sb.append(" [").append(f.buildId).append(']')
            sb.append('\n')
        }
        if (t.frames.size > max) sb.append("  ... ").append(t.frames.size - max).append(" more\n")
    }

    private fun thread(b: ByteArray, o: Int, e: Int): Thread {
        val f = fields(b, o, e)
        val frames = f.msgs(4).map { (fo, fe) ->
            val x = fields(b, fo, fe)
            Frame(x.num(1), x.num(2), x.str(4, b), x.num(5), x.str(6, b), x.str(8, b))
        }
        return Thread(f.num(1), f.str(2, b), frames, f.strs(7, b))
    }

    /** One message's fields: number -> list of (varint value) or (start, end) of a length-delimited value. */
    private class Fields {
        val nums = HashMap<Int, Long>()
        val spans = HashMap<Int, MutableList<Pair<Int, Int>>>()
        fun num(n: Int) = nums[n] ?: 0L
        fun msg(n: Int) = spans[n]?.firstOrNull()
        fun msgs(n: Int): List<Pair<Int, Int>> = spans[n].orEmpty()
        fun str(n: Int, b: ByteArray) = msg(n)?.let { String(b, it.first, it.second - it.first, Charsets.UTF_8) } ?: ""
        fun strs(n: Int, b: ByteArray) = msgs(n).map { String(b, it.first, it.second - it.first, Charsets.UTF_8) }
    }

    private fun fields(b: ByteArray, start: Int, end: Int): Fields {
        val out = Fields()
        var p = start
        try {
            while (p < end) {
                val (key, p1) = varint(b, p); p = p1
                val n = (key ushr 3).toInt(); val type = (key and 7).toInt()
                when (type) {
                    0 -> { val (v, p2) = varint(b, p); p = p2; out.nums[n] = v }
                    1 -> { var v = 0L; for (i in 0 until 8) v = v or ((b[p + i].toLong() and 0xFF) shl (8 * i)); p += 8; out.nums[n] = v }
                    2 -> { val (len, p2) = varint(b, p); val s = p2; val e = (s + len.toInt()); if (len < 0 || e > end) return out; out.spans.getOrPut(n) { ArrayList() } += s to e; p = e }
                    5 -> { var v = 0L; for (i in 0 until 4) v = v or ((b[p + i].toLong() and 0xFF) shl (8 * i)); p += 4; out.nums[n] = v }
                    else -> return out
                }
            }
        } catch (e: IndexOutOfBoundsException) { }
        return out
    }

    private fun varint(b: ByteArray, start: Int): Pair<Long, Int> {
        var p = start; var shift = 0; var v = 0L
        while (true) {
            val x = b[p++].toInt() and 0xFF
            v = v or ((x and 0x7F).toLong() shl shift)
            if (x < 0x80) return v to p
            shift += 7
            if (shift > 63) throw IndexOutOfBoundsException()
        }
    }
}

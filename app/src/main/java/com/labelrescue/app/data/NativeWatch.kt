package com.labelrescue.app.data

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Which native calls (LiteRT, ML Kit, zxing-cpp) are running right now, and how many each has
 * finished. Saved with the scan's progress every couple of seconds, so after a native crash the
 * report shows what was in flight. Cheap: a map put/remove per call.
 */
object NativeWatch {
    private class Call(val what: String, val thread: String, val since: Long)
    private val active = ConcurrentHashMap<Long, Call>()
    private val ids = AtomicLong()
    private val done = ConcurrentHashMap<String, AtomicLong>()

    inline fun <T> track(what: String, f: () -> T): T {
        val id = begin(what)
        try { return f() } finally { end(id, what) }
    }

    fun begin(what: String): Long { val id = ids.incrementAndGet(); active[id] = Call(what, Thread.currentThread().name, System.currentTimeMillis()); return id }
    fun end(id: Long, what: String) { active.remove(id); done.getOrPut(what.substringBefore(" [")) { AtomicLong() }.incrementAndGet() }

    fun snapshot(): String {
        val now = System.currentTimeMillis()
        val a = active.values.sortedBy { it.since }.joinToString("\n") { "  running ${now - it.since} ms: ${it.what} (thread ${it.thread})" }
        val d = done.entries.sortedBy { it.key }.joinToString(", ") { "${it.key} ${it.value.get()}" }
        return "Native calls in flight:\n${a.ifEmpty { "  (none)" }}\nNative calls finished: ${d.ifEmpty { "(none)" }}"
    }

    fun reset() { done.clear() }
}

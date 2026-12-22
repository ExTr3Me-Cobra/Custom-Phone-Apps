package com.labelrescue.app.data

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Halt Watcher (owner's freeze, Dec 22): the whole app process was halted from outside (every thread in a stop-signal
 * state), so Android waited on it for minutes and the app itself could write nothing. This small service runs in its own
 * process, looks at the app's state once a second, and when the app has been halted for [HALT_S] seconds in a row it
 * writes crash_logs/halted-<time>.txt (thread states + the app's last heartbeat: what was running) and closes the app,
 * so it restarts in seconds and the next export names what was in flight. A halt by a debugger (tracing stop) is left alone.
 */
class WatchService : Service() {
    @Volatile private var pid = 0
    private var dir: File? = null
    private var thread: Thread? = null

    override fun onBind(intent: Intent?): IBinder {
        pid = intent?.getIntExtra(KEY_PID, 0) ?: 0
        dir = intent?.getStringExtra(KEY_DIR)?.let { File(it) }
        if (thread == null && pid > 0) thread = Thread({ watch() }, "halt-watcher").apply { isDaemon = true; start() }
        return Binder()
    }

    private fun watch() {
        var halted = 0
        while (File("/proc/$pid").exists()) {
            halted = if (state(File("/proc/$pid/stat")) == 'T') halted + 1 else 0
            if (halted >= HALT_S) {
                runCatching { record() }
                android.os.Process.killProcess(pid)
                return
            }
            try { Thread.sleep(1000) } catch (e: InterruptedException) { return }
        }
    }

    private fun record() {
        val d = dir ?: return
        val threads = File("/proc/$pid/task").listFiles().orEmpty().mapNotNull { t ->
            val st = state(File(t, "stat")) ?: return@mapNotNull null
            val name = runCatching { File(t, "comm").readText().trim() }.getOrDefault("?")
            st to name
        }
        val byState = threads.groupBy { it.first }.entries.joinToString(", ") { "${it.value.size} in state ${it.key}" }
        val names = threads.groupBy { it.second.trimEnd { c -> c.isDigit() || c == '-' } }.entries.sortedByDescending { it.value.size }
            .joinToString(", ") { "${it.key} x${it.value.size}" }
        val beat = runCatching { File(d, HEARTBEAT).readText() }.getOrDefault("(no heartbeat file)")
        val now = Date()
        File(d, "halted-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now) + ".txt").writeText(
            "APP HALTED FROM OUTSIDE " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now) + " · process $pid\n" +
                "Every look for $HALT_S s found the app stopped (state T); the watcher closed it.\n" +
                "Threads: ${threads.size} ($byState)\nThread names: $names\n\n=== The app's last heartbeat ===\n$beat\n",
        )
        d.listFiles { f -> f.name.startsWith("halted-") }?.sortedByDescending { it.name }?.drop(5)?.forEach { it.delete() }
    }

    /** The state letter of a /proc stat file (after the name in brackets); null when it cannot be read. */
    private fun state(f: File): Char? = runCatching { val s = f.readText(); s[s.lastIndexOf(')') + 2] }.getOrNull()

    companion object {
        const val KEY_PID = "pid"; const val KEY_DIR = "dir"
        const val HALT_S = 6
        const val HEARTBEAT = "heartbeat.txt"
    }
}

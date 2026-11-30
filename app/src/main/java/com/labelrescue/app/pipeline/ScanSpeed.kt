package com.labelrescue.app.pipeline

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import com.labelrescue.app.data.CrashLog
import java.io.File

/**
 * How much the scan runs at once: frames read side by side, and PaddleOCR copies (the GPU one
 * plus CPU ones). Starts at the fastest level; each time a scan dies in a native crash, the next
 * launch steps down one level. Back to the fastest after an app update.
 */
object ScanSpeed {
    data class Level(val frames: Int, val cpuCopies: Int) {
        override fun toString() = "$frames frames at once, PaddleOCR GPU + $cpuCopies CPU"
    }
    val LEVELS = listOf(Level(6, 2), Level(4, 1), Level(2, 0), Level(1, 0))

    @Volatile var index = 0; private set
    val level get() = LEVELS[index]

    /** Call at app start, before any model loads. */
    fun init(ctx: Context) {
        val prefs = ctx.getSharedPreferences("scan_speed", Context.MODE_PRIVATE)
        val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
        if (prefs.getString("version", "") != version) prefs.edit().clear().putString("version", version).apply()
        index = prefs.getInt("level", 0).coerceIn(0, LEVELS.lastIndex)
        // The app died while a GPU was starting: no GPU from now on (until an update).
        if (prefs.getBoolean("gpu_starting", false)) {
            prefs.edit().putBoolean("gpu_starting", false).putBoolean("gpu_crashed", true).apply()
            CrashLog.note("the app stopped while the GPU was starting; PaddleOCR will use the CPU")
        }
        // Did the last scan die in a native crash? (Its progress file is left behind.)
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return
        val exit = runCatching { am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5) }.getOrNull().orEmpty()
            .firstOrNull { it.processName == ctx.packageName } ?: return
        if (exit.timestamp <= prefs.getLong("handled", 0)) return
        prefs.edit().putLong("handled", exit.timestamp).apply()
        val progress = File(File(ctx.filesDir, "crash_logs"), "scan_in_progress.txt")
        val duringScan = progress.exists() && exit.timestamp - progress.lastModified() in -5_000..60_000
        if (exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE && duringScan && index < LEVELS.lastIndex) {
            index++
            prefs.edit().putInt("level", index).apply()
            CrashLog.note("last scan crashed (native); scan speed lowered to: $level")
        }
    }
}

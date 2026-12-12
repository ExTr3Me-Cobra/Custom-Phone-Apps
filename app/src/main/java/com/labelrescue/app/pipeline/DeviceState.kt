package com.labelrescue.app.pipeline

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager

/**
 * Heat and memory at one moment, for the Developer Mode report: shows whether scans late in a run
 * slow down because the phone is hot or short of memory (owner, Dec 12). Logging only; changes nothing.
 */
object DeviceState {
    private val HEAT = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")

    fun snapshot(ctx: Context): String {
        val parts = ArrayList<String>()
        runCatching {
            val pm = ctx.getSystemService(PowerManager::class.java)
            if (Build.VERSION.SDK_INT >= 29) parts += "heat ${HEAT.getOrElse(pm.currentThermalStatus) { "?" }}"
            // Headroom: 1.0 = the phone starts slowing down; NaN when the phone doesn't report it.
            if (Build.VERSION.SDK_INT >= 30) pm.getThermalHeadroom(0).takeIf { !it.isNaN() }?.let { parts += "headroom %.2f".format(it) }
        }
        runCatching {
            val mi = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
            parts += "free memory ${mi.availMem shr 20} of ${mi.totalMem shr 20} MB" + if (mi.lowMemory) " (low)" else ""
        }
        val rt = Runtime.getRuntime()
        parts += "app memory ${(rt.totalMemory() - rt.freeMemory()) shr 20} of ${rt.maxMemory() shr 20} MB"
        parts += "speed level ${ScanSpeed.index + 1}"
        return parts.joinToString(", ")
    }
}

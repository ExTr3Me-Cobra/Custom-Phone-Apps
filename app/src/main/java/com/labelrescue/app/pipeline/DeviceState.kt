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

    /**
     * Battery at one moment (owner, Dec 22: "works better at high battery, crashes more when low": recorded with every
     * scan's start and end and in every crash record, so an export can show whether that holds). Power saver is named
     * because it slows the processor on purpose. Logging only; changes nothing.
     */
    fun battery(ctx: Context): String = runCatching {
        val i = ctx.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)) ?: return@runCatching "battery ?"
        val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1); val scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
        val plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
        val temp = i.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val mv = i.getIntExtra(android.os.BatteryManager.EXTRA_VOLTAGE, -1)
        val saver = runCatching { ctx.getSystemService(PowerManager::class.java).isPowerSaveMode }.getOrDefault(false)
        "battery ${if (level >= 0 && scale > 0) level * 100 / scale else -1}%" + (if (plugged) " charging" else " not charging") +
            (if (temp != Int.MIN_VALUE) ", %.1f C".format(temp / 10.0) else "") + (if (mv > 0) ", $mv mV" else "") + ", power saver ${if (saver) "ON" else "off"}"
    }.getOrDefault("battery ?")

    fun snapshot(ctx: Context): String {
        val parts = ArrayList<String>()
        parts += battery(ctx)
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

package com.ironlog.app

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Pop-up vibrations. Each pop-up has its own settings (Developer settings), saved under SharedPreferences "haptics2".
 * A fade steps through strength levels [floor]..[max], [jump] levels per step, [step] ms each (14 ms is the fastest step the
 * S26 Ultra plays on time), then holds (full for a build-up, [floor] for a fade-down) until [ms] is up.
 */
object Haptics {
    enum class Kind { FADE_UP, FADE_DOWN, STEADY, FADE_PULSE }

    class Set(val key: String, val label: String, val kind: Kind, defMs: Int, defStep: Int = 14, defFloor: Int = 1, defJump: Int = 2,
              defMax: Int = 255, defPulseOn: Int = 55, defPulseOff: Int = 35) {
        val defaults = mapOf("ms" to defMs, "step" to defStep, "floor" to defFloor, "jump" to defJump, "max" to defMax, "on" to defPulseOn, "off" to defPulseOff)
        var ms by mutableIntStateOf(defMs)
        var step by mutableIntStateOf(14)
        var floor by mutableIntStateOf(1)
        var jump by mutableIntStateOf(2)
        var max by mutableIntStateOf(255)
        var pulseOn by mutableIntStateOf(defPulseOn)
        var pulseOff by mutableIntStateOf(defPulseOff)

        fun get(name: String) = when (name) { "ms" -> ms; "step" -> step; "floor" -> floor; "jump" -> jump; "max" -> max; "on" -> pulseOn; else -> pulseOff }
        fun put(name: String, v: Int) { when (name) { "ms" -> ms = v; "step" -> step = v; "floor" -> floor = v; "jump" -> jump = v; "max" -> max = v; "on" -> pulseOn = v; else -> pulseOff = v } }
        /** The settings this kind of vibration uses. */
        val used: List<String> get() = when (kind) {
            Kind.STEADY -> listOf("ms", "max")
            Kind.FADE_PULSE -> listOf("ms", "step", "floor", "jump", "max", "on", "off")
            else -> listOf("ms", "step", "floor", "jump", "max")
        }

        /** Strength levels of the fade, weakest first, always ending at [max]. */
        fun levels(): List<Int> {
            val top = max.coerceIn(2, 255); val lo = floor.coerceIn(1, top - 1)
            val l = (lo..top step jump.coerceIn(1, 20)).toMutableList()
            if (l.last() != top) l += top
            return l
        }
        val fadeMs: Long get() = levels().size.toLong() * step.coerceIn(1, 30)
    }

    // Defaults: the owner's tuned settings (exported from 0.14.339 on an S26 Ultra).
    val rankUp = Set("rankUp", "Rank up", Kind.FADE_UP, 4900, defJump = 1, defMax = 100)
    val rankDown = Set("rankDown", "Rank down", Kind.FADE_DOWN, 5800, defFloor = 10)
    val badge = Set("badge", "Badge earned", Kind.STEADY, 4800)
    val overallUp = Set("overallUp", "Overall rank up", Kind.FADE_PULSE, 8200, defStep = 1, defJump = 1, defPulseOn = 25, defPulseOff = 20)
    val overallDown = Set("overallDown", "Overall rank down", Kind.FADE_DOWN, 7500, defFloor = 10)
    val all = listOf(rankUp, rankDown, badge, overallUp, overallDown)

    fun load(c: Context) {
        val p = c.getSharedPreferences("haptics2", 0)
        all.forEach { s -> s.defaults.forEach { (n, d) -> s.put(n, p.getInt("${s.key}.$n", d)) } }
    }
    fun save(c: Context, s: Set, name: String, v: Int) { s.put(name, v); c.getSharedPreferences("haptics2", 0).edit().putInt("${s.key}.$name", v).apply() }
    fun reset(c: Context, s: Set) { s.defaults.forEach { (n, d) -> save(c, s, n, d) } }

    /** Plays [s]: its fade (or steady buzz) for its full length. */
    fun play(c: Context, s: Set) {
        runCatching {
            val v = c.getSystemService(android.os.VibratorManager::class.java).defaultVibrator
            val ms = s.ms.toLong()
            if (!v.hasAmplitudeControl()) { v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)); return }
            when (s.kind) {
                Kind.STEADY -> v.vibrate(VibrationEffect.createOneShot(ms, s.max.coerceIn(1, 255)))
                Kind.FADE_UP -> v.vibrate(fade(s, ms, up = true))
                Kind.FADE_DOWN -> v.vibrate(fade(s, ms, up = false))
                Kind.FADE_PULSE -> {
                    // Builds up, then fast full-strength pulses to the end, all in one waveform.
                    val t = ArrayList<Long>(); val a = ArrayList<Int>()
                    s.levels().forEach { t += s.step.coerceIn(1, 30).toLong(); a += it }
                    var left = ms - s.fadeMs
                    val on = s.pulseOn.coerceAtLeast(5).toLong(); val off = s.pulseOff.coerceAtLeast(5).toLong()
                    while (left >= on) { t += on; a += s.max; left -= on; if (left >= off) { t += off; a += 0; left -= off } else break }
                    v.vibrate(VibrationEffect.createWaveform(t.toLongArray(), a.toIntArray(), -1))
                }
            }
        }
    }

    private fun fade(s: Set, ms: Long, up: Boolean): VibrationEffect {
        val levels = s.levels().let { if (up) it else it.reversed() }
        val step = s.step.coerceIn(1, 30).toLong()
        val t = ArrayList<Long>(); val amp = ArrayList<Int>()
        levels.forEach { t += step; amp += it }
        val rest = ms - step * levels.size
        if (rest > 0) { t += rest; amp += levels.last() }
        return VibrationEffect.createWaveform(t.toLongArray(), amp.toIntArray(), -1)
    }

    fun stop(c: Context) = runCatching { c.getSystemService(android.os.VibratorManager::class.java).cancel() }

    /** Every pop-up's vibration settings as text. */
    fun exportText(c: Context): String = buildString {
        val v = c.getSystemService(android.os.VibratorManager::class.java).defaultVibrator
        appendLine("Loadout vibration settings")
        appendLine("App ${runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull()} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.SDK_INT}")
        appendLine("Strength control: ${v.hasAmplitudeControl()}")
        appendLine()
        all.forEach { s ->
            appendLine("[${s.label}] (${s.key}, ${s.kind.name.lowercase().replace('_', ' ')})")
            s.used.forEach { n -> appendLine("  ${names[n]}: ${s.get(n)}${if (s.get(n) != s.defaults[n]) "  (default ${s.defaults[n]})" else ""}") }
            if (s.kind != Kind.STEADY) appendLine("  fade: ${s.levels().size} steps, ${s.fadeMs} ms")
            appendLine()
        }
    }
    val names = mapOf("ms" to "length ms", "step" to "step ms", "floor" to "weakest strength", "jump" to "levels per step",
        "max" to "strongest strength", "on" to "pulse on ms", "off" to "pulse off ms")

    /** Saves [exportText] to Downloads as loadout-vibration-settings.txt; returns the file name. */
    fun exportToDownloads(c: Context): String {
        val name = "loadout-vibration-settings.txt"
        val r = c.contentResolver
        r.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads._ID), "${MediaStore.Downloads.DISPLAY_NAME}=?", arrayOf(name), null)?.use { cur ->
            while (cur.moveToNext()) runCatching { r.delete(android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cur.getLong(0)), null, null) }
        }
        val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "text/plain")
        }) ?: error("couldn't create the file")
        r.openOutputStream(uri)!!.use { it.write(exportText(c).toByteArray()) }
        return name
    }
}

/** Developer settings: each pop-up's vibration, with its own sliders, plus export to Downloads. */
@androidx.compose.runtime.Composable
fun HapticSettings() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var msg by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    androidx.compose.material3.Text("Pop-up vibrations", fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
    androidx.compose.material3.Text("Tap a pop-up to change its vibration. Under 7 ms per step the phone stretches the fade.", color = Sub, fontSize = 13.sp)
    Haptics.all.forEach { s ->
        val isOpen = open == s.key
        GreyButton((if (isOpen) "▾ " else "▸ ") + s.label) { open = if (isOpen) null else s.key }
        if (isOpen) {
            if (s.kind != Haptics.Kind.STEADY)
                androidx.compose.material3.Text("Fade: ${s.levels().size} steps × ${s.step} ms = ${"%.2f".format(s.fadeMs / 1000f)} s, then " +
                    when (s.kind) { Haptics.Kind.FADE_UP -> "holds at ${s.max}"; Haptics.Kind.FADE_DOWN -> "holds at ${s.floor}"; else -> "pulses" } +
                    " until ${"%.1f".format(s.ms / 1000f)} s", color = Sub, fontSize = 13.sp)
            s.used.forEach { n ->
                val range = when (n) { "ms" -> 1000f..15000f; "step" -> 1f..30f; "floor" -> 1f..254f; "jump" -> 1f..20f; "max" -> 2f..255f; else -> 5f..300f }
                var v by androidx.compose.runtime.remember(s.key, n) { androidx.compose.runtime.mutableFloatStateOf(s.get(n).toFloat()) }
                val shown = if (n == "ms") (v / 100).toInt() * 100 else v.toInt()
                androidx.compose.material3.Text("${Haptics.names[n]!!.replaceFirstChar { it.uppercase() }}: $shown", color = Sub, fontSize = 13.sp)
                androidx.compose.material3.Slider(v, { v = it }, valueRange = range,
                    onValueChangeFinished = { Haptics.save(context, s, n, shown) })
            }
            androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                GreyButton("Feel it", androidx.compose.ui.Modifier.weight(1f)) { Haptics.play(context, s) }
                GreyButton("Reset", androidx.compose.ui.Modifier.weight(1f)) { Haptics.reset(context, s); open = null }
            }
        }
    }
    GreyButton("Export vibration settings (to Downloads)") {
        msg = runCatching { "Saved ${Haptics.exportToDownloads(context)} in Downloads." }.getOrElse { "Couldn't export: ${it.message}" }
    }
    msg?.let { androidx.compose.material3.Text(it, color = Blue, fontSize = 13.sp) }
}

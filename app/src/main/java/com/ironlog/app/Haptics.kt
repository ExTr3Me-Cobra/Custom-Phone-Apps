package com.ironlog.app

import android.content.Context
import android.os.VibrationEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Pop-up vibrations. Each pop-up has its own fixed settings (tuned by the owner on an S26 Ultra).
 * A fade steps through strength levels [floor]..[max], [jump] levels per step, [step] ms each (14 ms is the fastest step the
 * S26 Ultra plays on time), then holds (full for a build-up, [floor] for a fade-down) until [ms] is up.
 */
object Haptics {
    enum class Kind { FADE_UP, FADE_DOWN, STEADY, FADE_PULSE, FADE_DOWN_BEAT }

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
    val overallDown = Set("overallDown", "Overall rank down", Kind.FADE_DOWN_BEAT, 7500, defFloor = 10)
    val all = listOf(rankUp, rankDown, badge, overallUp, overallDown)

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
                Kind.FADE_DOWN_BEAT -> v.vibrate(fadeWithBeat(s, ms))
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

    /** Heartbeat on the overall rank down: two beats every [BEAT_MS] (at 0 and [BEAT2_MS]), matching its red ring. */
    const val BEAT_MS = 1400
    const val BEAT2_MS = 250
    private const val BEAT_LEN = 90
    private const val BEAT_STRENGTH = 30

    /** The fade-down, with heartbeat pulses of strength 30 added on top of it, in one waveform. */
    private fun fadeWithBeat(s: Set, ms: Long): VibrationEffect {
        val n = ms.toInt()
        val amp = IntArray(n)
        val levels = s.levels().reversed(); val step = s.step.coerceIn(1, 30)
        for (i in 0 until n) {
            val base = levels.getOrNull(i / step) ?: levels.last()
            val ph = i % BEAT_MS
            val beat = ph < BEAT_LEN || (ph >= BEAT2_MS && ph < BEAT2_MS + BEAT_LEN)
            amp[i] = (base + if (beat) BEAT_STRENGTH else 0).coerceIn(1, 255)
        }
        val t = ArrayList<Long>(); val a = ArrayList<Int>()
        var start = 0
        for (i in 1..n) if (i == n || amp[i] != amp[start]) { t += (i - start).toLong(); a += amp[start]; start = i }
        return VibrationEffect.createWaveform(t.toLongArray(), a.toIntArray(), -1)
    }

    fun stop(c: Context) = runCatching { c.getSystemService(android.os.VibratorManager::class.java).cancel() }
}

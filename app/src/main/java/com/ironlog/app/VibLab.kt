package com.ironlog.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.HandlerThread
import android.os.Handler
import android.os.SystemClock
import android.os.VibrationEffect
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Developer: the Vibration lab. Plays many vibration patterns one after another with the phone lying flat, and measures
 * each with the accelerometer (when it really starts and stops, and how strong it is over time), to find how short a
 * vibration step this phone plays on time. Results go to vibration_lab.csv (Export in Developer settings).
 */
object VibLab {
    var status by androidx.compose.runtime.mutableStateOf<String?>(null)
    var running by androidx.compose.runtime.mutableStateOf(false)
    @Volatile private var cancel = false
    fun file(c: Context) = File(c.filesDir, "vibration_lab.csv")

    private class Test(val name: String, val stepMs: Long, val effect: VibrationEffect, val requestedMs: Long)

    private fun tests(): List<Test> {
        val out = ArrayList<Test>()
        out += Test("reference one-shot 1000 ms", 1000, VibrationEffect.createOneShot(1000, 255), 1000)
        // Constant strength in many short steps: does the phone pad each step?
        for (x in longArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 10, 12, 14, 15, 16, 18, 20, 25, 30)) {
            val n = (1500 / x).toInt().coerceIn(20, 600)
            out += Test("constant ${n}x${x}ms", x, VibrationEffect.createWaveform(LongArray(n) { x }, IntArray(n) { 255 }, -1), n * x)
        }
        // A fade through every strength level (255 steps): the real use.
        for (x in longArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 10, 12, 14, 15, 16, 20)) {
            out += Test("fade-up 255x${x}ms", x, VibrationEffect.createWaveform(LongArray(255) { x }, IntArray(255) { it + 1 }, -1), 255 * x)
        }
        for (x in longArrayOf(1, 4, 8, 14)) {
            out += Test("fade-down 255x${x}ms", x, VibrationEffect.createWaveform(LongArray(255) { x }, IntArray(255) { 255 - it }, -1), 255 * x)
        }
        return out
    }

    fun stop() { cancel = true }
    @Volatile private var wipe = false

    /** Emergency stop: ends the test now (vibration off) and deletes the log, including what this run had saved. */
    fun emergency(c: Context) {
        cancel = true; wipe = true
        runCatching { c.getSystemService(android.os.VibratorManager::class.java).cancel() }
        file(c).delete()
        status = "Emergency stop: tests cancelled and the log deleted."
        if (!running) wipe = false
    }

    fun run(c: Context) {
        if (running) return
        running = true; cancel = false; wipe = false
        Thread({
            val app = c.applicationContext
            val sm = app.getSystemService(SensorManager::class.java)
            val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            val vib = app.getSystemService(android.os.VibratorManager::class.java).defaultVibrator
            val log = StringBuilder()
            if (acc == null) { status = "No accelerometer on this phone."; running = false; return@Thread }
            // Samples: (time ms, vibration size = how far the reading jumps from its recent average).
            val times = LongArray(400_000); val vals = FloatArray(400_000); var count = 0
            var avg = 0f
            val listener = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) {
                    val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
                    avg += (m - avg) * 0.05f
                    if (count < times.size) { times[count] = e.timestamp / 1_000_000; vals[count] = abs(m - avg); count++ }
                }
                override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            }
            val ht = HandlerThread("viblab").apply { start() }
            sm.registerListener(listener, acc, 0, Handler(ht.looper))
            fun now() = SystemClock.elapsedRealtimeNanos() / 1_000_000
            /** Average vibration size in 20 ms windows from [from] to [to]. */
            fun windows(from: Long, to: Long): List<Pair<Long, Float>> {
                val out = ArrayList<Pair<Long, Float>>()
                var t = from
                while (t < to) {
                    var s = 0f; var k = 0
                    for (i in 0 until count) if (times[i] in t until t + 20) { s += vals[i]; k++ }
                    out += t to (if (k > 0) s / k else 0f); t += 20
                }
                return out
            }
            try {
                status = "Measuring stillness… keep the phone flat and still"
                Thread.sleep(2500)
                val quiet = windows(now() - 2000, now()).map { it.second }
                val base = quiet.average().toFloat(); val sd = sqrt(quiet.map { (it - base) * (it - base) }.average()).toFloat()
                val threshold = maxOf(base + 6 * sd, base * 3f, 0.02f)
                val rate = count / 2.5
                log.append("# Vibration lab ${java.time.LocalDateTime.now().withNano(0)} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.SDK_INT}\n")
                log.append("# accelerometer ~${rate.toInt()} samples/s · still noise ${"%.4f".format(base)} ± ${"%.4f".format(sd)} · threshold ${"%.4f".format(threshold)}\n")
                log.append("test,step_ms,requested_ms,measured_start_ms,measured_length_ms,extra_ms,extra_per_step_ms,peak,envelope_every_100ms\n")
                val all = tests()
                all.forEachIndexed { idx, t ->
                    if (cancel) return@forEachIndexed
                    status = "Test ${idx + 1}/${all.size}: ${t.name}"
                    count = 0
                    val start = now()
                    vib.vibrate(t.effect)
                    // Wait for it to really stop: at least as long as asked, then until it's been quiet for 400 ms (max 4x + 5 s).
                    Thread.sleep(t.requestedMs)
                    val limit = start + t.requestedMs * 4 + 5000
                    while (now() < limit && !cancel) {
                        Thread.sleep(100)
                        val recent = windows(now() - 400, now())
                        if (recent.isNotEmpty() && recent.all { it.second < threshold }) break
                    }
                    val w = windows(start, now())
                    val on = w.filter { it.second >= threshold }
                    val first = on.firstOrNull()?.first; val last = on.lastOrNull()?.first
                    val len = if (first != null && last != null) last + 20 - first else 0L
                    val steps = (t.requestedMs / t.stepMs).coerceAtLeast(1)
                    val env = w.chunked(5).joinToString(" ") { ch -> "%.3f".format(ch.map { it.second }.average()) }
                    log.append("${t.name},${t.stepMs},${t.requestedMs},${first?.let { it - start } ?: -1},$len,${len - t.requestedMs}," +
                        "${"%.2f".format((len - t.requestedMs).toDouble() / steps)},${"%.3f".format(w.maxOfOrNull { it.second } ?: 0f)},$env\n")
                    if (!wipe) file(app).writeText(log.toString())
                    Thread.sleep(800)
                }
                status = if (cancel) "Stopped. Partial results saved." else "Done: ${all.size} tests. Export the log and send it to Claude."
            } catch (e: Exception) {
                status = "Lab failed: ${e.message}"
            } finally {
                runCatching { vib.cancel() }
                sm.unregisterListener(listener); ht.quitSafely()
                if (wipe) { file(app).delete(); status = "Emergency stop: tests cancelled and the log deleted."; wipe = false }
                else file(app).writeText(log.toString())
                running = false
            }
        }, "viblab").start()
    }
}

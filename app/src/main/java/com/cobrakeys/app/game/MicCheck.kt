package com.cobrakeys.app.game

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.cobrakeys.app.data.Library
import com.cobrakeys.app.data.Song
import com.cobrakeys.app.level.Analysis
import com.cobrakeys.app.level.AudioAnalyzer
import kotlin.math.abs
import kotlin.math.sqrt

/** The sums behind the microphone check, apart from the phone so they can be tested. */
object MicMath {
    /**
     * How long after the game's clock the sound really arrived, in ms. [rec] is what the microphone heard
     * (how much new sound started, step by step), [pos] where in the song the game's clock stood at each of
     * those steps (NaN where unknown), [song] the song's own analysis. The answer is the delay at which the
     * two line up best; null when they never clearly line up (too quiet, too noisy). Second value: how many
     * times stronger the best fit was than the scatter of all fits.
     */
    fun delay(song: Analysis, rec: FloatArray, pos: FloatArray): FloatArray? {
        val env = song.flux[0]
        val half = song.hopMs * AudioAnalyzer.FRAME / AudioAnalyzer.HOP / 2f
        val keep = rec.indices.filter { !pos[it].isNaN() }
        if (keep.size < 200) return null
        val r = FloatArray(keep.size) { rec[keep[it]] }
        val mean = r.average().toFloat()
        var rr = 0.0
        for (i in r.indices) { r[i] -= mean; rr += r[i] * r[i] }
        if (rr <= 0.0) return null
        fun songAt(ms: Float): Float {
            val x = (ms - half) / song.hopMs
            val i = Math.floor(x.toDouble()).toInt()
            if (i < 0 || i + 1 >= env.size) return 0f
            val f = x - i
            return env[i] * (1 - f) + env[i + 1] * f
        }
        val from = -400
        val step = 4
        val count = (1000 - from) / step + 1
        val fit = FloatArray(count)
        val s = FloatArray(keep.size)
        for (c in 0 until count) {
            val d = from + c * step
            var sum = 0.0
            for (i in keep.indices) { s[i] = songAt(pos[keep[i]] - d); sum += s[i] }
            val m = (sum / keep.size).toFloat()
            var ss = 0.0
            var rs = 0.0
            for (i in keep.indices) { val v = s[i] - m; ss += v * v; rs += v * r[i] }
            fit[c] = if (ss <= 0.0) 0f else (rs / sqrt(ss * rr)).toFloat()
        }
        var best = 0
        for (c in 1 until count) if (fit[c] > fit[best]) best = c
        val avg = fit.average()
        val scatter = sqrt(fit.sumOf { (it - avg) * (it - avg) } / count)
        if (scatter <= 0.0 || best == 0 || best == count - 1) return null
        // The best fit sits between two of the delays tried; a curve through its neighbours says where.
        val a = fit[best - 1]; val b = fit[best]; val c = fit[best + 1]
        val bend = a - 2 * b + c
        val fine = if (bend < 0f) 0.5f * (a - c) / bend else 0f
        val sure = ((b - avg) / scatter).toFloat()
        // It must stand out: above the scatter, and above every other delay that isn't right beside it (music
        // repeats, so a fit one beat off can come close; then there is no telling which is the real one).
        var rival = -1f
        for (k in 0 until count) if (abs(k - best) * step > 60 && fit[k] > rival) rival = fit[k]
        if (b < 0.12f || sure < 3f || b < rival * 1.05f) return null
        return floatArrayOf(from + (best + fine) * step, sure)
    }
}

/**
 * The microphone check: the game plays a song exactly as in a play while the phone listens to itself, and
 * for every ten seconds works out how long after the game's clock the sound really came out. Nobody taps,
 * so what it finds is the phone, the earbuds and the level, not the player.
 */
class MicCheck(private val context: Context, private val song: Song) {
    class Window(val atMs: Int, val delayMs: Float?)

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    private var thread: Thread? = null

    /** Called on the main thread: a new ten-second result, a note for the screen, or the end ([done] true). */
    var onWindow: ((Window) -> Unit)? = null
    var onNote: ((String, Boolean) -> Unit)? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ work() }, "cobra-mic").apply { start() }
    }

    fun stop() { running = false }

    private fun note(text: String, done: Boolean) = main.post { onNote?.invoke(text, done) }

    @SuppressLint("MissingPermission")
    private fun work() {
        var rec: AudioRecord? = null
        var sound: Sound? = null
        try {
            val analysis = Library.loadAnalysis(song.id) ?: run { note("This song hasn't been listened to yet.", true); return }
            val rate = 22050
            val least = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (least <= 0) { note("This phone's microphone can't be used for this.", true); return }
            // The plainest microphone the phone offers: no noise removal or levelling, which would mangle music.
            val am = context.getSystemService(AudioManager::class.java)
            val raw = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
            rec = AudioRecord(
                if (raw) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION,
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(least * 4, rate * 2),
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) { note("The microphone couldn't be opened.", true); return }
            sound = TrackSound(Library.audio(song.id).path, analysis.hopMs)
            rec.startRecording()
            sound.begin(1f)
            note("Listening…", false)

            val chunkFrames = rate * 10
            val chunk = FloatArray(chunkFrames)
            var filled = 0
            var chunkStart = 0L                    // the recording frame this chunk starts at
            var total = 0L                         // frames recorded so far
            val buf = ShortArray(2048)
            val stamp = AudioTimestamp()
            var stampFrame = -1L
            var stampNs = 0L
            // The game's clock, noted as it goes: (real time, where in the song).
            val clockNs = ArrayList<Long>()
            val clockMs = ArrayList<Float>()

            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) break
                val now = System.nanoTime()
                if (rec.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                    stampFrame = stamp.framePosition
                    stampNs = stamp.nanoTime
                } else if (stampFrame < 0) {
                    // No stamps on this phone: the frames just read ended about now.
                    stampFrame = total + n
                    stampNs = now
                }
                val p = sound.position(now)
                if (!p.isNaN()) { clockNs += now; clockMs += p.toFloat() }
                if (sound.failed) { note("The game's own player couldn't play this song, so there is nothing to measure.", true); return }

                var i = 0
                while (i < n) {
                    val take = minOf(n - i, chunkFrames - filled)
                    for (k in 0 until take) chunk[filled + k] = buf[i + k] / 32768f
                    filled += take
                    i += take
                    if (filled == chunkFrames) {
                        report(analysis, chunk, chunkStart, rate, stampFrame, stampNs, clockNs, clockMs)
                        chunkStart += chunkFrames
                        filled = 0
                    }
                }
                total += n
                if (sound.ended(now)) break
            }
            note("Finished.", true)
        } catch (e: Exception) {
            note("The check stopped: ${e.message ?: e.javaClass.simpleName}", true)
        } finally {
            running = false
            try { rec?.stop() } catch (_: Exception) {}
            try { rec?.release() } catch (_: Exception) {}
            sound?.release()
        }
    }

    private fun report(
        analysis: Analysis, chunk: FloatArray, chunkStart: Long, rate: Int,
        stampFrame: Long, stampNs: Long, clockNs: List<Long>, clockMs: List<Float>,
    ) {
        val heard = AudioAnalyzer(rate).also { it.feed(chunk, chunk.size) }.finish()
        val env = heard.flux[0]
        var at = 0
        val pos = FloatArray(env.size) { k ->
            // When the middle of this step of the recording was in the air, and where the game's clock stood then.
            val frame = chunkStart + k.toLong() * AudioAnalyzer.HOP + AudioAnalyzer.FRAME / 2
            val ns = stampNs + (frame - stampFrame) * 1_000_000_000L / rate
            while (at + 1 < clockNs.size && clockNs[at + 1] <= ns) at++
            if (clockNs.isEmpty() || ns < clockNs[0] || at + 1 >= clockNs.size) Float.NaN
            else {
                val f = (ns - clockNs[at]).toFloat() / (clockNs[at + 1] - clockNs[at]).coerceAtLeast(1)
                clockMs[at] + (clockMs[at + 1] - clockMs[at]) * f
            }
        }
        val known = pos.filter { !it.isNaN() }
        if (known.size < 200 || known.average() < 0) return          // still in the silence before the song
        val found = MicMath.delay(analysis, env, pos)
        val window = Window(known[known.size / 2].toInt(), found?.get(0))
        main.post { onWindow?.invoke(window) }
    }

    companion object {
        /** What the windows add up to, as text for the screen and for sharing. */
        fun summary(windows: List<Window>): String {
            val good = windows.filter { it.delayMs != null }
            if (good.size < 3) return "Not enough clear stretches to measure yet (${good.size}). Turn the volume up, or hold the earbud closer to the microphone."
            val d = good.map { it.delayMs!! }.sorted()
            val middle = d[d.size / 2]
            val third = good.size / 3
            val early = good.take(maxOf(1, third)).map { it.delayMs!! }.sorted().let { it[it.size / 2] }
            val late = good.takeLast(maxOf(1, third)).map { it.delayMs!! }.sorted().let { it[it.size / 2] }
            val drift = late - early
            return "The sound comes out ${Math.round(middle)} ms after the game's clock says (start of the song ${Math.round(early)}, end ${Math.round(late)}). " +
                (if (abs(drift) < 12) "It held steady through the song: no drift." else "It moved by ${Math.round(drift)} ms over the song.")
        }

        fun suggestion(windows: List<Window>): Int? {
            val d = windows.mapNotNull { it.delayMs }.sorted()
            return if (d.size < 3) null else (Math.round(d[d.size / 2] / 5f) * 5).coerceIn(-300, 400)
        }
    }
}

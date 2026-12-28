package com.cobrakeys.app

import com.cobrakeys.app.level.Analysis
import com.cobrakeys.app.level.AudioAnalyzer
import com.cobrakeys.app.level.LevelGenerator
import com.cobrakeys.app.level.Levels
import com.cobrakeys.app.level.Theme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * Writes made-up songs and the levels this app builds from them into app/build/parity/, so the web
 * version's level maker (docs/levels.js) can be checked against them: node docs/tools/parity.js
 */
class ParityFixtureTest {
    private val sr = 22050

    private fun analyze(samples: FloatArray) = AudioAnalyzer(sr).also {
        var i = 0
        val chunk = FloatArray(4096)
        while (i < samples.size) {
            val n = minOf(4096, samples.size - i)
            System.arraycopy(samples, i, chunk, 0, n)
            it.feed(chunk, n)
            i += n
        }
    }.finish()

    /** A plucked note: [hz] with two overtones, dying away at [decay] per second, for [lenMs]. */
    private fun pluck(out: FloatArray, atMs: Double, hz: Double, amp: Double, decay: Double, lenMs: Int, attackSamples: Int = 40) {
        val start = (atMs * sr / 1000.0).toInt()
        val len = lenMs * sr / 1000
        for (i in 0 until len) {
            if (start + i >= out.size) break
            if (start + i < 0) continue
            val s = i.toDouble() / sr
            val attack = if (i < attackSamples) i.toDouble() / attackSamples else 1.0
            out[start + i] += (amp * attack * exp(-s * decay) *
                (sin(2 * PI * hz * s) + 0.4 * sin(4 * PI * hz * s) + 0.2 * sin(6 * PI * hz * s))).toFloat()
        }
    }

    /** A drum-like thump: a low tone falling in pitch plus a burst of (always the same) noise. */
    private fun thump(out: FloatArray, atMs: Double, amp: Double, seed: Int) {
        val start = (atMs * sr / 1000.0).toInt()
        var x = seed * 2654435761L.toInt() + 12345
        for (i in 0 until sr / 8) {
            if (start + i >= out.size) break
            val s = i.toDouble() / sr
            x = x * 1103515245 + 12345
            val noise = ((x ushr 16) and 0x7fff) / 16384.0 - 1.0
            out[start + i] += (amp * (exp(-s * 30) * sin(2 * PI * (90.0 - 200.0 * s) * s) + 0.35 * exp(-s * 60) * noise)).toFloat()
        }
    }

    private fun note(semis: Int) = 220.0 * 2.0.pow(semis / 12.0)

    /** (a) Steady at 120 beats a minute: a repeated four-beat bar, pitch hops, quick runs up and down, long ringing notes. */
    private fun song1(): FloatArray {
        val out = FloatArray(52 * sr)
        val beat = 500.0
        val tune = intArrayOf(0, 7, 3, 10, 5, 12, 8, 2)
        var bar = 0
        var t = 600.0
        while (t + 4 * beat < 51000) {
            when (bar % 6) {
                3 -> {
                    // A quick run of seven notes, up one time and down the next, then a rest.
                    val up = (bar / 6) % 2 == 0
                    for (k in 0 until 7) pluck(out, t + k * 110.0, note(if (up) k * 3 else 20 - k * 3), 0.5, 14.0, 300)
                    pluck(out, t + 2 * beat, note(5), 0.6, 6.0, 500)
                    pluck(out, t + 3 * beat, note(9), 0.6, 6.0, 500)
                }
                5 -> {
                    // One long note that rings for nearly the whole bar.
                    pluck(out, t, note(tune[(bar / 6) % 8] + 12), 0.7, 0.25, 1900, 400)
                }
                else -> for (b in 0 until 4) {
                    pluck(out, t + b * beat, note(tune[(b * 3 + (bar % 2) * 2) % 8]), 0.6, 7.0, 500)
                    if (b % 2 == 1) pluck(out, t + b * beat + beat / 2, note(tune[(b + 5) % 8] + 12), 0.3, 9.0, 300)
                    if (bar % 6 == 2 && b == 3) pluck(out, t + b * beat + beat / 4, note(15), 0.25, 12.0, 200)
                }
            }
            if (bar % 6 != 5) thump(out, t, 0.5, bar)
            t += 4 * beat
            bar++
        }
        return out
    }

    /** (b) Changes speed partway (100 then 138 beats a minute), has faint notes, and ends on one dying, wavering chord. */
    private fun song2(): FloatArray {
        val out = FloatArray(46 * sr)
        var t = 400.0
        var k = 0
        while (t < 38500) {
            val beat = if (t < 20000) 600.0 else 60000.0 / 138.0
            val semis = intArrayOf(0, 4, 7, 12, 9, 5, 2, 11, 14, 7)[k % 10]
            pluck(out, t, note(semis), if (k % 4 == 0) 0.7 else 0.5, 6.5, 450)
            if (k % 4 == 0) thump(out, t, 0.45, k)
            // Faint notes between the beats, some very faint.
            if (k % 3 == 1) pluck(out, t + beat / 2, note(semis + 7), 0.05, 10.0, 250)
            if (k % 5 == 2) pluck(out, t + beat * 0.75, note(semis + 16), 0.02, 10.0, 200)
            if (k % 7 == 3) pluck(out, t + beat / 3, note(semis + 3), 0.12, 9.0, 250)
            // A short falling run now and then.
            if (k % 16 == 13) for (r in 1..4) pluck(out, t + r * beat / 5, note(19 - r * 4), 0.4, 15.0, 220)
            t += beat
            k++
        }
        // The last chord: three notes that ring on and waver as they fade.
        val start = (39200.0 * sr / 1000).toInt()
        for (i in 0 until 6 * sr) {
            if (start + i >= out.size) break
            val s = i.toDouble() / sr
            val waver = 1.0 + 0.3 * sin(2 * PI * 5.3 * s)
            val attack = if (i < 60) i / 60.0 else 1.0
            out[start + i] += (0.5 * attack * exp(-s * 0.9) * waver *
                (sin(2 * PI * note(0) * s) + 0.8 * sin(2 * PI * note(4) * s) + 0.7 * sin(2 * PI * note(7) * s))).toFloat()
        }
        return out
    }

    /** (c) Dense, three beats to the bar at 150 beats a minute, with stretches of notes 60 to 120 ms apart. */
    private fun song3(): FloatArray {
        val out = FloatArray(56 * sr)
        val beat = 400.0
        var bar = 0
        var t = 500.0
        while (t + 3 * beat < 55200) {
            // The first beat of each bar leans hard.
            thump(out, t, 0.8, bar)
            pluck(out, t, note(intArrayOf(0, 5, 7, 3)[bar % 4]), 0.7, 7.0, 400)
            if (bar % 8 != 7) {
                pluck(out, t + beat, note(intArrayOf(12, 9, 14, 10)[bar % 4]), 0.4, 9.0, 350)
                pluck(out, t + 2 * beat, note(intArrayOf(7, 12, 4, 15)[bar % 4]), 0.4, 9.0, 350)
            }
            when (bar % 8) {
                1, 5 -> {
                    // Sixteenths (100 ms apart) through the bar, wandering in pitch.
                    for (r in 0 until 12) if (r % 4 != 0) pluck(out, t + r * 100.0, note(12 + ((r * 7 + bar) % 11)), 0.3, 18.0, 180)
                }
                2 -> {
                    // A very quick climb, 60 to 120 ms apart.
                    var at = t + beat + 60
                    for (r in 0 until 8) {
                        pluck(out, at, note(2 + r * 2), 0.45, 20.0, 160)
                        at += 60 + (r % 3) * 30
                    }
                }
                6 -> {
                    // A quick fall, 90 ms apart.
                    for (r in 0 until 6) pluck(out, t + 2 * beat + 40 + r * 90.0, note(22 - r * 3), 0.45, 18.0, 180)
                }
                7 -> {
                    // A long note over the bar.
                    pluck(out, t + beat, note(19), 0.6, 0.3, 780, 400)
                }
                else -> pluck(out, t + beat * 1.5, note(17), 0.25, 12.0, 200)
            }
            t += 3 * beat
            bar++
        }
        return out
    }

    /**
     * (d) Fast drum and bass at 174 beats a minute: kick on one, snare on two, kick again half a beat before
     * four, snare on four, with a tick on every half beat. The drums come round every beat and a half as
     * well, which once fooled the level maker into a beat at two thirds of the speed (116).
     */
    private fun song4(): FloatArray {
        val out = FloatArray(50 * sr)
        val beat = 60000.0 / 174.0
        val tune = intArrayOf(0, 7, 3, 10, 5, 12, 8, 2)
        var bar = 0
        var t = 500.0
        while (t + 4 * beat < 49000) {
            thump(out, t, 0.8, bar)
            pluck(out, t + beat, note(24), 0.6, 25.0, 150)
            thump(out, t + 2.5 * beat, 0.7, bar + 1)
            pluck(out, t + 3 * beat, note(24), 0.6, 25.0, 150)
            for (h in 0 until 8) pluck(out, t + h * beat / 2, note(36 + h % 3), 0.15, 30.0, 80)
            // A bass note under the bar and another a beat and a half in.
            pluck(out, t, note(tune[bar % 8] - 12), 0.4, 3.0, 600)
            pluck(out, t + 1.5 * beat, note(tune[(bar + 2) % 8] - 12), 0.35, 4.0, 400)
            t += 4 * beat
            bar++
        }
        return out
    }

    /** A note that is held: [hz] with two overtones at nearly the same loudness for [lenMs], then gone within 80 ms. */
    private fun tone(out: FloatArray, atMs: Double, hz: Double, amp: Double, lenMs: Int, fadeInMs: Int = 5) {
        val start = (atMs * sr / 1000.0).toInt()
        val len = lenMs * sr / 1000
        val release = sr * 8 / 100
        val attack = fadeInMs * sr / 1000
        for (i in 0 until len + release) {
            if (start + i >= out.size) break
            val s = i.toDouble() / sr
            val env = minOf(1.0, i.toDouble() / attack) * exp(-s * 0.2) * (if (i > len) 1.0 - (i - len).toDouble() / release else 1.0)
            out[start + i] += (amp * env * (sin(2 * PI * hz * s) + 0.4 * sin(4 * PI * hz * s) + 0.2 * sin(6 * PI * hz * s))).toFloat()
        }
    }

    /** One held note of song 5: when it starts, how long it really sounds, and what goes on around it. */
    private class Held(val at: Int, val len: Int, val kind: String)

    /**
     * (e) Held notes of known lengths, one every four seconds, each stopping well before the next:
     * "plain" with silence after it; "drums" struck together with a loud drum hit, with drum hits going on
     * after the note has stopped; "second" with another instrument swelling in during the note and
     * playing on for long after it. Three faint short notes fill the end of every four seconds.
     */
    private fun song5(): Pair<FloatArray, List<Held>> {
        val out = FloatArray(50 * sr)
        val held = ArrayList<Held>()
        val kinds = listOf("plain", "drums", "second")
        val lens = intArrayOf(1200, 1100, 2000, 1000, 1900, 1400, 1500, 1300, 1000, 1700, 1600, 1200)
        val semis = intArrayOf(0, 7, 3, 10, 5, 12, 8, 16, 14, 4, 9, 6)
        for (p in 0 until 12) {
            val at = 1000 + p * 4000
            val kind = kinds[p % 3]
            val hz = note(semis[p])
            tone(out, at.toDouble(), hz, 0.5, lens[p])
            if (kind == "drums") {
                thump(out, at.toDouble(), 1.0, p)
                var d = at + lens[p] + 400
                while (d < at + 3300) { thump(out, d.toDouble(), 0.25, p + d); d += 500 }
            }
            // The second instrument sits between the note's overtones, so the two never share a pitch.
            if (kind == "second") tone(out, at + 400.0, hz * 2.6697, 0.45, 2700, 400)
            for (q in 0 until 3) tone(out, at + 3300.0 + q * 200, note(24 + q * 2), 0.12, 90)
            held += Held(at, lens[p], kind)
        }
        return Pair(out, held)
    }

    private fun writeFloats(file: File, vararg arrays: FloatArray) {
        val buf = ByteBuffer.allocate(arrays.sumOf { it.size } * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (a in arrays) for (v in a) buf.putFloat(v)
        file.writeBytes(buf.array())
    }

    private fun build(n: Int, audio: FloatArray, dir: File): Analysis {
        val durationMs = (audio.size * 1000L / sr).toInt()
        val a = analyze(audio)
        // The same way Library.levels() builds a song's level file.
        val made = Levels.make(a, durationMs)
        val beats = LevelGenerator.beats(a)
        val text = Levels.encode(made, beats, LevelGenerator.bar(a, beats), Theme.fromText("Song $n|Artist|id$n"))
        writeFloats(File(dir, "song$n.f32"), audio)
        File(dir, "song$n.json").writeText(
            JSONObject().put("durationMs", durationMs).put("themeText", "Song $n|Artist|id$n")
                .put("tempo", LevelGenerator.tempo(a).toDouble()).put("levelsText", text).toString()
        )
        val doc = JSONObject(text)
        val levels = doc.getJSONObject("levels")
        val sb = StringBuilder("song$n: ${durationMs} ms, tempo ${LevelGenerator.tempo(a)}, ${beats.size} beats, bar ${doc.getJSONArray("bar")}, theme ${doc.getJSONArray("theme")}")
        for (d in listOf("EASY", "NORMAL", "HARD", "EXPERT")) {
            val arr = levels.getJSONArray(d)
            var holds = 0
            var slides = 0
            for (i in 0 until arr.length()) {
                val t = arr.getJSONArray(i)
                if (t.length() > 3) slides++ else if (t.getInt(2) > 0) holds++
            }
            sb.append("\n   $d: ${arr.length()} tiles, $holds holds, $slides slides")
        }
        println(sb)
        return a
    }

    @Test
    fun writesSongsAndTheirLevels() {
        val dir = File("build/parity")
        dir.mkdirs()
        val first = build(1, song1(), dir)
        build(2, song2(), dir)
        build(3, song3(), dir)
        // The fourth song's beat must come out at its real speed, not at two thirds of it.
        val fast = LevelGenerator.beats(build(4, song4(), dir))
        assertEquals(60000f / 174f, (fast.last() - fast.first()) / (fast.size - 1), 5f)
        build(5, song5().first, dir)
        // What the analyzer heard in the first song, to check the web version's analyzer on its own:
        // a small text file with the sizes, and the numbers themselves (flux 0..2, bright 0..2, energy).
        File(dir, "song1.analysis.json").writeText(
            JSONObject().put("hopMs", first.hopMs.toDouble()).put("size", first.size)
                .put("order", JSONArray(listOf("flux0", "flux1", "flux2", "bright0", "bright1", "bright2", "energy"))).toString()
        )
        writeFloats(File(dir, "song1.analysis.f32"), first.flux[0], first.flux[1], first.flux[2], first.bright[0], first.bright[1], first.bright[2], first.energy)
        // Theme check values for a few awkward names (non-ASCII, empty).
        val themes = JSONObject()
        for (s in listOf("", "a", "Song|Artist|id", "Ünïcødé 歌|アーティスト|😀", "The quick brown fox jumps over the lazy dog|x|0123456789")) {
            val th = Theme.fromText(s)
            themes.put(s, JSONArray().put(th[0]).put(th[1]))
        }
        File(dir, "themes.json").writeText(themes.toString())
        assertTrue(File(dir, "song3.json").length() > 0)
    }

    /** How long the analyzer says the note that starts at [atMs] goes on sounding, in ms. */
    private fun followed(a: Analysis, atMs: Int): Int {
        val middle = ((atMs * sr / 1000.0 - AudioAnalyzer.FRAME / 2) / AudioAnalyzer.HOP).toInt()
        var steps = 0f
        for (f in middle - 3..middle + 3) steps = maxOf(steps, -a.ring[f] - 1f)
        return (steps * a.hopMs).toInt()
    }

    /**
     * A hold lasts as long as the note that started it, not as long as the music around it stays loud.
     * Before notes were followed, song 5's "second" notes were all held for the full 2400 ms (the other
     * instrument kept the music loud), and its "drums" notes were not held at all (the drum hit made the
     * start so loud that the note seemed to have died at once).
     */
    @Test
    fun holdsEndWhereTheirNotesEnd() {
        val (audio, held) = song5()
        val a = analyze(audio)
        // The note's 80 ms of dying away counts as sounding, hence "a little over".
        for (h in held) assertEquals("${h.kind} note at ${h.at} ms, followed", h.len + 60f, followed(a, h.at).toFloat(), 90f)
        val levels = Levels.make(a, audio.size * 1000 / sr)
        for ((d, notes) in levels) {
            val got = held.map { h -> notes.firstOrNull { kotlin.math.abs(it.t - h.at) <= 40 } }
            println("$d: " + held.indices.joinToString("  ") { "${held[it].kind} ${held[it].len}: ${got[it]?.hold ?: "no tile"}" })
            // No hold outlasts its note or stops far short of it, on any difficulty.
            for ((i, n) in got.withIndex()) if (n != null && n.hold > 0) assertEquals("$d ${held[i].kind} at ${held[i].at}", held[i].len + 60f, n.hold.toFloat(), 90f)
            // The notes struck together with a loud drum hit are held, on every difficulty.
            for ((i, n) in got.withIndex()) if (held[i].kind == "drums") assertTrue("$d drums at ${held[i].at}", n != null && n.hold > 0)
            // Expert holds every one of them.
            if (d == com.cobrakeys.app.level.Difficulty.EXPERT) for ((i, n) in got.withIndex()) assertTrue("$d ${held[i].kind} at ${held[i].at}", n != null && n.hold > 0)
        }

        // Loud drums all the way under the notes (a hit every quarter of a second): each note is still
        // followed to its own end. (No difficulty makes holds of these: every drum hit is a tile, and a hold
        // ends before the next tile.)
        val busy = FloatArray(20 * sr)
        val under = listOf(Held(2000, 1200, ""), Held(8000, 1800, ""), Held(14000, 900, ""))
        for ((i, h) in under.withIndex()) tone(busy, h.at.toDouble(), note(intArrayOf(3, 10, 7)[i]), 0.5, h.len)
        var d = 100
        var k = 0
        while (d < 19500) { thump(busy, d.toDouble(), 1.0, k); d += 250; k++ }
        val b = analyze(busy)
        for (h in under) assertEquals("under drums, note at ${h.at} ms, followed", h.len + 60f, followed(b, h.at).toFloat(), 90f)
    }
}

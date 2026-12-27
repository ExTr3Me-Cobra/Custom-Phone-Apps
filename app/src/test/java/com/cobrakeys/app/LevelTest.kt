package com.cobrakeys.app

import com.cobrakeys.app.game.GameEngine
import com.cobrakeys.app.game.Tile
import com.cobrakeys.app.level.AudioAnalyzer
import com.cobrakeys.app.level.Difficulty
import com.cobrakeys.app.level.LevelGenerator
import com.cobrakeys.app.level.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.exp
import kotlin.math.sin

class LevelTest {
    private val sr = 22050

    /** A plucked note every half second (120 beats a minute), each at a different pitch. */
    private fun plucks(seconds: Int, everyMs: Int): Pair<FloatArray, List<Int>> {
        val out = FloatArray(seconds * sr)
        val times = ArrayList<Int>()
        var t = 500
        var k = 0
        while (t < seconds * 1000 - 600) {
            times += t
            val start = t * sr / 1000
            val hz = 220.0 * Math.pow(2.0, ((k * 5) % 12) / 12.0)
            for (i in 0 until sr / 2) {
                if (start + i >= out.size) break
                val s = i.toDouble() / sr
                out[start + i] += (0.6 * exp(-s * 7) * (sin(2 * PI * hz * s) + 0.4 * sin(4 * PI * hz * s))).toFloat()
            }
            t += everyMs
            k++
        }
        return out to times
    }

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

    @Test
    fun findsEveryNoteAtTheRightTime() {
        val (audio, times) = plucks(30, 500)
        val a = analyze(audio)
        val notes = LevelGenerator.generate(a, Difficulty.NORMAL, 30000)
        println("tempo ${LevelGenerator.tempo(a)}, ${notes.size} notes for ${times.size} plucks")
        var worst = 0
        var sum = 0
        for (t in times) {
            val nearest = notes.minBy { abs(it.t - t) }
            val off = nearest.t - t
            sum += off
            worst = maxOf(worst, abs(off))
        }
        println("average offset ${sum.toFloat() / times.size} ms, worst $worst ms")
        assertTrue("worst offset $worst", worst <= 25)
        assertTrue("average offset", abs(sum.toFloat() / times.size) <= 8)
        assertTrue(abs(notes.size - times.size) <= 2)
        assertEquals(120f, LevelGenerator.tempo(a), 2f)
        assertTrue(notes.all { it.lane in 0..3 })
        assertTrue("uses several lanes", notes.map { it.lane }.toSet().size >= 3)
    }

    /** A band at an awkward speed (104.3 beats a minute), with quieter notes between the beats and one late singer. */
    @Test
    fun tilesLandOnTheBeat() {
        val beat = 60000.0 / 104.3
        val seconds = 60
        val audio = FloatArray(seconds * sr)
        val real = ArrayList<Double>()
        fun pluck(at: Double, loud: Float, hz: Double) {
            val start = (at * sr / 1000).toInt()
            for (i in 0 until sr / 5) {
                if (start + i >= audio.size) break
                audio[start + i] += loud * (Math.sin(2 * Math.PI * hz * i / sr) * Math.exp(-i / (sr * 0.05))).toFloat()
            }
        }
        var k = 0
        while ((k + 1) * beat < seconds * 1000 - 500) {
            val t = 300 + k * beat
            pluck(t, 0.8f, 220.0); real += t
            if (k % 2 == 1) { pluck(t + beat / 2, 0.5f, 440.0); real += t + beat / 2 }
            k++
        }
        val late = 300 + 20 * beat + beat * 0.36          // well off any even step: must stay where it is
        pluck(late, 0.7f, 660.0)
        val a = analyze(audio)
        val beats = LevelGenerator.beats(a)
        val spacing = (1 until beats.size).map { beats[it] - beats[it - 1] }
        println("beats: ${beats.size}, spacing ${spacing.min()}..${spacing.max()} ms (real ${"%.2f".format(beat)})")
        assertTrue(spacing.all { abs(it - beat) < 3 })
        val notes = LevelGenerator.generate(a, Difficulty.HARD, seconds * 1000).map { it.t }.distinct()
        val off = notes.filter { abs(it - late) > 60 }.map { t -> real.minOf { abs(it - t) } }
        println("tiles ${notes.size}, off the real note by: average ${"%.1f".format(off.average())} ms, worst ${"%.1f".format(off.max())} ms")
        // (A tile left where its sound was heard is timed to the nearest 12 ms step, so up to 6 ms off.)
        assertTrue(off.average() <= 2.5)
        assertTrue(off.max() <= 7.0)
        assertTrue(notes.any { abs(it - late) <= 12 })
    }

    /** A steady beat with louder sounds scattered between the beats: Easy must walk the beat, not chase the loud ones. */
    @Test
    fun easyAndNormalFollowTheMainBeat() {
        val beat = 500.0
        val seconds = 40
        val audio = FloatArray(seconds * sr)
        fun pluck(at: Double, loud: Float, hz: Double) {
            val start = (at * sr / 1000).toInt()
            for (i in 0 until sr / 6) {
                if (start + i >= audio.size) break
                audio[start + i] += loud * (Math.sin(2 * Math.PI * hz * i / sr) * Math.exp(-i / (sr * 0.04))).toFloat()
            }
        }
        val onBeat = ArrayList<Double>()
        val half = ArrayList<Double>()
        var k = 0
        while (300 + (k + 1) * beat < seconds * 1000 - 600) {
            val t = 300 + k * beat
            pluck(t, 0.6f, 180.0); onBeat += t
            pluck(t + beat / 2, 0.45f, 300.0); half += t + beat / 2
            if (k % 3 != 0) pluck(t + beat * (if (k % 2 == 0) 0.25 else 0.75), 0.9f, 900.0)   // loud, between beats
            k++
        }
        val a = analyze(audio)
        fun share(notes: List<Note>, real: List<Double>) = notes.count { n -> real.any { abs(it - n.t) <= 25 } } * 100 / max(1, notes.size)
        val easy = LevelGenerator.generate(a, Difficulty.EASY, seconds * 1000)
        val normal = LevelGenerator.generate(a, Difficulty.NORMAL, seconds * 1000)
        val hard = LevelGenerator.generate(a, Difficulty.HARD, seconds * 1000)
        println("easy ${easy.size} tiles, ${share(easy, onBeat)}% on the beat; normal ${normal.size} tiles, " +
            "${share(normal, onBeat + half)}% on beats and half beats; hard ${hard.size} tiles; ${onBeat.size} beats")
        assertTrue(share(easy, onBeat) >= 90)
        assertTrue(abs(easy.size - onBeat.size) <= 4)
        assertTrue(share(normal, onBeat + half) >= 90)
        assertTrue(hard.size > easy.size)
    }

    /**
     * A tune made of phrase A (twice), phrase B, then A again, with long ringing notes and light ticks over them.
     * The A bars must get the same keys each time; no two tiles down together may share a hand; Expert must
     * hold the ringing notes.
     */
    @Test
    fun repeatsKeepTheirKeysAndHandsStayApart() {
        val beat = 500.0
        val bars = 16
        val seconds = (bars * 4 * beat / 1000).toInt() + 3
        val audio = FloatArray(seconds * sr)
        fun note(at: Double, loud: Float, hz: Double, ringMs: Double) {
            val start = (at * sr / 1000).toInt()
            val len = (ringMs * 4 * sr / 1000).toInt()
            for (i in 0 until len) {
                if (start + i >= audio.size) break
                audio[start + i] += loud * (Math.sin(2 * Math.PI * hz * i / sr) * Math.exp(-i / (sr * ringMs / 1000))).toFloat()
            }
        }
        // Steps are quarters of a beat. Phrase A and B: (step, pitch).
        val phraseA = listOf(0 to 220.0, 2 to 330.0, 4 to 440.0, 6 to 330.0, 8 to 660.0, 10 to 440.0, 12 to 330.0, 14 to 220.0)
        val phraseB = listOf(0 to 660.0, 3 to 550.0, 4 to 440.0, 7 to 330.0, 8 to 220.0, 11 to 330.0, 12 to 440.0, 15 to 550.0)
        val kinds = "AAABAAABAALLAAAB"                   // L = a long ringing note with quiet ticks over it
        val startOf = { bar: Int -> 400 + bar * 4 * beat }
        for (bar in 0 until bars) when (kinds[bar]) {
            'L' -> {
                note(startOf(bar), 0.8f, 330.0, 900.0)
                for (st in listOf(4, 6, 8, 10)) note(startOf(bar) + st * beat / 4, 0.12f, 3000.0, 15.0)
            }
            else -> for ((st, hz) in if (kinds[bar] == 'A') phraseA else phraseB) note(startOf(bar) + st * beat / 4, 0.6f, hz, 60.0)
        }
        val a = analyze(audio)
        for (d in Difficulty.entries) {
            val notes = LevelGenerator.generate(a, d, seconds * 1000)
            fun barLanes(bar: Int) = notes.filter { it.t >= startOf(bar) - 30 && it.t < startOf(bar + 1) - 30 }
                .map { Math.round((it.t - startOf(bar)) / (beat / 4)).toInt() to it.lane }
            val firstA = barLanes(1)                     // bar 0 may be cut differently at the very start
            // "The same keys": every tile the two bars both have is in the same lane (a bar may lack a tile
            // the other has, when the music just before it differs), and they share most of their tiles.
            fun sameKeys(x: List<Pair<Int, Int>>, y: List<Pair<Int, Int>>): Boolean {
                val shared = x.map { it.first }.toSet().intersect(y.map { it.first }.toSet())
                val steps = max(x.map { it.first }.toSet().size, y.map { it.first }.toSet().size)
                return shared.size >= steps - 1 && x.filter { it.first in shared } == y.filter { it.first in shared }
            }
            val sameAs = (2 until bars).filter { kinds[it] == 'A' }.count { sameKeys(barLanes(it), firstA) }
            val ofA = (2 until bars).count { kinds[it] == 'A' }
            // Hands: any two tiles down within 100 ms of each other, or one during another's hold, are on different hands.
            var clash = 0
            for (x in notes.indices) for (y in x + 1 until notes.size) {
                val p = notes[x]; val q = notes[y]
                if (q.t > p.t + p.hold + 100) break
                if (q.t < p.t + max(p.hold, 100) && p.lane / 2 == q.lane / 2) clash++
            }
            // Two tiles at once only open or close a sequence (a run of tiles without a pause).
            val moments = notes.map { it.t }.distinct().sorted()
            val between = moments.zipWithNext { x, y -> y - x }.sorted()
            val pause = max(350, between[between.size / 2] * 2)
            val pairs = moments.filter { m -> notes.count { it.t == m } > 1 }
            val midRun = pairs.count { m ->
                val k = moments.indexOf(m)
                val opens = k == 0 || m - moments[k - 1] >= pause
                val closes = k == moments.size - 1 || moments[k + 1] - m >= pause
                !opens && !closes
            }
            println("$d: two-at-once ${pairs.size}, of them in the middle of a sequence $midRun")
            assertEquals(0, midRun)
            assertTrue(pairs.isEmpty())
            val holds = notes.count { it.hold > 0 }
            println("$d: ${notes.size} tiles, A bars with the same keys as the first: $sameAs of $ofA, same-hand clashes $clash, holds $holds, keys of an A bar $firstA")
            assertEquals(0, clash)
            assertTrue(sameAs >= ofA - 1)
            // The long ringing notes are held on Expert; the short notes of the A and B bars never are.
            if (d == Difficulty.EXPERT) assertTrue(holds >= 1)
            assertEquals(0, notes.count { n -> n.hold > 0 && (0 until bars).any { kinds[it] != 'L' && n.t >= startOf(it) - 30 && n.t < startOf(it + 1) - 30 } && n.t > startOf(1) })
        }
    }

    /** A song that speeds up from 100 to 150 beats a minute: tiles and beat lines must stay on the notes all the way. */
    @Test
    fun tilesStayOnTheNotesWhenTheTempoChanges() {
        val seconds = 90
        val audio = FloatArray(seconds * sr)
        val beatsReal = ArrayList<Double>()
        val real = ArrayList<Double>()
        fun pluck(at: Double, loud: Float, hz: Double) {
            val start = (at * sr / 1000).toInt()
            for (i in 0 until sr / 5) {
                if (start + i >= audio.size) break
                audio[start + i] += loud * (Math.sin(2 * Math.PI * hz * i / sr) * Math.exp(-i / (sr * 0.05))).toFloat()
            }
        }
        var t = 400.0
        while (t < seconds * 1000 - 800) {
            val bpm = if (t < 30000) 100.0 else if (t < 60000) 100.0 + 50.0 * (t - 30000) / 30000 else 150.0
            val beat = 60000.0 / bpm
            pluck(t, 0.8f, 220.0); real += t; beatsReal += t
            pluck(t + beat / 2, 0.5f, 440.0); real += t + beat / 2
            t += beat
        }
        val a = analyze(audio)
        val beats = LevelGenerator.beats(a)
        for (d in listOf(Difficulty.NORMAL, Difficulty.EXPERT)) {
            val notes = LevelGenerator.generate(a, d, seconds * 1000).map { it.t }.distinct()
            for (third in 0..2) {
                val part = notes.filter { it >= third * 30000 && it < (third + 1) * 30000 }
                val errs = part.map { n -> real.minByOrNull { abs(it - n) }!!.let { n - it } }
                val lines = beats.filter { it >= third * 30000 && it < (third + 1) * 30000 }
                val onLine = lines.count { b -> real.any { abs(it - b) <= 20 } }
                println("$d part ${third + 1}: ${part.size} tiles, off by average ${"%.1f".format(errs.average())} ms, worst ${"%.0f".format(errs.maxOf { abs(it) })} ms; " +
                    "beat lines on a note: $onLine of ${lines.size}")
                assertTrue(abs(errs.average()) <= 3.0)
                assertTrue(errs.maxOf { abs(it) } <= 10.0)
            }
        }
    }

    /** A song that ends on a big chord left to ring and die away, with a little hiss: nothing to tap once it has been struck. */
    @Test
    fun noTilesWhileTheLastChordDiesAway() {
        val seconds = 40
        val audio = FloatArray(seconds * sr)
        val rnd = java.util.Random(7)
        fun tone(at: Double, loud: Float, hz: Double, ringS: Double, lengthS: Double) {
            val start = (at * sr / 1000).toInt()
            for (i in 0 until (sr * lengthS).toInt()) {
                if (start + i >= audio.size) break
                audio[start + i] += loud * (Math.sin(2 * Math.PI * hz * i / sr) * Math.exp(-i / (sr * ringS))).toFloat()
            }
        }
        var t = 500.0
        var k = 0
        while (t < 30000) { tone(t, 0.5f, 220.0 * Math.pow(2.0, ((k * 5) % 12) / 12.0), 0.08, 0.4); t += 250; k++ }
        val last = 30250.0
        // The chord: strings a little out of tune with each other, so the dying sound throbs.
        for (hz in doubleArrayOf(110.0, 110.7, 164.8, 165.9, 220.0, 221.3, 277.2, 279.0, 329.6, 331.5, 440.0, 443.1)) tone(last, 0.16f, hz, 2.5, 9.0)
        for (i in audio.indices) audio[i] += (rnd.nextGaussian() * 0.002).toFloat()
        val a = analyze(audio)
        for (d in Difficulty.entries) {
            val notes = LevelGenerator.generate(a, d, seconds * 1000)
            val after = notes.filter { it.t > last + 120 }
            println("$d: ${notes.size} tiles, after the last chord was struck: ${after.size} ${after.map { it.t - last.toInt() }}")
            assertTrue(notes.any { abs(it.t - last) <= 40 })
            assertEquals(0, after.size)
        }
    }

    /** The microphone check's sums: a noisy, muffled, late copy of a song must be found to be exactly that late. */
    @Test
    fun microphoneCheckFindsTheRealDelay() {
        // A tune with an uneven rhythm, as real music has (a dead-even one would fit at many delays alike).
        val rnd = java.util.Random(3)
        val audio = FloatArray(40 * sr)
        var at = 400
        while (at < 39000) {
            val start = at * sr / 1000
            val hz = 180.0 + rnd.nextInt(8) * 55
            val loud = 0.3f + rnd.nextFloat() * 0.5f
            for (i in 0 until sr / 4) if (start + i < audio.size) audio[start + i] += loud * (sin(2 * PI * hz * i / sr) * exp(-i / (sr * 0.06))).toFloat()
            at += intArrayOf(150, 300, 300, 450, 600)[rnd.nextInt(5)]
        }
        val song = analyze(audio)
        for (lateMs in listOf(-120, 0, 185, 430)) {
            // What a microphone would pick up from 12 s to 22 s: quieter, hissy, a little muffled.
            val from = 12 * sr
            val heard = FloatArray(10 * sr)
            var smooth = 0f
            for (i in heard.indices) {
                val src = from + i - lateMs * sr / 1000
                smooth += 0.35f * ((if (src in audio.indices) audio[src] else 0f) - smooth)
                heard[i] = 0.3f * smooth + (rnd.nextGaussian() * 0.01).toFloat()
            }
            val rec = analyze(heard)
            val half = rec.hopMs * 2
            val pos = FloatArray(rec.size) { 12000f + it * rec.hopMs + half }
            val found = com.cobrakeys.app.game.MicMath.delay(song, rec.flux[0], pos)
            println("really $lateMs ms late: measured ${found?.get(0)} (sureness ${found?.get(1)})")
            assertTrue(found != null && abs(found[0] - lateMs) <= 4f)
        }
        // Silence in the room: no answer, not a made-up one.
        val hiss = FloatArray(10 * sr) { (rnd.nextGaussian() * 0.01).toFloat() }
        val quiet = analyze(hiss)
        assertEquals(null, com.cobrakeys.app.game.MicMath.delay(song, quiet.flux[0], FloatArray(quiet.size) { 12000f + it * quiet.hopMs }))
    }

    /** Expert turns a quick run up or down the keys into a slide the same way; the other levels have none. */
    @Test
    fun runsBecomeSlidesOnExpert() {
        val seconds = 40
        val audio = FloatArray(seconds * sr)
        fun pluck(at: Double, loud: Float, hz: Double) {
            val start = (at * sr / 1000).toInt()
            for (i in 0 until sr / 6) {
                if (start + i >= audio.size) break
                audio[start + i] += loud * (Math.sin(2 * Math.PI * hz * i / sr) * Math.exp(-i / (sr * 0.03))).toFloat()
            }
        }
        // A plain tune (pitches hopping about), with a run up the keys at 10 s, a run down at 20 s, and a short climb at 30 s.
        var t = 500.0
        var k = 0
        while (t < seconds * 1000 - 800) {
            val inRun = (t in 9600.0..11400.0) || (t in 19600.0..21400.0) || (t in 29700.0..30800.0)
            if (!inRun) pluck(t, 0.6f, 220.0 * Math.pow(2.0, ((k * 7) % 12) / 12.0))
            t += 400; k++
        }
        for (j in 0 until 8) pluck(10000.0 + j * 100, 0.6f, 200.0 * Math.pow(2.0, j * 3 / 12.0))
        for (j in 0 until 8) pluck(20000.0 + j * 100, 0.6f, 200.0 * Math.pow(2.0, (7 - j) * 3 / 12.0))
        for (j in 0 until 3) pluck(30000.0 + j * 110, 0.6f, 300.0 * Math.pow(2.0, j * 4 / 12.0))
        val a = analyze(audio)
        var fewer = 0
        for (d in Difficulty.entries) {
            val notes = LevelGenerator.generate(a, d, seconds * 1000)
            val slides = notes.filter { it.to != it.lane }
            println("$d: ${notes.size} tiles, slides ${slides.map { "${it.t}: ${it.lane}>${it.to} for ${it.hold}" }}")
            // Every difficulty may have slides, never more than the one above it; each stays within the screen and a hand rule.
            assertTrue(slides.size >= fewer || d == Difficulty.EASY)
            fewer = slides.size
            for (sl in slides) assertTrue(sl.lane in 0..3 && sl.to in 0..3 && sl.hold >= 180)
            if (d != Difficulty.EXPERT) {
                if (d != Difficulty.HARD) for (sl in slides) for (n in notes) assertTrue(n === sl || n.t < sl.t - 90 || n.t > sl.t + sl.hold + 90 || n.lane / 2 != sl.lane / 2)
                continue
            }
            val up = slides.single { abs(it.t - 10000) < 150 }
            assertTrue(up.lane == 0 && up.to == 3 && up.hold in 550..750)
            val down = slides.single { abs(it.t - 20000) < 150 }
            assertTrue(down.lane == 3 && down.to == 0 && down.hold in 550..750)
            val short = slides.single { abs(it.t - 30000) < 150 }
            assertTrue(short.to == short.lane + 1 && short.lane / 2 == short.to / 2)
            assertEquals(3, slides.size)
            // Nothing else is down during a sweep, and nothing on the same hand during a short slide.
            for (s in slides) for (n in notes) if (n !== s && n.t >= s.t - 90 && n.t <= s.t + s.hold + 90) {
                assertTrue(abs(s.to - s.lane) == 1 && n.lane / 2 != s.lane / 2)
            }
        }
    }

    @Test
    fun slidesScoreWhenTheFingerArrives() {
        fun engine() = GameEngine(listOf(Note(1000, 0, 400, 3), Note(3000, 1, 0)), 1, 10000, 5, true)
        // Pressed on time and dragged all the way: full credit, streak kept.
        val good = engine()
        good.update(1000); assertTrue(good.tap(7, 0, 1000))
        good.drag(7, 1, 1100); good.drag(7, 2, 1200); good.drag(7, 3, 1300)
        good.release(7, 1320); good.update(1500)
        assertEquals(4, good.combo); assertTrue(good.tiles[0].reached); assertEquals(0, good.misses)
        // Pressed but never dragged: a miss.
        val lazy = engine()
        lazy.update(1000); assertTrue(lazy.tap(7, 0, 1000)); lazy.update(1500)
        assertEquals(0, lazy.combo); assertEquals(1, lazy.misses); assertTrue(lazy.score < good.score)
        // Whipped straight across at once, far ahead of the slide: a miss too. It has to be followed.
        val rushed = engine()
        rushed.update(1000); assertTrue(rushed.tap(7, 0, 1000))
        rushed.drag(7, 1, 1010); rushed.drag(7, 2, 1020); rushed.drag(7, 3, 1030); rushed.update(1600)
        assertEquals(1, rushed.misses); assertTrue(!rushed.tiles[0].reached)
        // Let go halfway: a miss.
        val dropped = engine()
        dropped.update(1000); assertTrue(dropped.tap(7, 0, 1000)); dropped.drag(7, 1, 1120); dropped.release(7, 1150)
        assertEquals(1, dropped.misses)
        // Saved and read back, a slide is still a slide.
        val back = com.cobrakeys.app.level.Levels.decode(com.cobrakeys.app.level.Levels.encode(mapOf(Difficulty.EXPERT to listOf(Note(1000, 0, 400, 3), Note(2000, 2, 0)))))!![Difficulty.EXPERT]!!
        assertTrue(back[0].to == 3 && back[0].hold == 400 && back[1].to == 2)
    }

    /** Every song gets its own colours, the same every time, saved with its levels; never the gold of a hit or the red of a miss. */
    @Test
    fun everySongGetsItsOwnColours() {
        val seen = HashSet<Int>()
        for (k in 0 until 200) {
            val t = com.cobrakeys.app.level.Theme.fromText("Song $k|Band ${k % 7}|id$k")
            assertTrue(com.cobrakeys.app.level.Theme.fromText("Song $k|Band ${k % 7}|id$k").contentEquals(t))
            assertTrue(t[0] !in 30..82 && t[0] in 17..342)
            val apart = minOf(abs(t[0] - t[1]), 360 - abs(t[0] - t[1]))
            assertTrue(apart >= 100)
            seen += t[0] / 20
        }
        println("key colours spread over ${seen.size} of 18 bands")
        assertTrue(seen.size >= 12)
        // A cover that is mostly blue with some orange: blue keys on an orange-tinted background.
        val bands = FloatArray(36); bands[22] = 50f; bands[21] = 20f; bands[2] = 15f
        assertTrue(com.cobrakeys.app.level.Theme.fromBands(bands)!!.contentEquals(intArrayOf(225, 25)))
        assertEquals(null, com.cobrakeys.app.level.Theme.fromBands(FloatArray(36)))
        val saved = com.cobrakeys.app.level.Levels.encode(mapOf(Difficulty.EASY to listOf(Note(1000, 0, 0))), theme = intArrayOf(225, 25))
        assertTrue(com.cobrakeys.app.level.Levels.decodeTheme(saved)!!.contentEquals(intArrayOf(225, 25)))
    }

    /** 25 Perfects with no mistake between them double the score for ten seconds; it doesn't stack, and a mistake starts the count again. */
    @Test
    fun twentyFiveCleanHitsDoubleTheScoreForTenSeconds() {
        val notes = List(120) { Note(1000 + it * 300, it % 4, 0) }
        fun hit(e: GameEngine, k: Int) { val t = 1000 + k * 300; e.update(t); assertTrue(e.tap(k, k % 4, t)) }
        val e = GameEngine(notes, 1, 60000, 5, true)
        for (k in 0 until 24) hit(e, k)
        assertTrue(!e.boosted(1000 + 23 * 300))
        hit(e, 24)
        val began = 1000 + 24 * 300
        assertTrue(e.boosted(began) && e.boostUntil == began + 10000)
        // The same tap is worth twice as much while it runs.
        val plain = GameEngine(notes, 1, 60000, 5, true)
        for (k in 0..24) hit(plain, k)
        val before = e.score
        hit(e, 25)
        val twice = e.score - before
        // (a 26th perfect hit at a streak of 26 is 100 * 1.26 = 126 points, doubled)
        assertEquals(252, twice)
        // 25 more hits while it runs don't stretch it or start another.
        for (k in 26..57) hit(e, k)
        assertEquals(began + 10000, e.boostUntil)
        assertTrue(e.boosted(began + 9999) && !e.boosted(began + 10000))
        // After it ends the count starts from nothing: 25 more clean hits bring it back.
        // (it ended at 18200 ms; tile 58 is the first after that, so tile 82 is the 25th)
        for (k in 58..81) hit(e, k)
        assertTrue(!e.boosted(1000 + 81 * 300))
        hit(e, 82)
        assertTrue(e.boosted(1000 + 82 * 300))
        // A wrong tap wipes the count.
        val m = GameEngine(notes, 1, 60000, 5, true)
        for (k in 0 until 20) hit(m, k)
        m.wrongTap(0, 1000 + 20 * 300 - 100)
        for (k in 20 until 40) hit(m, k)
        assertTrue(!m.boosted(1000 + 39 * 300))
        for (k in 40 until 45) hit(m, k)
        assertTrue(m.boosted(1000 + 44 * 300))
        // A wrong tap while it runs ends it at once, and the next tap is worth the plain amount again.
        val x = GameEngine(notes, 1, 60000, 5, true)
        for (k in 0..26) hit(x, k)
        assertTrue(x.boosted(1000 + 26 * 300))
        x.wrongTap(0, 1000 + 26 * 300 + 100)
        assertTrue(!x.boosted(1000 + 26 * 300 + 100))
        val was = x.score
        hit(x, 27)
        assertEquals(101, x.score - was)
        // A tile that goes by untapped ends it too.
        val y = GameEngine(notes, 1, 60000, 5, true)
        for (k in 0..26) hit(y, k)
        y.update(1000 + 28 * 300)
        assertTrue(y.misses > 0 && !y.boosted(1000 + 28 * 300))
        // Half-size keys (Expert) halve the time for a Perfect: 50 ms late is a Perfect on full keys, a Great on half ones.
        val full = GameEngine(notes, 1, 60000, 5, true)
        val half = GameEngine(notes, 1, 60000, 5, true, 1f, 0.5f)
        full.update(1050); full.tap(0, 0, 1050); half.update(1050); half.tap(0, 0, 1050)
        assertEquals(1, full.perfect); assertEquals(0, half.perfect); assertEquals(1, half.great)
        // Only Perfects count: 30 hits that are each 100 ms late (Great) start nothing, and don't wipe the count either.
        val g = GameEngine(notes, 1, 60000, 5, true)
        for (k in 0 until 10) hit(g, k)
        for (k in 10 until 40) { val t = 1000 + k * 300 + 100; g.update(t); assertTrue(g.tap(k, k % 4, t)) }
        assertTrue(!g.boosted(1000 + 39 * 300 + 100))
        for (k in 40 until 54) hit(g, k)
        assertTrue(!g.boosted(1000 + 53 * 300))
        hit(g, 54)
        assertTrue(g.boosted(1000 + 54 * 300))
    }

    /** Shaking the finger while holding a key earns extra points, more the faster it shakes; holding still earns none extra. */
    @Test
    fun wigglingAHeldKeyEarnsMoreTheFasterItIs() {
        fun held(turnEveryMs: Int): Int {
            val e = GameEngine(listOf(Note(1000, 1, 2000), Note(5000, 0, 0), Note(5300, 0, 0), Note(5600, 0, 0)), 1, 60000, 5, true)
            e.update(1000); e.tap(7, 1, 1000)
            var x = 100f
            var t = 1000
            if (turnEveryMs > 0) while (t < 2900) {
                // The finger goes 6 dp one way, then 6 dp back, in small steps.
                for (k in 1..3) e.wiggle(7, x + 2f * k * (if ((t / turnEveryMs) % 2 == 0) 1 else -1), t + k * turnEveryMs / 4)
                x += 6f * (if ((t / turnEveryMs) % 2 == 0) 1 else -1)
                t += turnEveryMs
            }
            e.update(3000)
            return e.score
        }
        val still = held(0); val slow = held(250); val fast = held(60)
        println("a 2 second hold: held still $still points, wiggled slowly $slow, wiggled fast $fast")
        assertTrue(slow > still && fast > slow + 100)
        // A finger that only drifts one way, or trembles by less than the smallest move, earns nothing extra.
        val e = GameEngine(listOf(Note(1000, 1, 2000), Note(5000, 0, 0), Note(5300, 0, 0), Note(5600, 0, 0)), 1, 60000, 5, true)
        e.update(1000); e.tap(7, 1, 1000)
        for (k in 0 until 100) e.wiggle(7, 100f + k * 0.5f, 1000 + k * 15)
        for (k in 0 until 100) e.wiggle(7, 150f + (k % 2) * 1.5f, 2500 + k * 4)
        e.update(3000)
        assertEquals(still, e.score)
    }

    @Test
    fun findsThreeAndFourBeatBars() {
        // A beat every 500 ms, the first of every bar hit three times as hard; the bar starts on beat 2.
        fun song(perBar: Int): com.cobrakeys.app.level.Analysis {
            val n = 12000
            val flux = Array(3) { FloatArray(n) }
            val energy = FloatArray(n) { 1f }
            for (beat in 0 until n / 50 - 1) {
                val v = if ((beat - 2 + perBar * 100) % perBar == 0) 3f else 1f
                for (p in 0..2) flux[p][beat * 50 + 10] = v
            }
            return com.cobrakeys.app.level.Analysis(10f, flux, Array(3) { FloatArray(n) }, energy)
        }
        for (perBar in 3..4) {
            val a = song(perBar)
            val beats = LevelGenerator.beats(a)
            val bar = LevelGenerator.bar(a, beats)
            assertEquals(perBar, bar[0])
            // The beat it calls the start of a bar is one of the hard ones.
            val start = beats[bar[1] + bar[0] * 4]
            val beatNo = Math.round((start - 100) / 500f)
            println("bar of $perBar: found ${bar[0]}, starting at beat $beatNo (${start.toInt()} ms)")
            assertEquals(0, (beatNo - 2 + perBar * 100) % perBar)
        }
    }

    @Test
    fun easyHasFewerTilesThanHard() {
        val (audio, _) = plucks(30, 250)
        val a = analyze(audio)
        val easy = LevelGenerator.generate(a, Difficulty.EASY, 30000)
        val normal = LevelGenerator.generate(a, Difficulty.NORMAL, 30000)
        val hard = LevelGenerator.generate(a, Difficulty.HARD, 30000)
        println("easy ${easy.size}, normal ${normal.size}, hard ${hard.size}")
        assertTrue(easy.size < normal.size)
        assertTrue(normal.size <= hard.size)
        for (level in listOf(easy, normal)) {
            for (i in 1 until level.size) assertTrue(level[i].t - level[i - 1].t >= 200)
        }
    }

    @Test
    fun aSplitOffInstrumentIgnoresTheFaintLeftoversOfOtherInstruments() {
        // An instrument that plays for 10 seconds, then only a faint trace of the rest of the band.
        val (loud, times) = plucks(10, 500)
        val (trace, _) = plucks(20, 400)
        val audio = FloatArray(30 * sr) { if (it < loud.size) loud[it] else trace[it - loud.size] * 0.02f }
        val stem = analyze(audio)
        val notes = LevelGenerator.generate(stem, Difficulty.NORMAL, 30000, stem = "guitar", whole = stem)
        println("${notes.size} notes for ${times.size} real ones; after 10 s: ${notes.count { it.t > 10200 }}")
        assertTrue(abs(notes.size - times.size) <= 2)
        assertEquals(0, notes.count { it.t > 10200 })
        assertEquals(listOf("ALL", "stem:drums", "stem:vocals", "stem:other"), com.cobrakeys.app.level.Parts.keysFor(listOf("other", "vocals", "drums")))
        assertEquals("stem_drums_HARD", com.cobrakeys.app.level.Parts.scoreKey("stem:drums", Difficulty.HARD))
    }

    /** Runs on a real recording when one is given: -Dsong=/path/to/mono-22050-s16le.raw */
    @Test
    fun realSong() {
        val path = System.getProperty("song") ?: return
        val bytes = File(path).readBytes()
        val audio = FloatArray(bytes.size / 2) {
            ((bytes[it * 2].toInt() and 0xff) or (bytes[it * 2 + 1].toInt() shl 8)).toShort() / 32768f
        }
        val a = analyze(audio)
        val ms = audio.size * 1000L / sr
        println("song ${ms / 1000}s, tempo ${LevelGenerator.tempo(a)}")
        // Where the test song's tune notes and drum hits really are, when known.
        fun truth(name: String) = File("$path.$name").takeIf { it.exists() }?.readLines()?.map { it.trim().toInt() }
        val tune = truth("tune")
        val drums = truth("drums")
        fun share(notes: List<Note>, real: List<Int>?) =
            if (real == null || notes.isEmpty()) -1 else notes.count { n -> real.any { abs(it - n.t) <= 45 } } * 100 / notes.size
        for (part in com.cobrakeys.app.level.Part.entries) for (d in Difficulty.entries) {
            val notes = LevelGenerator.generate(a, d, ms.toInt(), part)
            val lanes = IntArray(4)
            notes.forEach { lanes[it.lane]++ }
            println("$part $d: ${notes.size} tiles, ${"%.2f".format(notes.size * 1000f / ms)}/s, holds ${notes.count { it.hold > 0 }}, lanes ${lanes.toList()}, on a tune note ${share(notes, tune)}%, on a drum hit ${share(notes, drums)}%")
            if (part == com.cobrakeys.app.level.Part.ALL) File(path + "." + d.name.lowercase() + ".txt").writeText(notes.joinToString("\n") { "${it.t} ${it.lane} ${it.hold}" })
        }
    }

    @Test
    fun engineScoresHitsMissesAndHolds() {
        val notes = listOf(Note(1000, 0, 0), Note(1500, 1, 0), Note(2000, 2, 800), Note(4000, 3, 0))
        val e = GameEngine(notes, 1, 5000, 3, false)
        e.update(900)
        assertTrue(e.tap(0, 0, 1010))
        assertEquals(1, e.perfect)
        // Wrong lane: nothing there.
        assertTrue(!e.tap(0, 3, 1100))
        e.wrongTap(3, 1100)
        assertEquals(2, e.hearts)
        assertEquals(0, e.combo)
        // The second tile goes by untouched.
        e.update(1800)
        assertEquals(Tile.MISSED, e.tiles[1].state)
        assertEquals(1, e.hearts)
        // Hold the third all the way.
        assertTrue(e.tap(5, 2, 2100))
        assertEquals(Tile.HOLDING, e.tiles[2].state)
        e.update(2850)
        assertEquals(Tile.HELD, e.tiles[2].state)
        assertTrue(!e.finished)
        assertTrue(e.tap(0, 3, 3990))
        assertTrue(e.finished)
        assertTrue(!e.dead)
        assertEquals(2, e.misses)
    }

    @Test
    fun fasterSongsKeepTheSameRealTapWindowAndSyncMeasures() {
        // At double speed a tap 60 ms late in real time is 120 ms late in song time: still Perfect.
        val e = GameEngine(listOf(Note(1000, 0, 0)), 1, 5000, 5, false, 2f)
        assertTrue(e.tap(1, 0, 1120))
        assertEquals(1, e.perfect)
        val plain = GameEngine(listOf(Note(1000, 0, 0)), 1, 5000, 5, false)
        assertTrue(plain.tap(1, 0, 1120))
        assertEquals(0, plain.perfect)
        // Tap-along: steady taps 83 ms after each click give a timing of 85; scattered taps are refused.
        assertEquals(85, com.cobrakeys.app.ui.SyncTrack.result(listOf(80, 85, 83, 90, 70, 84, 82, 95, 83)))
        assertEquals(null, com.cobrakeys.app.ui.SyncTrack.result(listOf(-200, 150, 20, -90, 240, -30, 110, -160)))
        assertEquals(null, com.cobrakeys.app.ui.SyncTrack.result(listOf(80, 85)))
    }

    @Test
    fun mistakesCostPointsButNeverEndTheSong() {
        val notes = (0 until 12).map { Note(1000 + it * 500, 0, 0) }
        val e = GameEngine(notes, 1, 10000, 5, true)
        assertTrue(e.tap(1, 0, 1000)); assertTrue(e.tap(1, 0, 1500))
        val before = e.score
        e.wrongTap(2, 1700)
        assertEquals(before - GameEngine.WRONG_TAP_COST, e.score)
        e.update(2400)                       // the third tile went by untapped
        assertEquals(before - GameEngine.WRONG_TAP_COST - GameEngine.MISS_COST, e.score)
        e.update(9000)                       // and so did all the rest: far more misses than hearts
        assertEquals(0, e.score)
        assertEquals(10, e.missedTiles); assertEquals(1, e.wrongTaps)
        assertTrue(!e.dead && e.finished)
    }

    @Test
    fun savedLevelsComeBackExactly() {
        val (audio, _) = plucks(20, 400)
        val made = com.cobrakeys.app.level.Levels.make(analyze(audio), 20000)
        val back = com.cobrakeys.app.level.Levels.decode(com.cobrakeys.app.level.Levels.encode(made))!!
        assertEquals(Difficulty.entries.size, back.size)
        for (d in Difficulty.entries) {
            assertTrue(made[d]!!.size > 5)
            assertEquals(made[d]!!.map { Triple(it.t, it.lane, it.hold) }, back[d]!!.map { Triple(it.t, it.lane, it.hold) })
        }
        assertEquals(null, com.cobrakeys.app.level.Levels.decode("not a level file"))
    }

    @Test
    fun timingReportAddsUp() {
        val d = com.cobrakeys.app.game.Diag()
        d.started(80)
        var ns = 1_000_000_000L
        var game = 0.0
        for (f in 0 until 600) {                 // ten seconds at 60 frames a second, one long frame
            val dt = if (f == 300) 60.0 else 16.667
            ns += (dt * 1e6).toLong(); game += dt
            d.frame(ns, game.toInt(), 1f)
            if (f == 12) d.startMeasured(25.0)
            if (f % 6 == 0) d.poll(if (f < 30) 20.0 else 2.0, true, false)
        }
        d.touch(7)
        val hits = (0 until 40).map { intArrayOf(it * 250, 30 + it % 5, 1) }
        val text = d.report(listOf("test phone"), hits, 2, 10000, 10)
        println(text)
        assertTrue(text.contains("average 1.0, slowest 1.0, fastest 1.0"))
        assertTrue(text.contains("over 50 ms: 1"))
        assertTrue(text.contains("middle 32"))
        assertTrue(text.contains("try 42"))
        assertTrue(text.contains("times the tiles moved backwards: 0"))
    }

    @Test
    fun engineRepeatsTheSongForEachRound() {
        val e = GameEngine(listOf(Note(1000, 0, 0), Note(2000, 1, 0)), 3, 3000, 5, false)
        assertEquals(6, e.total)
        assertEquals(listOf(1000, 2000, 4000, 5000, 7000, 8000), e.tiles.map { it.t })
    }
}

class SpotifyTest {
    private val id = "4uLU6hMCjMI75M1A2tKUQC"

    @Test
    fun readsLinksInSharedText() {
        val r = com.cobrakeys.app.data.Spotify.findRef("Here's a song for you… Title by Someone\nhttps://open.spotify.com/intl-de/track/$id?si=abc")!!
        assertEquals("track", r.type)
        assertEquals(id, r.id)
        assertEquals("playlist", com.cobrakeys.app.data.Spotify.findRef("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M")!!.type)
        assertTrue(com.cobrakeys.app.data.Spotify.looksLikeSpotify("https://spotify.link/AbCd123"))
        assertTrue(!com.cobrakeys.app.data.Spotify.looksLikeSpotify("hello there"))
    }

    @Test
    fun readsASongPage() {
        val html = """<html><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":
            {"type":"track","name":"A Song","uri":"spotify:track:$id","title":"A Song","artists":[{"name":"One"},{"name":"Two"}],
            "duration":213000,"audioPreview":{"url":"https://p.scdn.co/mp3-preview/abc","format":"MP3_96"},
            "visualIdentity":{"image":[{"url":"https://i.scdn.co/image/small","maxWidth":64},{"url":"https://i.scdn.co/image/mid","maxWidth":300}]}}}}}}}</script></html>"""
        val t = com.cobrakeys.app.data.Spotify.parseEmbed(html, com.cobrakeys.app.data.Spotify.Ref("track", id)).single()
        assertEquals("A Song", t.title)
        assertEquals("One, Two", t.artist)
        assertEquals("https://p.scdn.co/mp3-preview/abc", t.previewUrl)
        assertEquals("https://i.scdn.co/image/mid", t.coverUrl)
    }

    @Test
    fun readsAPlaylistPage() {
        val html = """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":
            {"type":"playlist","name":"Mix","coverArt":{"sources":[{"url":"https://i.scdn.co/image/list","width":300}]},"trackList":[
            {"uri":"spotify:track:$id","title":"First","subtitle":"Band","duration":1000,"audioPreview":{"url":"https://p.scdn.co/mp3-preview/1"}},
            {"uri":"spotify:track:1111111111111111111111","title":"Second","subtitle":"Other","duration":1000,"audioPreview":null}]}}}}}}</script>"""
        val list = com.cobrakeys.app.data.Spotify.parseEmbed(html, com.cobrakeys.app.data.Spotify.Ref("playlist", "37i9dQZF1DXcBWIGoYBM5M"))
        assertEquals(2, list.size)
        assertEquals("Band", list[0].artist)
        assertEquals(null, list[1].previewUrl)
        assertEquals("https://i.scdn.co/image/list", list[1].coverUrl)
    }
}

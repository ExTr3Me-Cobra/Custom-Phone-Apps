package com.cobrakeys.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.cobrakeys.app.game.GameEngine
import com.cobrakeys.app.game.GameSession
import com.cobrakeys.app.game.GameView
import com.cobrakeys.app.game.Play
import com.cobrakeys.app.level.Note
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws the game screen to PNG files (build/screens) so its look can be checked without a phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi")
class ScreenTest {
    private class Fake(notes: List<Note>, var now: Int, override var state: Int) : Play {
        override val diag = com.cobrakeys.app.game.Diag()
        override val beats = FloatArray(60) { it * 500f }
        override val bar = intArrayOf(4, 1)
        override val theme = intArrayOf(265, 20)
        override val engine = GameEngine(notes, 3, 30000, 5, false)
        override val approachMs = 1150
        override val noFail = false
        override val buzz = false
        override val rounds = 3
        override val round = 0
        override val totalMs = 90000L
        override fun frame(): Int { engine.update(now); return now }
        override fun countInLeft() = 900
        override fun duck() {}
    }

    private fun shot(play: Play, name: String) {
        val view = GameView(ApplicationProvider.getApplicationContext(), play)
        val w = 1080
        val h = 2400
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun drawsTheGame() {
        val notes = List(120) { Note(400 + it * 330, (it * 7 + it / 3) % 4, 0) }
        val withHold = notes.filter { it.t < 5200 || it.t > 6600 } + Note(5300, 2, 1000) + Note(5750, 0, 300, 1) + Note(6150, 3, 420, 0)

        // Mid-song: a few tiles hit, one missed, one being held.
        val play = Fake(withHold.sortedBy { it.t }, 0, GameSession.PLAYING)
        val e = play.engine
        var t = 0
        while (t < 5700) {
            e.update(t)
            for (tile in e.tiles) {
                if (tile.t in (t - 16)..t && tile.state == 0 && tile.t !in 3000..3600) e.tap(tile.lane, tile.lane, t + if (tile.t % 3 == 0) 90 else 10)
            }
            t += 16
        }
        play.now = 5700
        shot(play, "playing")

        // The multiplier: 25 clean hits, then every key in flowing colours and "x2" by the score.
        val quick = List(120) { Note(400 + it * 180, (it * 7 + it / 3) % 4, if (it == 33) 500 else 0) }
        val boost = Fake(quick, 0, GameSession.PLAYING)
        for (k in 0 until 27) { boost.engine.update(quick[k].t); boost.engine.tap(k, quick[k].lane, quick[k].t) }
        boost.now = quick[26].t + 60
        shot(boost, "boost")

        // A held key being wiggled fast (left) and slowly (right): what is left of it snakes with the finger.
        val wig = Fake(listOf(Note(1000, 0, 1500), Note(1000, 2, 1500), Note(4000, 1, 0), Note(4300, 1, 0), Note(4600, 1, 0)), 0, GameSession.PLAYING)
        wig.engine.update(1000); wig.engine.tap(1, 0, 1000); wig.engine.tap(2, 2, 1000)
        var tw = 1000
        while (tw < 1400) { tw += 50; wig.engine.wiggle(1, 100f + (if ((tw / 50) % 2 == 0) 6f else -6f), tw) }
        tw = 1000
        while (tw < 1400) { tw += 200; wig.engine.wiggle(2, 100f + (if ((tw / 200) % 2 == 0) 6f else -6f), tw) }
        wig.now = 1420
        shot(wig, "wiggle")

        // Expert's half-size keys.
        val small = object : Play by Fake(quick, quick[20].t + 60, GameSession.PLAYING) { override val keySize = 0.5f }
        shot(small, "smallkeys")

        // The run-up: beat lines, then 3, 2, 1 on the beats before the first tile (here at 2000 ms, beats every 500).
        val late = notes.map { Note(it.t + 1600, it.lane, it.hold) }
        shot(Fake(late, -900, GameSession.LEAD_IN), "runup")
        shot(Fake(late, 1150, GameSession.PLAYING), "countdown")
    }
}

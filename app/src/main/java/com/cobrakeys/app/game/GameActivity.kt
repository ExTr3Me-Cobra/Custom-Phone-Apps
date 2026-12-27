package com.cobrakeys.app.game

import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cobrakeys.app.data.Best
import com.cobrakeys.app.data.Library
import com.cobrakeys.app.level.Difficulty
import com.cobrakeys.app.level.LevelGenerator
import com.cobrakeys.app.level.Part
import com.cobrakeys.app.level.Parts
import com.cobrakeys.app.ui.CobraTheme
import com.cobrakeys.app.ui.Gold

class GameActivity : ComponentActivity() {
    private var session: GameSession? = null
    private var view: GameView? = null

    /** 0 playing, 1 paused, 2 finished the song, 3 out of hearts */
    private var overlay by mutableStateOf(0)
    private var newBest by mutableStateOf(false)
    private var tuned by mutableStateOf(false)
    private var difficulty = Difficulty.NORMAL
    /** "ALL", "BEAT", "MELODY", or "stem:drums" and the like for an instrument the PC split off. */
    private var partKey = "ALL"

    /** Hard's keys are three quarters of the full size, Expert's half; the time for a Perfect and a Great shrinks with them. */
    private fun keySizeFor(d: Difficulty) = when (d) { Difficulty.HARD -> 0.75f; Difficulty.EXPERT -> 0.5f; else -> 1f }

    /** Best scores are kept apart for each difficulty and each part of the music. */
    private val scoreKey get() = Parts.scoreKey(partKey, difficulty) +
        com.cobrakeys.app.data.Settings.songSpeed(this).let { if (it == 100) "" else "_x$it" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Library.init(applicationContext)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val song = Library.find(intent.getStringExtra("song") ?: "")
        difficulty = Difficulty.entries.firstOrNull { it.name == intent.getStringExtra("difficulty") } ?: Difficulty.NORMAL
        partKey = intent.getStringExtra("part") ?: "ALL"
        val stem = Parts.stem(partKey)
        val part = Part.entries.firstOrNull { it.name == partKey } ?: Part.ALL
        // One instrument's levels (switched off for now) are still made on the spot and need what was heard.
        val analysis = if (stem != null || part != Part.ALL) song?.let { Library.loadAnalysis(it.id) } else null
        val stemAnalysis = if (song != null && stem != null) Library.loadAnalysis(song.id, stem) else null
        val made = try {
            if (song == null || !Library.audio(song.id).exists()) null
            else {
                // The whole-song levels are saved with the song and used as saved.
                val notes = if (stem == null && part == Part.ALL) Library.levels(song)?.get(difficulty) ?: emptyList()
                else if (analysis == null) emptyList()
                else if (stem == null) LevelGenerator.generate(analysis, difficulty, song.durationMs, part)
                else if (stemAnalysis == null) emptyList()
                else LevelGenerator.generate(stemAnalysis, difficulty, song.durationMs, stem = stem, whole = analysis)
                if (notes.size < 4) null else Library.extras(song).let { GameSession(this, song, notes, it.beats, it.bar, it.theme, keySizeFor(difficulty)) }
            }
        } catch (_: Exception) {
            null
        }
        if (made == null || made.engine.total < 4) {
            made?.release()
            Toast.makeText(this, if (partKey == "ALL") "Couldn't make a level from this song. It may be too quiet or too short."
                else "Couldn't hear enough ${Parts.label(partKey).lowercase()} in this song to make a level. Try Everything.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        session = made
        made.onOver = { completed -> finished(made, completed) }
        val gameView = GameView(this, made)
        view = gameView

        setContent {
            CobraTheme {
                Box(Modifier.fillMaxSize()) {
                    AndroidView(factory = { gameView }, modifier = Modifier.fillMaxSize())
                    BackHandler(enabled = overlay == 0) { pauseGame() }
                    when (overlay) {
                        1 -> PauseScreen()
                        2, 3 -> ResultScreen(made)
                    }
                }
            }
        }
    }

    private fun finished(s: GameSession, completed: Boolean) {
        val e = s.engine
        newBest = false
        tuned = false
        if (completed) {
            val old = Library.find(s.song.id)?.best?.get(scoreKey)
            newBest = old == null || e.score > old.score
            Library.recordResult(s.song.id, scoreKey, Best(e.score, e.stars(), e.accuracy))
        }
        overlay = if (completed) 2 else 3
    }

    private fun pauseGame() {
        val s = session ?: return
        if (s.state == GameSession.OVER) return
        s.pause()
        overlay = 1
    }

    private fun resumeGame() {
        overlay = 0
        session?.resume()
        view?.wake()
    }

    private fun again() {
        overlay = 0
        session?.restart()
        view?.wake()
    }

    override fun onPause() {
        super.onPause()
        if (overlay == 0) pauseGame()
    }

    override fun onDestroy() {
        super.onDestroy()
        session?.release()
    }

    @Composable
    private fun Shade(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize().background(Color(0xE60A0F0C)), contentAlignment = Alignment.Center) {
            Column(
                Modifier.padding(28.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { content() }
        }
    }

    @Composable
    private fun PauseScreen() {
        BackHandler { resumeGame() }
        Shade {
            Text("Paused", fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Button(onClick = { resumeGame() }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp)) {
                Text("Carry on", fontSize = 17.sp)
            }
            OutlinedButton(onClick = { again() }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp)) {
                Text("Start again", fontSize = 17.sp)
            }
            OutlinedButton(onClick = { finish() }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp)) {
                Text("Back to songs", fontSize = 17.sp)
            }
        }
    }

    @Composable
    private fun ResultScreen(s: GameSession) {
        val e = s.engine
        val completed = overlay == 2
        Shade {
            Text(
                if (completed) "Song complete" else "Out of hearts",
                fontSize = 28.sp, fontWeight = FontWeight.Bold,
            )
            Text(
                s.song.title + " · " + difficulty.label + (if (partKey == "ALL") "" else " · " + Parts.label(partKey)) +
                    (if (s.songRate == 1f) "" else " · 1.5x"),
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            if (completed) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (k in 1..5) Icon(
                        Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(44.dp),
                        tint = if (k <= e.stars()) Gold else Color(0xFF2A3630),
                    )
                }
            }
            Text(e.score.toString(), fontSize = 52.sp, fontWeight = FontWeight.Bold)
            if (newBest) Text("New best score", color = Gold, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Stat("Accuracy", "${e.accuracy}%")
                Stat("Streak", e.maxCombo.toString())
                Stat("Missed", e.missedTiles.toString())
                Stat("Wrong taps", e.wrongTaps.toString())
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Stat("Perfect", e.perfect.toString())
                Stat("Great", e.great.toString())
                Stat("Good", e.good.toString())
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = { again() }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp)) {
                Text(if (completed) "Play again" else "Try again", fontSize = 17.sp)
            }
            OutlinedButton(onClick = { finish() }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp)) {
                Text("Back to songs", fontSize = 17.sp)
            }
            // When the taps were steadily early or late all song, one tap moves the game's timing onto them.
            val errs = e.hitLog.map { it[1] }.sorted()
            val lean = if (errs.size >= 30) errs[errs.size / 2] else 0
            if (lean <= -20 || lean >= 20) {
                if (tuned) Text("Done. The next play uses the new timing.", color = Gold, textAlign = TextAlign.Center)
                else {
                    Text(
                        "Your taps were about ${Math.round(kotlin.math.abs(lean) / s.songRate)} ms ${if (lean < 0) "early" else "late"} all song. " +
                            "If they were on the beat to your ear, the game can move its timing onto them.",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    )
                    OutlinedButton(onClick = {
                        com.cobrakeys.app.data.Settings.nudgeOffset(this@GameActivity, Math.round(lean / s.songRate))
                        tuned = true
                    }, shape = RoundedCornerShape(14.dp)) { Text("Line the game up to my taps") }
                }
            }
            TextButton(onClick = { shareTiming(s) }) { Text("Send timing report") }
        }
    }

    /** Hands this play's timing notes to the Share menu, to copy or send. */
    private fun shareTiming(s: GameSession) {
        val audio = getSystemService(android.media.AudioManager::class.java)
        val outs = try {
            audio.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.distinct().joinToString(",")
        } catch (_: Exception) { "?" }
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "?" }
        val hz = try { display?.refreshRate?.toInt() ?: 0 } catch (_: Exception) { 0 }
        val gaps = s.engine.tiles.toList().zipWithNext { a, b -> b.t - a.t }.filter { it > 0 }
        val tapY = (view?.height ?: 0) * (view?.lineAt ?: 0.8f)
        @Suppress("DEPRECATION") val bluetooth = audio.isBluetoothA2dpOn
        val header = listOf(
            "app $version, ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}",
            "screen $hz Hz, ${view?.width}x${view?.height}; sound outputs (type numbers) $outs, Bluetooth sound ${if (bluetooth) "on" else "off"}",
            "song: ${s.song.title} (${s.song.source}${if (s.song.preview) ", 30 s clip" else ""}), ${s.song.durationMs / 1000} s, ${difficulty.label}, " +
                "${s.engine.total} tiles, closest two ${gaps.minOrNull() ?: 0} ms apart",
            "settings: tile speed ${com.cobrakeys.app.data.Settings.speed(this)} (${s.approachMs} ms top to tap point), sound timing ${s.offset}, rounds ${s.rounds}, song speed ${s.songRate}x",
            "sound: ${s.soundInfo}",
            "output delay the phone states (ms), by sixths of the song: ${s.soundDelays.ifEmpty { "unknown" }}",
            "song length: the player says ${s.roundMs} ms, the file says ${s.song.durationMs} ms, the level maker heard " +
                "${Library.loadAnalysis(s.song.id)?.let { (it.size * it.hopMs).toInt() } ?: 0} ms; last tile at ${s.engine.tiles.lastOrNull()?.t ?: 0} ms",
            Library.loadAnalysis(s.song.id).let { a ->
                if (a == null) "the end: no analysis" else {
                    val usual = a.energy.sorted()[a.size / 2]
                    fun lastAbove(share: Float) = (a.energy.indexOfLast { it >= usual * share } * a.hopMs).toInt()
                    "the end: music last at half its usual loudness at ${lastAbove(0.5f)} ms, a fifth at ${lastAbove(0.2f)}, a twentieth at ${lastAbove(0.05f)}; " +
                        "last tiles at ${s.engine.tiles.takeLast(6).joinToString(" ") { it.t.toString() }}"
                }
            },
            "tap point: ${tapY.toInt()} px down; a tile moves ${"%.3f".format(tapY / s.approachMs)} px per ms",
        )
        val text = s.diag.report(header, s.engine.hitLog, s.engine.misses, s.totalMs, s.offset)
        try {
            java.io.File(filesDir, "timing-report.txt").writeText(text)
        } catch (_: Exception) {
        }
        startActivity(
            android.content.Intent.createChooser(
                android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_SUBJECT, "Cobra Keys timing report")
                    .putExtra(android.content.Intent.EXTRA_TEXT, text),
                "Send timing report",
            )
        )
    }

    @Composable
    private fun Stat(label: String, value: String) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

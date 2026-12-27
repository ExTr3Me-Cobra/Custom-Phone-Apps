package com.cobrakeys.app.game

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import com.cobrakeys.app.data.Library
import com.cobrakeys.app.data.Settings
import com.cobrakeys.app.data.Song
import com.cobrakeys.app.level.Note
import kotlin.math.abs
import kotlin.math.min

/** What the game screen needs to know to draw a play and pass taps on. */
interface Play {
    val engine: GameEngine
    val state: Int
    val approachMs: Int
    val noFail: Boolean
    val buzz: Boolean
    val rounds: Int
    val round: Int
    val totalMs: Long
    fun frame(): Int
    fun countInLeft(): Int
    fun duck()
}

/** One play of one song: the music, the clock that keeps tiles in step with it, and the rules. */
class GameSession(private val context: Context, val song: Song, private val notes: List<Note>) : Play {
    companion object {
        const val LEAD_IN = 0
        const val PLAYING = 1
        const val PAUSED = 2
        const val COUNT_IN = 3
        const val OVER = 4
        const val COUNT_MS = 1500
        const val HEARTS = 5
    }

    /** How long a tile takes from the top of the screen to the tap line, in song time. */
    override val approachMs = intArrayOf(1700, 1400, 1150, 950, 780)[Settings.speed(context).coerceIn(1, 5) - 1]
    private val offsetMs = Settings.offset(context)
    override val noFail = Settings.noFail(context)
    override val buzz = Settings.buzz(context)

    private var player: MediaPlayer = newPlayer()
    val roundMs: Int = player.duration.takeIf { it > 0 } ?: song.durationMs
    /** Short clips (Spotify previews) are played three times over, a little faster each time. */
    override val rounds = if (roundMs < 60000 && Settings.loopClips(context)) 3 else 1
    private val levelNotes = notes.filter { it.t + it.hold < roundMs - 100 }

    override var engine = GameEngine(levelNotes, rounds, roundMs, HEARTS, noFail)
        private set
    override var state = LEAD_IN
        private set
    override var round = 0
        private set
    private var speed = 1f
    private val leadMs = approachMs + 1800

    private var leadStartNs = System.nanoTime()
    private var baseMedia = 0.0
    private var baseRealNs = 0L
    private var frozen = -leadMs
    private var pausedInLead = false
    private var countStartNs = 0L
    private var duckUntilNs = 0L
    private var ducked = false
    private var lastEnd = lastTileEnd()

    /** Called once when the play ends; true if the song was finished, false if the hearts ran out. */
    var onOver: ((Boolean) -> Unit)? = null

    override val totalMs: Long get() = roundMs.toLong() * rounds
    override fun countInLeft() = if (state == COUNT_IN) COUNT_MS - ((System.nanoTime() - countStartNs) / 1_000_000).toInt() else 0

    private fun lastTileEnd() = engine.tiles.maxOfOrNull { it.t + it.hold } ?: 0

    private fun newPlayer() = MediaPlayer().apply {
        setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        )
        setDataSource(Library.audio(song.id).path)
        prepare()
        setOnCompletionListener { songEnded() }
    }

    fun restart() {
        try { player.release() } catch (_: Exception) {}
        player = newPlayer()
        engine = GameEngine(levelNotes, rounds, roundMs, HEARTS, noFail)
        lastEnd = lastTileEnd()
        round = 0
        speed = 1f
        ducked = false
        frozen = -leadMs
        leadStartNs = System.nanoTime()
        state = LEAD_IN
    }

    private fun startAudio(nowNs: Long) {
        try {
            player.start()
            if (speed != 1f) player.playbackParams = PlaybackParams().setSpeed(speed)
        } catch (_: Exception) {
        }
        baseMedia = try { player.currentPosition.toDouble() } catch (_: Exception) { 0.0 }
        baseRealNs = nowNs
        state = PLAYING
    }

    private fun songEnded() {
        if (state != PLAYING) return
        if (round < rounds - 1) {
            round++
            speed = 1f + 0.12f * round
            baseMedia = 0.0
            baseRealNs = System.nanoTime()
            try {
                player.seekTo(0)
                player.start()
                player.playbackParams = PlaybackParams().setSpeed(speed)
            } catch (_: Exception) {
            }
        }
    }

    /** Where the music is right now, in ms. The player only reports this roughly, so it is smoothed. */
    private fun mediaNow(nowNs: Long): Double {
        var est = baseMedia + (nowNs - baseRealNs) / 1e6 * speed
        val pos = try { if (player.isPlaying) player.currentPosition else -1 } catch (_: Exception) { -1 }
        if (pos >= 0) {
            val err = pos - est
            est = if (abs(err) > 120) pos.toDouble() else est + err * 0.04
            baseMedia = est
            baseRealNs = nowNs
        }
        return est
    }

    override fun frame(): Int {
        val nowNs = System.nanoTime()
        when (state) {
            LEAD_IN -> {
                val t = -leadMs + ((nowNs - leadStartNs) / 1_000_000).toInt()
                if (t >= 0) startAudio(nowNs) else frozen = t
                if (state == LEAD_IN) engine.update(frozen - offsetMs)
                return frozen - offsetMs
            }
            COUNT_IN -> {
                if (nowNs - countStartNs >= COUNT_MS * 1_000_000L) {
                    if (pausedInLead) {
                        leadStartNs = nowNs - (frozen + leadMs) * 1_000_000L
                        state = LEAD_IN
                    } else startAudio(nowNs)
                }
                return frozen - offsetMs
            }
            PLAYING -> {
                var media = mediaNow(nowNs)
                if (round < rounds - 1) media = min(media, roundMs.toDouble())
                frozen = (round.toLong() * roundMs + media).toInt()
                val now = frozen - offsetMs
                engine.update(now)
                if (ducked && nowNs > duckUntilNs) {
                    ducked = false
                    try { player.setVolume(1f, 1f) } catch (_: Exception) {}
                }
                if (engine.dead) end(false)
                else if (engine.finished && now > lastEnd + 900) end(true)
                else if (now > totalMs + 1500) end(true)
                return now
            }
            else -> return frozen - offsetMs
        }
    }

    private fun end(completed: Boolean) {
        state = OVER
        try { player.pause() } catch (_: Exception) {}
        onOver?.invoke(completed)
    }

    override fun duck() {
        ducked = true
        duckUntilNs = System.nanoTime() + 320_000_000L
        try { player.setVolume(0.25f, 0.25f) } catch (_: Exception) {}
    }

    fun pause() {
        if (state == PLAYING) {
            pausedInLead = false
            try { player.pause() } catch (_: Exception) {}
            state = PAUSED
        } else if (state == LEAD_IN) {
            pausedInLead = true
            state = PAUSED
        } else if (state == COUNT_IN) {
            state = PAUSED
        }
    }

    fun resume() {
        if (state != PAUSED) return
        countStartNs = System.nanoTime()
        state = COUNT_IN
    }

    fun release() {
        try { player.release() } catch (_: Exception) {}
    }
}

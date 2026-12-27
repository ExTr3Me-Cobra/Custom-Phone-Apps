package com.cobrakeys.app.data

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import com.cobrakeys.app.level.Analysis
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

data class Best(val score: Int, val stars: Int, val accuracy: Int)

data class Song(
    val id: String,
    val title: String,
    val artist: String,
    /** "spotify" or "file" */
    val source: String,
    val spotifyId: String?,
    /** True while the song only has Spotify's 30 second preview clip. */
    val preview: Boolean,
    val durationMs: Int,
    /** False when there is no sound to play yet (Spotify had no preview for it). */
    val ready: Boolean,
    val best: Map<String, Best> = emptyMap(),
    /** Instruments the PC helper split this song into ("drums", "bass", "vocals", ...); empty if it hasn't. */
    val stems: List<String> = emptyList(),
)

/** The saved songs. Change it from the main thread only. */
object Library {
    val songs = mutableStateListOf<Song>()
    private lateinit var dir: File
    private lateinit var index: File
    private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        loaded = true
        dir = File(context.filesDir, "songs").apply { mkdirs() }
        index = File(context.filesDir, "songs.json")
        try {
            if (index.exists()) {
                val arr = JSONArray(index.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val best = HashMap<String, Best>()
                    o.optJSONObject("best")?.let { b ->
                        for (k in b.keys()) {
                            val v = b.getJSONObject(k)
                            best[k] = Best(v.optInt("score"), v.optInt("stars"), v.optInt("accuracy"))
                        }
                    }
                    songs += Song(
                        o.getString("id"), o.optString("title"), o.optString("artist"),
                        o.optString("source", "file"),
                        if (o.isNull("spotifyId")) null else o.optString("spotifyId"),
                        o.optBoolean("preview"), o.optInt("durationMs"), o.optBoolean("ready", true), best,
                        o.optJSONArray("stems")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList(),
                    )
                }
            }
        } catch (_: Exception) {
        }
    }

    fun audio(id: String) = File(dir, "$id.audio")
    fun cover(id: String) = File(dir, "$id.jpg")
    /** [stem] null is the whole song; otherwise one instrument the PC split off. */
    private fun analysisFile(id: String, stem: String? = null) = File(dir, if (stem == null) "$id.ana" else "$id.$stem.ana")

    fun find(id: String) = songs.firstOrNull { it.id == id }
    fun findSpotify(spotifyId: String) = songs.firstOrNull { it.spotifyId == spotifyId }

    fun put(song: Song) {
        val i = songs.indexOfFirst { it.id == song.id }
        if (i >= 0) songs[i] = song else songs.add(0, song)
        save()
    }

    fun delete(id: String) {
        songs.removeAll { it.id == id }
        dir.listFiles { f -> f.name.startsWith("$id.") }?.forEach { it.delete() }
        save()
    }

    fun recordResult(id: String, difficulty: String, result: Best) {
        val song = find(id) ?: return
        val old = song.best[difficulty]
        if (old != null && old.score >= result.score) return
        put(song.copy(best = song.best + (difficulty to result)))
    }

    private fun save() {
        val arr = JSONArray()
        for (s in songs) {
            val best = JSONObject()
            for ((k, v) in s.best) best.put(k, JSONObject().put("score", v.score).put("stars", v.stars).put("accuracy", v.accuracy))
            arr.put(
                JSONObject().put("id", s.id).put("title", s.title).put("artist", s.artist)
                    .put("source", s.source).put("spotifyId", s.spotifyId ?: JSONObject.NULL)
                    .put("preview", s.preview).put("durationMs", s.durationMs).put("ready", s.ready)
                    .put("best", best).put("stems", JSONArray(s.stems))
            )
        }
        val tmp = File(index.path + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(index)
    }

    private fun levelsFile(id: String) = File(dir, "$id.levels.json")

    /**
     * The song's levels. They are made the first time they are needed and saved; from then on the saved
     * ones are used as they are, so the level stays the same from play to play and from app version to
     * app version. Null when the song hasn't been listened to yet.
     */
    fun levels(song: Song): Map<com.cobrakeys.app.level.Difficulty, List<com.cobrakeys.app.level.Note>>? {
        val file = levelsFile(song.id)
        if (file.exists()) {
            val saved = try { com.cobrakeys.app.level.Levels.decode(file.readText()) } catch (_: Exception) { null }
            if (saved != null && saved.size == com.cobrakeys.app.level.Difficulty.entries.size) return saved
        }
        val analysis = loadAnalysis(song.id) ?: return null
        val made = com.cobrakeys.app.level.Levels.make(analysis, song.durationMs)
        try {
            val tmp = File(file.path + ".tmp")
            val beats = com.cobrakeys.app.level.LevelGenerator.beats(analysis)
            tmp.writeText(com.cobrakeys.app.level.Levels.encode(made, beats, com.cobrakeys.app.level.LevelGenerator.bar(analysis, beats), makeTheme(song)))
            tmp.renameTo(file)
        } catch (_: Exception) {
        }
        return made
    }

    /** What is saved beside a song's levels: its beats (ms), its bar (beats in a bar, the beat that starts one), its look. */
    class Extras(val beats: FloatArray, val bar: IntArray, val theme: IntArray)

    private fun makeTheme(song: Song) =
        com.cobrakeys.app.level.Theme.fromCover(cover(song.id)) ?: com.cobrakeys.app.level.Theme.fromText(song.title + "|" + song.artist + "|" + song.id)

    fun extras(song: Song): Extras {
        val file = levelsFile(song.id)
        val text = try { file.readText() } catch (_: Exception) { "" }
        val savedBeats = com.cobrakeys.app.level.Levels.decodeBeats(text)
        val savedBar = com.cobrakeys.app.level.Levels.decodeBar(text)
        val savedTheme = com.cobrakeys.app.level.Levels.decodeTheme(text)
        if (savedBeats != null && savedBar != null && savedTheme != null) return Extras(savedBeats, savedBar, savedTheme)
        // A level file from before these were saved in it: work them out, and add them to the file.
        val analysis = if (savedBeats == null || savedBar == null) loadAnalysis(song.id) else null
        val beats = savedBeats ?: analysis?.let { com.cobrakeys.app.level.LevelGenerator.beats(it) } ?: FloatArray(0)
        val bar = savedBar ?: analysis?.let { com.cobrakeys.app.level.LevelGenerator.bar(it, beats) } ?: intArrayOf(4, 0)
        val theme = savedTheme ?: makeTheme(song)
        try {
            val levels = com.cobrakeys.app.level.Levels.decode(text)
            if (levels != null) file.writeText(com.cobrakeys.app.level.Levels.encode(levels, beats, bar, theme))
        } catch (_: Exception) {
        }
        return Extras(beats, bar, theme)
    }

    /** Throws the song's saved levels away, so they are built afresh by the level maker this app has now. */
    fun forgetLevels(id: String) {
        levelsFile(id).delete()
    }

    fun saveAnalysis(id: String, a: Analysis, stem: String? = null) {
        if (stem == null) forgetLevels(id)          // new sound, so the old levels no longer fit
        DataOutputStream(analysisFile(id, stem).outputStream().buffered()).use { out ->
            out.writeInt(0xC0B7A2)
            out.writeFloat(a.hopMs)
            out.writeInt(a.size)
            for (p in 0 until 3) for (v in a.flux[p]) out.writeFloat(v)
            for (p in 0 until 3) for (v in a.bright[p]) out.writeFloat(v)
            for (v in a.energy) out.writeFloat(v)
        }
    }

    fun loadAnalysis(id: String, stem: String? = null): Analysis? = try {
        DataInputStream(analysisFile(id, stem).inputStream().buffered()).use { inp ->
            if (inp.readInt() != 0xC0B7A2) return null
            val hop = inp.readFloat()
            val n = inp.readInt()
            Analysis(
                hop,
                Array(3) { FloatArray(n) { inp.readFloat() } },
                Array(3) { FloatArray(n) { inp.readFloat() } },
                FloatArray(n) { inp.readFloat() },
            )
        }
    } catch (_: Exception) {
        null
    }
}

object Settings {
    private const val FILE = "settings"
    fun prefs(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    /** 1 (slow tiles) to 5 (fast tiles). */
    fun speed(c: Context) = prefs(c).getInt("speed", 3)
    /** How far down the screen the perfect line sits, as a share of its height (0.8 = four fifths down). */
    fun line(c: Context) = (prefs(c).getInt("linePercent", 80) / 100f).coerceIn(LINE_MIN, LINE_MAX)
    fun setLine(c: Context, share: Float) { prefs(c).edit().putInt("linePercent", Math.round(share.coerceIn(LINE_MIN, LINE_MAX) * 100)).commit() }
    const val LINE_MIN = 0.5f
    const val LINE_MAX = 0.9f
    /** Whether sound is going to a Bluetooth speaker or earbuds, which delay it. */
    /**
     * Whether the game's sound is going out over Bluetooth right now. Newer earbuds use a kind of Bluetooth
     * sound the old check didn't know, so they were taken for the phone's speaker; all kinds count now.
     */
    fun bluetooth(c: Context): Boolean = try {
        val am = c.getSystemService(android.media.AudioManager::class.java)
        val kinds = setOf(
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
            android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER, 30 /* BLE broadcast */, android.media.AudioDeviceInfo.TYPE_HEARING_AID,
        )
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val game = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_GAME)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()
            am.getAudioDevicesForAttributes(game).any { it.type in kinds }
        } else {
            @Suppress("DEPRECATION") val classic = am.isBluetoothA2dpOn
            classic || am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any { it.type in kinds && it.type != android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        }
    } catch (_: Exception) { false }
    /** Sound timing is remembered apart for Bluetooth and for the phone's own sound. */
    private fun offsetKey(c: Context) = if (bluetooth(c)) "offsetBluetooth" else "offset"
    /** Positive when the sound arrives late (Bluetooth earbuds), in ms; for the sound output in use now. */
    fun offset(c: Context) = baseOffset(c) + if (songSpeed(c) == 100) 0 else prefs(c).getInt(offsetKey(c) + "Fast", 0)
    /** Sound timing as the slider and the tap-along set it, before the extra for faster song speed. */
    fun baseOffset(c: Context) = prefs(c).getInt(offsetKey(c), 0)
    /**
     * Moves sound timing by [ms]. At a faster song speed only that speed's own extra moves (speeding a song
     * up adds a little delay of its own), so normal speed keeps its timing.
     */
    fun nudgeOffset(c: Context, ms: Int) {
        if (songSpeed(c) == 100) setOffset(c, baseOffset(c) + ms)
        else prefs(c).edit().putInt(offsetKey(c) + "Fast", (prefs(c).getInt(offsetKey(c) + "Fast", 0) + ms).coerceIn(-300, 300)).commit()
    }
    /** Whether sound timing was ever set for the sound output in use now. */
    fun offsetKnown(c: Context) = prefs(c).contains(offsetKey(c))
    /** Written to the phone's storage at once (not "soon"), so closing the app right after can't lose it. */
    fun setOffset(c: Context, ms: Int) { prefs(c).edit().putInt(offsetKey(c), ms.coerceIn(-300, 400)).commit() }
    /** Both saved values, for showing: "Bluetooth -40 ms, phone speaker not set". */
    fun savedOffsets(c: Context): String {
        fun one(key: String) = if (prefs(c).contains(key)) "${prefs(c).getInt(key, 0)} ms" else "not set yet"
        return "Bluetooth ${one("offsetBluetooth")}, phone speaker ${one("offset")}"
    }
    /** How fast the song itself plays, in percent: 100 or 150. */
    fun songSpeed(c: Context) = if (prefs(c).getInt("songSpeed", 100) == 150) 150 else 100
    fun noFail(c: Context) = prefs(c).getBoolean("noFail", false)
    fun buzz(c: Context) = prefs(c).getBoolean("buzz", true)
    fun loopClips(c: Context) = prefs(c).getBoolean("loopClips", true)
    /** The part of the music picked last time (a [com.cobrakeys.app.level.Part] name). */
    fun part(c: Context) = prefs(c).getString("part", "ALL") ?: "ALL"
}

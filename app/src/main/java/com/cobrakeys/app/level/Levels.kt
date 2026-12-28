package com.cobrakeys.app.level

import org.json.JSONArray
import org.json.JSONObject

/**
 * A song's finished levels as a small text file, so a level is made once and then stays exactly as it is:
 * everyone who plays the song from that file gets the same tiles, whatever version of the level maker
 * their app has. One list of [time ms, lane, hold ms] per difficulty.
 */
object Levels {
    /** Raised when the level maker changes; kept in the file to tell which maker built it. */
    const val MAKER = 4

    fun make(a: Analysis, durationMs: Int): Map<Difficulty, List<Note>> =
        Difficulty.entries.associateWith { LevelGenerator.generate(a, it, durationMs) }

    fun encode(levels: Map<Difficulty, List<Note>>, beats: FloatArray = FloatArray(0), bar: IntArray = intArrayOf(4, 0), theme: IntArray? = null): String {
        val all = JSONObject()
        for ((d, notes) in levels) {
            val arr = JSONArray()
            for (n in notes) arr.put(JSONArray().put(n.t).put(n.lane).put(n.hold).also { if (n.to != n.lane) it.put(n.to) })
            all.put(d.name, arr)
        }
        val ticks = JSONArray()
        for (b in beats) ticks.put(Math.round(b))
        return JSONObject().put("format", 1).put("maker", MAKER).put("lanes", LevelGenerator.LANES)
            .put("beats", ticks).put("bar", JSONArray().put(bar[0]).put(bar[1]))
            .also { if (theme != null) it.put("theme", JSONArray().put(theme[0]).put(theme[1])) }
            .put("levels", all).toString()
    }

    /** The song's look (key hue, background hue), as saved in [text]; null when the file has none. */
    fun decodeTheme(text: String): IntArray? = try {
        val arr = JSONObject(text).optJSONArray("theme")
        if (arr == null) null else intArrayOf(arr.getInt(0).coerceIn(0, 359), arr.getInt(1).coerceIn(0, 359))
    } catch (_: Exception) {
        null
    }

    /** Beats in a bar and the beat that starts one, as saved in [text]; null when the file has none. */
    fun decodeBar(text: String): IntArray? = try {
        val arr = JSONObject(text).optJSONArray("bar")
        if (arr == null || arr.getInt(0) !in 2..7) null else intArrayOf(arr.getInt(0), arr.getInt(1))
    } catch (_: Exception) {
        null
    }

    /** When the song's beats fall (ms), as saved in [text]; null when the file has none. */
    fun decodeBeats(text: String): FloatArray? = try {
        val arr = JSONObject(text).optJSONArray("beats")
        if (arr == null) null else FloatArray(arr.length()) { arr.getInt(it).toFloat() }
    } catch (_: Exception) {
        null
    }

    /** The levels in [text], or null when it isn't a level file this app can read. */
    fun decode(text: String): Map<Difficulty, List<Note>>? = try {
        val doc = JSONObject(text)
        if (doc.optInt("format") != 1 || doc.optInt("lanes") != LevelGenerator.LANES) null
        else {
            val all = doc.getJSONObject("levels")
            val out = HashMap<Difficulty, List<Note>>()
            for (d in Difficulty.entries) {
                val arr = all.optJSONArray(d.name) ?: continue
                out[d] = List(arr.length()) { i ->
                    val n = arr.getJSONArray(i)
                    val lane = n.getInt(1).coerceIn(0, LevelGenerator.LANES - 1)
                    Note(n.getInt(0), lane, n.getInt(2), n.optInt(3, lane).coerceIn(0, LevelGenerator.LANES - 1))
                }
            }
            out
        }
    } catch (_: Exception) {
        null
    }
}

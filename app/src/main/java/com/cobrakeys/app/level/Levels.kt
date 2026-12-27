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
    const val MAKER = 1

    fun make(a: Analysis, durationMs: Int): Map<Difficulty, List<Note>> =
        Difficulty.entries.associateWith { LevelGenerator.generate(a, it, durationMs) }

    fun encode(levels: Map<Difficulty, List<Note>>): String {
        val all = JSONObject()
        for ((d, notes) in levels) {
            val arr = JSONArray()
            for (n in notes) arr.put(JSONArray().put(n.t).put(n.lane).put(n.hold))
            all.put(d.name, arr)
        }
        return JSONObject().put("format", 1).put("maker", MAKER).put("lanes", LevelGenerator.LANES).put("levels", all).toString()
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
                    Note(n.getInt(0), n.getInt(1).coerceIn(0, LevelGenerator.LANES - 1), n.getInt(2))
                }
            }
            out
        }
    } catch (_: Exception) {
        null
    }
}

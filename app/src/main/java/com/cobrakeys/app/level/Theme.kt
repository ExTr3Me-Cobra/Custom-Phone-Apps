package com.cobrakeys.app.level

import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.File

/**
 * A song's own look: the colour of its keys and of its background, as two hues (0..359). Chosen once, when
 * the song's levels are made, and saved with them: from the cover picture when there is one (its strongest
 * colour for the keys, its next strongest for the background), otherwise from the song's name.
 */
object Theme {
    val usual = intArrayOf(141, 150)

    /** Keys are never gold (that is a hit) and never red (that is a miss): a hue too near either is moved off it. */
    fun clear(hue: Int): Int {
        val h = ((hue % 360) + 360) % 360
        return when {
            h in 30..47 -> 24
            h in 48..82 -> 90
            h >= 343 -> 328
            h <= 16 -> 22
            else -> h
        }
    }

    fun fromText(text: String): IntArray {
        var x = 1469598103934665603L
        for (c in text) x = (x xor c.code.toLong()) * 1099511628211L
        val key = clear(((x ushr 8) % 360).toInt())
        val away = 150 + ((x ushr 24) % 61).toInt()          // the background sits well away from the keys
        return intArrayOf(key, (key + away) % 360)
    }

    /** From what share of the picture each of 36 hue bands takes (weighted by how vivid it is); null for a grey picture. */
    fun fromBands(bands: FloatArray): IntArray? {
        val total = bands.sum()
        if (total <= 0f) return null
        var top = 0
        for (i in bands.indices) if (bands[i] > bands[top]) top = i
        if (bands[top] / total < 0.06f) return null
        val key = clear(top * 10 + 5)
        var second = -1
        for (i in bands.indices) {
            val apart = minOf(Math.abs(i - top), 36 - Math.abs(i - top))
            if (apart >= 5 && (second < 0 || bands[i] > bands[second])) second = i
        }
        val bg = if (second >= 0 && bands[second] / total > 0.04f) second * 10 + 5 else (key + 190) % 360
        return intArrayOf(key, bg)
    }

    fun fromCover(file: File): IntArray? = try {
        if (!file.exists()) null else {
            val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
            val bmp = BitmapFactory.decodeFile(file.path, opts)
            if (bmp == null) null else {
                val bands = FloatArray(36)
                val hsv = FloatArray(3)
                var y = 0
                while (y < bmp.height) {
                    var x = 0
                    while (x < bmp.width) {
                        Color.colorToHSV(bmp.getPixel(x, y), hsv)
                        if (hsv[1] > 0.25f && hsv[2] > 0.2f) bands[(hsv[0] / 10f).toInt().coerceIn(0, 35)] += hsv[1] * hsv[2]
                        x += 2
                    }
                    y += 2
                }
                var counted = (bmp.width / 2) * (bmp.height / 2)
                bmp.recycle()
                // A picture that is nearly all grey has no colour to take.
                if (bands.sum() < counted * 0.02f) null else fromBands(bands)
            }
        }
    } catch (_: Throwable) {
        null
    }
}

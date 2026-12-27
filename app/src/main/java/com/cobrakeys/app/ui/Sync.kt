package com.cobrakeys.app.ui

import android.content.Context
import com.cobrakeys.app.game.PlayerSound
import com.cobrakeys.app.game.Sound
import com.cobrakeys.app.game.TrackSound
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cobrakeys.app.data.Settings
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/** The click track the player taps along to: [CLICKS] clicks, [EVERY] ms apart, the first at [FIRST] ms. */
object SyncTrack {
    const val CLICKS = 16
    const val EVERY = 600
    const val FIRST = 1500
    /** The first few taps are the player finding the beat; they don't count. */
    const val WARM_UP = 4

    fun file(c: Context): File {
        val f = File(c.cacheDir, "sync-clicks.wav")
        if (f.length() > 1000) return f
        val sr = 22050
        val total = (FIRST + CLICKS * EVERY + 600) * sr / 1000
        val pcm = ShortArray(total)
        for (k in 0 until CLICKS) {
            val start = ((FIRST + k * EVERY).toLong() * sr / 1000).toInt()
            for (i in 0 until sr / 20) {
                pcm[start + i] = (sin(2 * PI * 1200 * i / sr) * exp(-i / (sr * 0.008)) * 26000).toInt().toShort()
            }
        }
        DataOutputStream(FileOutputStream(f).buffered()).use { o ->
            fun i32(v: Int) = o.writeInt(Integer.reverseBytes(v))
            fun i16(v: Int) = o.writeShort(java.lang.Short.reverseBytes(v.toShort()).toInt())
            o.writeBytes("RIFF"); i32(36 + total * 2); o.writeBytes("WAVEfmt "); i32(16); i16(1); i16(1)
            i32(sr); i32(sr * 2); i16(2); i16(16); o.writeBytes("data"); i32(total * 2)
            for (s in pcm) i16(s.toInt())
        }
        return f
    }

    /**
     * From how far each tap was from its click (ms, plus = after), the timing to use, or null when the taps
     * were too few or too uneven to trust.
     */
    fun result(errors: List<Int>): Int? {
        if (errors.size < 6) return null
        val s = errors.sorted()
        val middle = s[s.size / 2]
        val quarter = s[s.size * 3 / 4] - s[s.size / 4]
        if (quarter > 90) return null
        return (middle / 5f).let { Math.round(it) * 5 }.coerceIn(-300, 400)
    }
}

/**
 * "Tap along to the clicks": measures how late the sound reaches the player on the sound output in use now
 * (the phone's speaker, or Bluetooth), and sets Sound timing from it.
 */
@Composable
fun SyncSound(close: () -> Unit) {
    val context = LocalContext.current
    val where = if (Settings.bluetooth(context)) "Bluetooth sound" else "this phone's own sound"
    var run by remember { mutableIntStateOf(0) }
    var taps by remember { mutableIntStateOf(0) }
    var done by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<Int?>(null) }
    val errors = remember { ArrayList<Int>() }
    val holder = remember { arrayOfNulls<Sound>(1) }
    val lengthMs = SyncTrack.FIRST + SyncTrack.CLICKS * SyncTrack.EVERY + 300

    // The clicks are played by the very player the game uses, and taps are timed on the same clock the tiles
    // follow, so the delay measured here is the game's delay.
    DisposableEffect(run) {
        errors.clear(); taps = 0; done = false; outcome = null
        val path = SyncTrack.file(context).path
        val sound: Sound? = try { TrackSound(path, 0f) } catch (_: Exception) {
            try { PlayerSound(path) } catch (_: Exception) { null }
        }
        holder[0] = sound
        if (sound == null) done = true else sound.begin(1f)
        onDispose {
            holder[0]?.release()
            holder[0] = null
        }
    }
    LaunchedEffect(run) {
        while (!done) {
            delay(50)
            var sound = holder[0] ?: break
            if (sound.failed) {
                // The game's own player couldn't play the clicks: use the phone's, as the game would.
                sound.release()
                val plain = try { PlayerSound(SyncTrack.file(context).path) } catch (_: Exception) { null }
                holder[0] = plain
                if (plain == null) { done = true; break }
                errors.clear(); taps = 0
                plain.begin(1f)
                sound = plain
            }
            val now = System.nanoTime()
            val pos = sound.position(now)
            if (sound.ended(now) || (!pos.isNaN() && pos >= lengthMs)) {
                sound.pause()
                outcome = SyncTrack.result(errors)
                outcome?.let { Settings.setOffset(context, it) }
                done = true
            }
        }
    }

    /** Where the sound was, by the game's clock, at [uptimeMs] (when the finger landed). */
    fun positionAt(uptimeMs: Long): Double? {
        val p = holder[0] ?: return null
        val pos = p.position(uptimeMs * 1_000_000L)
        return if (pos.isNaN()) null else pos
    }

    AlertDialog(
        onDismissRequest = close,
        confirmButton = { TextButton(onClick = close) { Text(if (done && outcome != null) "Done" else "Close") } },
        dismissButton = { if (done) TextButton(onClick = { run++ }) { Text("Again") } },
        title = { Text("Sync the sound") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (!done) "Tap the box in time with the clicks you hear. Go by ear; there is nothing to watch."
                    else if (outcome == null) "Those taps were too few or too uneven to measure from. Tap once on every click, then it works."
                    else {
                        val v = outcome!!
                        "Set for $where: " + (if (v == 0) "no change needed." else if (v > 0) "the sound reaches you $v ms late, so tiles now come $v ms later."
                        else "tiles now come ${-v} ms earlier.") + " Perfect should now match what you hear."
                    },
                    fontSize = 14.sp,
                )
                Box(
                    Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(18.dp))
                        .background(if (done) Color(0xFF14211A) else Color(0xFF1E5C36))
                        .pointerInput(run) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    for (change in event.changes) if (change.changedToDown()) {
                                        val pos = positionAt(change.uptimeMillis) ?: continue
                                        val k = Math.round((pos - SyncTrack.FIRST) / SyncTrack.EVERY).toInt()
                                        val err = (pos - (SyncTrack.FIRST + k * SyncTrack.EVERY)).toInt()
                                        if (k in 0 until SyncTrack.CLICKS) {
                                            taps++
                                            if (k >= SyncTrack.WARM_UP && abs(err) < 290) errors += err
                                        }
                                    }
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (done) "Finished" else if (taps == 0) "Tap here" else "$taps",
                        fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        },
    )
}

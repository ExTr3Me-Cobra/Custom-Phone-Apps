package com.cobrakeys.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.cobrakeys.app.data.Settings
import com.cobrakeys.app.data.Song
import com.cobrakeys.app.game.MicCheck

/** "Check timing with the microphone": the phone plays the song, listens to itself, and measures the real delay. */
@Composable
fun MicCheckDialog(song: Song, close: () -> Unit) {
    val context = LocalContext.current
    val check = remember { MicCheck(context.applicationContext, song) }
    val windows = remember { mutableStateListOf<MicCheck.Window>() }
    var note by remember { mutableStateOf("") }
    var started by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var applied by remember { mutableStateOf<Int?>(null) }
    val where = if (Settings.bluetooth(context)) "Bluetooth" else "the phone's speaker"

    fun begin() {
        windows.clear(); done = false; applied = null; started = true
        check.onWindow = { windows += it }
        check.onNote = { text, end -> note = text; if (end) done = true }
        check.start()
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) begin() else note = "Without the microphone there is nothing to measure with."
    }
    DisposableEffect(Unit) { onDispose { check.stop() } }

    fun text(): String = buildString {
        append("Cobra Keys microphone check\n${song.title}, sound over $where, Sound timing was ${Settings.baseOffset(context)}\n")
        append(MicCheck.summary(windows)).append('\n')
        for (w in windows) append("${w.atMs / 1000} s: ${w.delayMs?.let { "${Math.round(it)} ms" } ?: "unclear"}\n")
    }

    AlertDialog(
        onDismissRequest = { check.stop(); close() },
        title = { Text("Check timing with the microphone") },
        confirmButton = {
            if (!started) TextButton(onClick = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
                else ask.launch(Manifest.permission.RECORD_AUDIO)
            }) { Text("Start") }
            else TextButton(onClick = { check.stop(); close() }) { Text(if (done) "Close" else "Stop") }
        },
        dismissButton = {
            if (started && windows.isNotEmpty()) TextButton(onClick = {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text()), "Send the result"))
            }) { Text("Send result") }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!started) Text(
                    "The game plays this song while the phone listens to itself, and measures how long after the game's clock " +
                        "the sound really comes out, all the way through the song. Nobody taps, so it shows what the phone and the " +
                        "earbuds do, not how well anyone plays.\n\n" +
                        "On the phone's speaker: turn the volume up and keep the room quiet.\n" +
                        "With earbuds: hold one earbud right against the bottom edge of the phone, where the microphone is.\n\n" +
                        "Nothing that is recorded is kept or sent anywhere.",
                    fontSize = 14.sp,
                ) else {
                    Text(MicCheck.summary(windows), fontSize = 14.sp)
                    Text(
                        note + "  " + windows.joinToString("  ") { w -> "${w.atMs / 1000}s: ${w.delayMs?.let { Math.round(it).toString() } ?: "?"}" },
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val v = MicCheck.suggestion(windows)
                    if (v != null && applied == null) TextButton(onClick = { Settings.setOffset(context, v); applied = v }) {
                        Text("Set Sound timing for $where to $v ms")
                    }
                    applied?.let { Text("Sound timing for $where is now $it ms.", fontSize = 13.sp) }
                }
            }
        },
    )
}

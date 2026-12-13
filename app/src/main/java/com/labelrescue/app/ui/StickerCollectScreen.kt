package com.labelrescue.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.labelrescue.app.StickerCollect
import com.labelrescue.app.camera.CameraScreen
import com.labelrescue.core.ups.UpsNumber

/** Developer Mode: photograph UPS stickers one after another and keep each with its checked 1Z number (see StickerCollect). */
@Composable
fun StickerCollectScreen(c: StickerCollect, onDone: () -> Unit) {
    val review by c.review.collectAsStateWithLifecycle()
    val kept by c.kept.collectAsStateWithLifecycle()
    val note by c.note.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    LaunchedEffect(note) { note?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_SHORT).show(); c.noteShown() } }
    val r = review
    if (r == null) {
        Column {
            Text("Kept: $kept. Hold the sticker inside the marks and take the photo.", Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
            var shot by remember { mutableStateOf<com.labelrescue.core.image.GrayImage?>(null) }
            CameraScreen(
                onFrame = { shot = it }, onBurstDone = { c.onShot(shot); shot = null }, sticker = true,
                onStillJpeg = c::onJpeg,
                onLiveRead = { f, lines, exact, raw, leader, conf, guide -> c.onLive(f, lines, exact, raw, leader, conf, guide) },
            )
        }
        return
    }
    var typed by remember(r.reader, r.live, r.busy) { mutableStateOf(r.reader?.number?.tracking ?: r.live?.tracking ?: "1Z") }
    val tags = remember(r.busy) { mutableStateListOf<String>() }
    var text by remember(r.busy) { mutableStateOf("") }
    var error by remember(r.busy) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (r.busy) {
            Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.padding(end = 12.dp)); Text("Reading the sticker...") }
            return@Column
        }
        Text("Reader: " + (r.reader?.let { "${it.number.grouped} (${(it.number.confidence * 100).toInt()}%, ${it.agreeing} of ${it.reads} reads)" } ?: "no 1Z read") +
            (r.error?.let { "\n$it" } ?: ""), style = MaterialTheme.typography.bodyMedium)
        Text("Live preview: " + (r.live?.let { "${it.tracking} (${it.frames} frames${if (it.fused) ", fused" else ""})" } ?: "no 1Z confirmed"), style = MaterialTheme.typography.bodyMedium)
        val clean = typed.filter { it.isLetterOrDigit() }.uppercase()
        val valid = UpsNumber.isValid(clean)
        OutlinedTextField(
            typed, { typed = it.uppercase(); error = null }, Modifier.fillMaxWidth(),
            label = { Text("1Z number exactly as printed on the sticker") },
            supportingText = { Text(if (valid) "Check digit OK" else "${clean.length} of 18 characters; check digit ${if (clean.length == 18) "fails" else "not checked yet"}") },
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            singleLine = true,
        )
        Text("What's unusual (tick all that fit):", style = MaterialTheme.typography.titleSmall)
        StickerCollect.TAGS.forEach { t ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(t in tags, { on -> if (on) tags += t else tags -= t })
                Text(t)
            }
        }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Note (optional)") })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button({ error = c.save(typed, true, tags.toList(), text) }, Modifier.fillMaxWidth(), enabled = valid) { Text("Save: number checked against the sticker") }
        OutlinedButton({ error = c.save(typed, false, tags.toList(), text) }, Modifier.fillMaxWidth()) { Text("Save: number not sure") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ c.retake() }, Modifier.weight(1f)) { Text("Retake") }
            OutlinedButton({ c.retake(); onDone() }, Modifier.weight(1f)) { Text("Done") }
        }
    }
}

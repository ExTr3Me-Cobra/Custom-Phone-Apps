package com.labelrescue.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.labelrescue.app.AppViewModel
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    ui: AppViewModel.SettingsUi,
    onSaveCrops: (Boolean) -> Unit = {},
    onExportTraining: () -> Unit = {},
    diagnosticLog: (Boolean) -> String? = { null },
    onClearCrops: () -> Unit = {},
    onQuickScan: (Boolean) -> Unit = {},
    onLearnFromIntact: (Boolean) -> Unit = {},
    onCollectBursts: (Boolean) -> Unit = {},
    onCollectStickers: () -> Unit = {},
    onLeaveDevMode: () -> Unit = {},
    /** What the next export holds, one line per kind with its count. */
    exportLines: List<String> = emptyList(),
    lastConfirmed: suspend () -> String? = { null },
    randomConfirmed: suspend (Boolean) -> String? = { null },
    /** Phone Speed Check: progress line or its numbers (null before the first run). */
    speedCheck: String? = null,
    onSpeedCheck: () -> Unit = {},
    /** Export Last Label: what it would send (null: nothing), and the button. */
    lastScanInfo: String? = null,
    onExportLast: () -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Developer mode", style = MaterialTheme.typography.titleLarge)
        Text(
            "On: training data, learn mode, logs, exports and every detail. User mode shows only the scan and its result, and keeps nothing of a scan. " +
                "To come back, tap the bottom-left corner of the start screen 20 times.",
            style = MaterialTheme.typography.bodySmall,
        )
        androidx.compose.material3.OutlinedButton(onClick = onLeaveDevMode, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text("Turn off developer mode")
        }
        Text("USPS / UPS lookup", style = MaterialTheme.typography.titleLarge)
        run {
            val c = androidx.compose.ui.platform.LocalContext.current
            var autoTrack by remember { mutableStateOf(com.labelrescue.app.TrackActivity.autoOn(c)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Auto mode (experimental)", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(autoTrack, { autoTrack = it; com.labelrescue.app.TrackActivity.setAuto(c, it) })
            }
            Text(
                if (autoTrack) "On: the app reads USPS's / UPS's page itself. One real package going to the label's ZIP is used at once; " +
                    "if it can't tell, a popup lists the real ones with their chances for you to check and pick. Applies in user mode too."
                else "Off: the page opens inside the app with arrows on what to tap (UPS: the USPS number, USPS: Copy); copying brings you back.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text("In-app browser test", style = MaterialTheme.typography.titleLarge)
        Text(
            "Opens the tracking page inside the app to see whether the site loads normally or blocks it, and draws a test highlight " +
                "around the number. The bar at the bottom says what happened (normal, BLOCK SIGNS, HTTP errors). Try a few times on mobile data and Wi-Fi.",
            style = MaterialTheme.typography.bodySmall,
        )
        var webNum by remember { mutableStateOf("") }
        LaunchedEffect(Unit) { if (webNum.isEmpty()) webNum = lastConfirmed().orEmpty() }
        OutlinedTextField(webNum, { webNum = it.filter { c -> c.isLetterOrDigit() }.uppercase() }, Modifier.fillMaxWidth(), label = { Text("Tracking number (from your confirmed history)") })
        val webCtx = androidx.compose.ui.platform.LocalContext.current
        var testZip by remember { mutableStateOf("") }
        OutlinedTextField(testZip, { testZip = it.filter(Char::isDigit).take(5) }, Modifier.fillMaxWidth(), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            label = { Text("Label ZIP for the 10-guess test (blank = ZIP not read)") })
        val webScope = androidx.compose.runtime.rememberCoroutineScope()
        fun pick(ups: Boolean) = webScope.launch {
            val n = randomConfirmed(ups)
            if (n != null) webNum = n
            else android.widget.Toast.makeText(webCtx, "No confirmed USPS numbers in your history yet.", android.widget.Toast.LENGTH_SHORT).show()
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.OutlinedButton(onClick = { pick(false) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Random USPS") }
            androidx.compose.material3.OutlinedButton(onClick = { pick(true) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Random UPS") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { com.labelrescue.app.TrackActivity.open(webCtx, uspsComUrl(listOf(webNum)), listOf(webNum)) }, enabled = webNum.length >= 10, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("USPS in-app") }
            Button(onClick = { com.labelrescue.app.TrackActivity.open(webCtx, "https://www.ups.com/track?loc=en_US&tracknum=" + webNum, listOf(webNum)) }, enabled = webNum.length >= 10, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("UPS in-app") }
        }
        Button(onClick = {
            val g = com.labelrescue.app.TrackActivity.guesses(webNum)
            // Made-up chances like the app's (the real one not always first), and the ZIP typed below.
            val p = g.map { if (it == webNum) 0.3 else 0.7 / (g.size - 1) }
            webCtx.startActivity(com.labelrescue.app.TrackActivity.intent(webCtx, uspsComUrl(g), g, p, listOfNotNull(testZip.takeIf { it.length == 5 }), real = webNum))
        }, enabled = webNum.length >= 20 && webNum.all { it.isDigit() }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text("USPS: 10 guesses, 1 real (like a damaged label)")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.OutlinedButton(onClick = {
                val t = com.labelrescue.app.WebTestLog.text(webCtx)
                webCtx.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("Label Rescue browser test log", "Label Rescue browser test log\n" + t.ifBlank { "(empty)" }))
                android.widget.Toast.makeText(webCtx, "Browser test log copied (${t.lines().size} lines). Paste it to Claude.", android.widget.Toast.LENGTH_SHORT).show()
            }, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("Copy browser log") }
            androidx.compose.material3.OutlinedButton(onClick = {
                com.labelrescue.app.WebTestLog.clear(webCtx)
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                android.webkit.WebStorage.getInstance().deleteAllData()
                android.widget.Toast.makeText(webCtx, "Browser log, cookies and site data cleared.", android.widget.Toast.LENGTH_SHORT).show()
            }, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("Clear log + site data") }
        }
        Text("Privacy", style = MaterialTheme.typography.titleLarge)
        Text(
            "Everything runs on this phone with bundled models. Scans never use the network. The app goes online only when you open USPS or UPS tracking (usps.com / ups.com, the numbers you look up). No accounts, no analytics: nothing you scan leaves the phone unless you share it.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("Scanning", style = MaterialTheme.typography.titleLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Quick scan", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(ui.quickScan, onQuickScan)
        }
        Text(
            "Reads the sharpest burst frames first and stops once two checks in a row agree on the same number with at least 80% confidence. " +
                "Hard labels still use every frame. Turn off to always use every frame.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Learn from intact labels", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(ui.learnFromIntact, onLearnFromIntact)
        }
        Text(
            "When a label's barcode reads cleanly, the app also reads the printed number (a few seconds more) and saves each digit " +
                "as a trusted training crop, labeled by the barcode. Nothing to type. Scan good labels from many shippers and printers, " +
                "then export the crops below. Stored only on this phone.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Collect burst samples", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(ui.collectBursts, onCollectBursts, enabled = !ui.burstsFull)
        }
        Text(
            "Keeps every frame of a scan once its number is proven, to test how many frames a scan needs and to build the Burst Merger: " +
                "30 damaged labels (barcode unreadable, number confirmed) and 10 perfect ones (barcode read at once). " +
                "Turns itself off for good when both are full. About 20 MB per scan, sent with the next export and then removed from the phone. " +
                (if (ui.burstsFull) "All collected." else "So far: ${ui.burstCounts}."),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Collect UPS stickers", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            androidx.compose.material3.OutlinedButton(onClick = onCollectStickers) { Text("Open") }
        }
        Text(
            "Photograph UPS stickers one after another (any kind: on top of other labels, damaged, new layouts). For each, check or type the 1Z " +
                "number and tick what's unusual. Keeps the photo, the last live preview frames, every reader pass, and one Character Crop per 1Z " +
                "character, to train a UPS sticker reader and learn sticker layouts. Sent with the next export, then removed from the phone. " +
                "Kept so far: ${ui.stickersKept}.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("On-device models", style = MaterialTheme.typography.titleLarge)
        Text("Bundled, offline. Only models that improved the accuracy benchmark are used. In use: ${ui.models}", style = MaterialTheme.typography.bodyMedium)
        androidx.compose.material3.OutlinedButton(onClick = onSpeedCheck, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Phone Speed Check") }
        Text(
            "Times each model on this phone (GPU, NNAPI, CPU with 1/2/4 threads, several copies at once) on a fixed test input, about a minute. " +
                "Numbers only; sent with the next export." + (speedCheck?.let { "\n\n$it" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Keep digit crops of confirmed labels for retraining", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(ui.saveCrops, onSaveCrops)
        }
        Text(
            "Stored only on this phone; nothing is uploaded. A digit is kept only if at least one reader (OCR, barcode or digit model) also read it that way, " +
                "so misaligned or wrongly confirmed crops are skipped. Crops from an intact label (learn mode) are marked trusted. Every export is checked crop by crop (re-cut, verified, wrong ones dropped) before training. " +
                "With this or learn mode on, a damaged barcode is also kept with its true number whenever that's known (a 2D code read it, or you confirmed or pasted it): " +
                "examples of real damage to improve the barcode decoder.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("Training data", style = MaterialTheme.typography.titleLarge)
        ExportContents(exportLines)
        Button(
            onClick = onExportTraining, enabled = exportLines.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) { Text("Export training data") }
        androidx.compose.material3.OutlinedButton(onClick = onExportLast, enabled = lastScanInfo != null, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text("Export Last Label")
        }
        Text(
            "Only the last scanned label, to send with an explanation of what went wrong: every frame, its full log, report entry and photo, " +
                "Barcode / Number Line / Data Matrix Crops, Digit Crops, barcode example and burst sample, as one ZIP in Downloads that deletes itself " +
                "in 10 minutes. Its data then leaves the phone, so the main export no longer holds it.\n" + (lastScanInfo ?: "No scan to export."),
            style = MaterialTheme.typography.bodySmall,
        )
        run {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val allowed = com.labelrescue.app.data.ExportCleanup.canSweepApks()
            androidx.compose.material3.OutlinedButton(onClick = {
                if (android.os.Build.VERSION.SDK_INT >= 30) runCatching {
                    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, android.net.Uri.parse("package:" + ctx.packageName)))
                }.onFailure { runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(if (allowed) "Downloaded APKs Are Deleted With Exports (on)" else "Also Delete Downloaded APKs")
            }
            Text(
                "With \"All files access\" allowed, the 10-minute export clean-up (and every app start) also deletes LabelRescue APK files of this " +
                    "version and older from Downloads. A newer APK you haven't installed yet stays. Nothing else is touched.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        androidx.compose.material3.OutlinedButton(onClick = onClearCrops, enabled = ui.cropCount > 0 || ui.barcodeCount > 0, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text("Delete crops and barcode examples")
        }
        Text("Diagnostic log", style = MaterialTheme.typography.titleLarge)
        var redact by remember { mutableStateOf(true) }
        val ctx = androidx.compose.ui.platform.LocalContext.current
        Text(
            "Everything the app read and decided for the last scan: OCR reads, barcode measurements, per-digit evidence and the ranked candidates. " +
                "It's in the export too, not redacted.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Checkbox(redact, { redact = it })
            Text("Hide names and addresses", style = MaterialTheme.typography.bodyMedium)
        }
        androidx.compose.material3.OutlinedButton(
            onClick = { diagnosticLog(redact)?.let { share(ctx, it.take(400_000)) } }, enabled = ui.hasDiagnosticLog,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) { Text(if (ui.hasDiagnosticLog) "Share last scan's log" else "No scan yet") }
        Text("Theme follows the system dark mode setting.", style = MaterialTheme.typography.bodySmall)
    }
}

/** The export's contents with counts, and what happens after (shared by Settings and the training report card). */
@Composable
fun ExportContents(lines: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(if (lines.isEmpty()) "Nothing to export yet." else "The export will hold:", style = MaterialTheme.typography.bodyMedium)
        for (l in lines) Text("•  $l", style = MaterialTheme.typography.bodySmall)
        if (lines.isNotEmpty()) Text("•  Bug report: why the app last stopped (Android's record), recent warnings and a summary of the problem scans", style = MaterialTheme.typography.bodySmall)
        Text(
            "Saved as a ZIP in Downloads (split into parts if over 30 MB): the file to send. After a successful export the phone keeps none of it " +
                "(logs included), and the ZIP deletes itself after 10 minutes.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

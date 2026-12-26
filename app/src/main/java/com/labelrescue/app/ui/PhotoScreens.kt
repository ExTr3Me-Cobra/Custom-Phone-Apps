package com.labelrescue.app.ui

import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.labelrescue.app.ResultState
import com.labelrescue.core.fusion.Progress
import com.labelrescue.core.fusion.RecoveryOutput
import com.labelrescue.core.fusion.Source

@Composable
fun ProcessingScreen(progress: Progress?, status: String?, onCancel: () -> Unit, live: List<String> = emptyList(), gauges: Boolean = false) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Developer Mode: live CPU use and temperature.
        if (gauges) DeviceGauges()
        if (progress != null && progress.total > 0) {
            LinearProgressIndicator({ (progress.done.toFloat() / progress.total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
        } else LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(progress?.phase ?: status ?: "Working…", style = MaterialTheme.typography.titleMedium)
        status?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        // Everything the pipeline reads and decides, scrolling by as it happens.
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        androidx.compose.runtime.LaunchedEffect(live.size, live.lastOrNull()) { if (live.isNotEmpty()) listState.scrollToItem(live.lastIndex) }
        androidx.compose.foundation.layout.Box(
            Modifier.weight(1f).fillMaxWidth()
                .background(androidx.compose.ui.graphics.Color(0xFF0B0F14), androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                .padding(8.dp),
        ) {
            androidx.compose.foundation.lazy.LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                items(live.size) { i ->
                    val l = live[i]
                    val color = when {
                        "FULL DECODE" in l || "early stop" in l -> androidx.compose.ui.graphics.Color(0xFF7CFC9A)
                        "=====" in l || "checkpoint" in l || "adaptive" in l -> androidx.compose.ui.graphics.Color(0xFF7FD4FF)
                        "barcode" in l || "420+" in l || "layout" in l -> androidx.compose.ui.graphics.Color(0xFFFFD27F)
                        else -> androidx.compose.ui.graphics.Color(0xFFB8C4CF)
                    }
                    Text(
                        l, color = color, maxLines = 2,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 10.sp, lineHeight = 12.sp),
                    )
                }
            }
        }
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Cancel") }
    }
}

@Composable
fun PhotoResultsScreen(
    state: ResultState?,
    noResult: RecoveryOutput?,
    actions: ResultActions,
    onManual: () -> Unit,
    /** Null: no retry button (the crop screen is hidden). */
    onRetry: (() -> Unit)?,
    reportCount: Int = 0,
    onExportTraining: () -> Unit = {},
    reportPhotos: Int = 0,
    reportPhoto: android.graphics.Bitmap? = null,
    exportLines: List<String> = emptyList(),
    /** A USPS number copied from ups.com, accepted by the user. */
    onUseUspsNumber: (com.labelrescue.core.usps.ParsedNumber) -> Unit = {},
    /** The 1Z number read from a photo of the UPS sticker, if one was taken. */
    stickerUps: com.labelrescue.core.ups.UpsNumber? = null,
    /** Developer Mode: save a typed/corrected UPS number (null in User Mode, which stores nothing). */
    onSaveUps: ((String, String) -> Boolean)? = null,
    /** The sticker question was already answered for this scan. */
    stickerAsked: Boolean = true,
    stickerBusy: Boolean = false,
    onStickerNo: () -> Unit = {},
    onStickerPhoto: () -> Unit = {},
    /** A UPS package with no USPS number: its 1Z as barcodes on the print screen. */
    onUpsBarcode: (String) -> Unit = {},
    /** UPS Only Label with a sure 1Z: the print screen by itself (the caller lets it happen once per scan). */
    onUpsAuto: (String) -> Unit = {},
    /** User mode: the number, USPS.com, the candidates, UPS when needed, and digit picking. Nothing else. */
    simple: Boolean = false,
    /** Developer Mode, a dual label: UPS not confirmed or skipped yet, so the USPS number can't be confirmed. */
    upsPending: Boolean = false,
    upsDone: Boolean = false,
    onSkipUps: (() -> Unit)? = null,
    /** The website found this USPS number; it prints once UPS is confirmed or skipped. */
    websiteWaiting: String? = null,
    /** Developer Mode home's UPS Sticker button: no label scan, only the sticker. */
    stickerOnly: Boolean = false,
) {
    // Both numbers unsure: ask for the UPS sticker, which has the 1Z number printed large.
    val out = state?.photo?.output ?: noResult
    val uspsConfNow = when {
        state == null -> 0.0
        state.ranking -> null
        out?.fullDecode != null -> 1.0
        else -> state.ranked?.best?.confidence ?: 0.0
    }
    val upsBest = out?.ups?.maxOfOrNull { it.confidence }
    // No whole UPS number read, but the label says UPS (SurePost, a partial 1Z…): the sticker has it.
    val upsUnsure = if (upsBest != null) upsBest < STICKER_BELOW else out?.labelText?.let(com.labelrescue.core.ups.UpsSigns::present) == true
    if (!stickerAsked && stickerUps == null && !stickerBusy && upsUnsure &&
        uspsConfNow != null && uspsConfNow < STICKER_BELOW
    ) {
        UpsStickerDialog(onNo = onStickerNo, onYes = onStickerPhoto)
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state == null && stickerOnly) {
            Text(if (stickerUps != null) "UPS number found" else "UPS Sticker", style = MaterialTheme.typography.titleLarge)
            if (stickerBusy) StickerBusyCard()
            if (stickerUps != null) UpsNumberCard(listOf(stickerUps), uspsConfidence = 0.0, state = null, onUse = onUseUspsNumber, simple = simple, sticker = stickerUps, onSaveUps = onSaveUps)
            else if (!stickerBusy) Text("No UPS number read yet.", style = MaterialTheme.typography.bodyLarge)
            if (stickerUps != null && com.labelrescue.core.ups.UpsNumber.isValid(stickerUps.tracking))
                Button(onClick = { onUpsBarcode(stickerUps.tracking) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Show / print the UPS barcode") }
            OutlinedButton(onClick = onStickerPhoto, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Take the sticker photo again") }
            return@Column
        }
        if (state == null) {
            val upsOnly = noResult?.ups?.any { !it.corrected } == true || noResult?.upsOnlyLabel == true
            Text(if (noResult?.upsOnlyLabel == true) "UPS label: no USPS number on it" else if (upsOnly) "UPS number found" else "No tracking number found.", style = MaterialTheme.typography.titleLarge)
            if (!simple) noResult?.notes?.forEach { Text(it) }
            if (stickerBusy) StickerBusyCard()
            noResult?.let { UpsNumberCard(listOfNotNull(stickerUps) + it.ups, uspsConfidence = 0.0, state = null, onUse = onUseUspsNumber, simple = simple, sticker = stickerUps, onSaveUps = onSaveUps) }
            // UPS Only Label: the 1Z read as-is (sticker first) goes to the print screen; none read = the sticker has it.
            if (noResult?.upsOnlyLabel == true) {
                val one = (listOfNotNull(stickerUps) + noResult.ups.filter { !it.corrected }.sortedByDescending { it.confidence })
                    .firstOrNull { com.labelrescue.core.ups.UpsNumber.isValid(it.tracking) }
                // Owner, Dec 24: a UPS number the app is sure of (>= 90%) goes straight to the print screen, once per scan;
                // not sure = the sticker is asked for, and its sure read goes there too.
                val sure = one?.takeIf { it.confidence >= STICKER_BELOW }
                if (sure != null) androidx.compose.runtime.LaunchedEffect(sure.tracking) { onUpsAuto(sure.tracking) }
                else if (!stickerAsked && stickerUps == null && !stickerBusy) UpsStickerDialog(onNo = onStickerNo, onYes = onStickerPhoto)
                if (one != null) Button(onClick = { onUpsBarcode(one.tracking) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Show / print the UPS barcode") }
                else if (!stickerBusy) {
                    Text("The UPS number could not be read from this label.", style = MaterialTheme.typography.bodyLarge)
                    OutlinedButton(onClick = onStickerPhoto, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Take a photo of the UPS sticker") }
                }
            }
            if (simple) {
                if (!upsOnly) Text("Try again with the label filling the corner marks, in good light.", style = MaterialTheme.typography.bodyLarge)
                return@Column
            }
            onRetry?.let { Button(onClick = it, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Crop and try again") } }
            OutlinedButton(onClick = onManual, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Type the digits I can read") }
            TrainingReportCard(reportCount, reportPhotos, reportPhoto, exportLines, onExportTraining)
            return@Column
        }
        // (How it was read, frame counts and timing are in the diagnostic log, not on screen.)
        state.photo?.output?.let { out ->
            // How sure the USPS number is: a full decode is certain; otherwise the top candidate's share.
            val uspsConf = if (out.fullDecode != null) 1.0 else state.ranked?.best?.confidence
            if (stickerBusy) StickerBusyCard()
            UpsNumberCard(listOfNotNull(stickerUps) + out.ups, uspsConf, state, onUseUspsNumber, simple = simple, sticker = stickerUps, onSaveUps = onSaveUps)
            // No whole 1Z read on a UPS label (its words, a partial 1Z, or a USPS number starting 9261 29): type it in.
            if (onSaveUps != null && stickerUps == null && out.ups.isEmpty() && !com.labelrescue.core.ups.UpsSigns.mailInnovationsOnly(out.labelText) && (out.labelText?.let(com.labelrescue.core.ups.UpsSigns::present) == true ||
                    listOf(out.fullDecode?.tracking, state.ranked?.best?.tracking).any(com.labelrescue.core.ups.UpsSigns::uspsStart))) UpsTypeInCard(onSaveUps)
            if (onSkipUps != null) UpsGate(upsPending, upsDone, onSkipUps, websiteWaiting)
        }
        ResultsPanel(state, actions, crops = state.photo?.crops.orEmpty(), cropNotes = state.photo?.cropNotes.orEmpty(), simple = simple,
            confirmBlocked = if (upsPending) "Confirm or skip the UPS number first." else null)
        if (!simple) TrainingReportCard(reportCount, reportPhotos, reportPhoto, exportLines, onExportTraining)
    }
}

/**
 * The training report: a short entry per scan (what the app read, per digit) plus the photo with
 * nothing whited out (training data isn't redacted). One button exports
 * everything for training to Downloads (see Settings for the rest).
 */
@Composable
private fun TrainingReportCard(count: Int, photoCount: Int, preview: android.graphics.Bitmap?, exportLines: List<String>, onExport: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Training report · $count scan${if (count == 1) "" else "s"} · $photoCount photo${if (photoCount == 1) "" else "s"}", style = MaterialTheme.typography.titleMedium)
            Text(
                "One short entry per scan, and its photo as taken (not redacted: it shows names and addresses). " +
                    "Check the photo below.",
                style = MaterialTheme.typography.bodySmall,
            )
            ExportContents(exportLines)
            if (preview != null) {
                androidx.compose.foundation.Image(
                    preview.asImageBitmap(), "Latest report photo",
                    Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                )
            }
            Button(onClick = onExport, enabled = count > 0, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Export training data") }
        }
    }
}

/** Ask for the UPS sticker when both the UPS and the USPS number are below this (owner, Dec 11: lowered from 96%). */
private const val STICKER_BELOW = 0.90

/** Large popup: "Is there a sticker like this?" with the example sticker. */
@Composable
private fun UpsStickerDialog(onNo: () -> Unit, onYes: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onNo,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        title = { Text("Is there a sticker like this on the package?", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.foundation.Image(
                    androidx.compose.ui.res.painterResource(com.labelrescue.app.R.drawable.ups_sticker_example),
                    "Example UPS sticker with the 1Z tracking number",
                    Modifier.fillMaxWidth().heightIn(max = 260.dp),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                )
                Text(
                    "Neither number on the label is clear enough. Most UPS packages carry this small sticker with the UPS " +
                        "tracking number (1Z…) printed on it. If you see one, take a photo of just the sticker.",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        },
        confirmButton = {
            Button(onClick = onYes, modifier = Modifier.heightIn(min = 56.dp)) { Text("Yes, take a photo", fontSize = 18.sp) }
        },
        dismissButton = {
            OutlinedButton(onClick = onNo, modifier = Modifier.heightIn(min = 56.dp)) { Text("No", fontSize = 18.sp) }
        },
    )
}

@Composable
private fun StickerBusyCard() {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Reading the UPS sticker…", style = MaterialTheme.typography.titleMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

/** Show "Find USPS tracking on UPS.com" when the UPS number is above this confidence ... */
private const val UPS_MIN_CONFIDENCE = 0.89
/** ... and the USPS number is below this one. */
private const val USPS_MAX_CONFIDENCE = 0.76

/** Close to UPS's brown and gold, not their exact trade dress. */
private val UpsBrown = androidx.compose.ui.graphics.Color(0xFF3B2016)
private val UpsGold = androidx.compose.ui.graphics.Color(0xFFFFB71B)

/**
 * The UPS 1Z number on the label, read offline (barcode or printed text, check digit valid).
 * When it is clearly readable and the USPS number isn't, a button opens ups.com's tracking page
 * for it inside the app (TrackActivity): auto mode reads the USPS number UPS names; guided mode
 * marks it, then USPS's Copy, and the copied number is offered from the clipboard as before.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun UpsNumberCard(
    ups: List<com.labelrescue.core.ups.UpsNumber>,
    uspsConfidence: Double?,
    state: ResultState?,
    onUse: (com.labelrescue.core.usps.ParsedNumber) -> Unit,
    /** User mode: only the "Find on UPS.com" button (and pasting what's copied there), when it applies. */
    simple: Boolean = false,
    /** The UPS sticker read (owner's sticker photo), if any: a saved number is marked as from the sticker. */
    sticker: com.labelrescue.core.ups.UpsNumber? = null,
    /** Developer Mode: save a typed or corrected UPS number for teaching UPS digit reading; false = check digit wrong. */
    onSaveUps: ((tracking: String, from: String) -> Boolean)? = null,
) {
    // User mode shows only numbers read as-is (a corrected read is too likely made up). Developer
    // Mode also lists corrected reads (marked) so they can be fixed and confirmed.
    val asRead = ups.filter { !it.corrected }.groupBy { it.tracking }.map { (_, v) -> v.maxBy { it.confidence } }.sortedByDescending { it.confidence }
    val all = (if (simple) asRead else ups.groupBy { it.tracking }.map { (_, v) -> v.maxBy { it.confidence } }.sortedByDescending { it.confidence })
    val u0 = all.firstOrNull() ?: return
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val key = u0.tracking
    var launched by androidx.compose.runtime.saveable.rememberSaveable(key) { androidx.compose.runtime.mutableStateOf(false) }
    /** The 1Z number ups.com knew (Developer Mode marks it). */
    var verified by androidx.compose.runtime.saveable.rememberSaveable(key) { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var selected by androidx.compose.runtime.saveable.rememberSaveable(key) { androidx.compose.runtime.mutableStateOf(0) }
    // Developer Mode: the selected number as edited by the owner (tap a character to change it).
    var typed by androidx.compose.runtime.saveable.rememberSaveable(key, selected) { androidx.compose.runtime.mutableStateOf(all.getOrElse(selected) { u0 }.tracking) }
    val track = rememberTrackLauncher(
        "ups",
        onNone = { AutoLookup.upsBusy = false },
        onNoAnswer = { AutoLookup.upsBusy = false },
        onStop = { AutoLookup.upsBusy = false },
        onUps = { n ->
            AutoLookup.upsBusy = false
            if (n != null) {
                verified = n
                // ups.com knows this 1Z (a real package): proven, so Developer Mode's dual-label lock opens at once,
                // also when UPS names no USPS number (the print screen then needs only the USPS confirmation).
                onSaveUps?.invoke(n, "website")
                all.indexOfFirst { it.tracking == n }.takeIf { it >= 0 }?.let { selected = it }
                typed = n
            }
        },
    ) { n ->
        launched = false; AutoLookup.upsBusy = false
        // (The 1Z ups.com knew was already counted as confirmed in onUps, so the USPS number prints.)
        onUse(n)
    }
    /** Up to 3 guesses, most likely first: ups.com is asked one at a time until it knows one. */
    fun openUps(first: String? = null) {
        val guesses = (listOfNotNull(first) + (if (simple) asRead else all).map { it.tracking }).distinct().take(3)
        if (guesses.isEmpty()) return
        launched = true
        AutoLookup.upsBusy = true
        track(com.labelrescue.app.TrackActivity.intent(ctx, com.labelrescue.app.TrackActivity.upsUrl(guesses[0]), guesses, dev = !simple))
    }
    // Auto look-up, once per scan. User mode: only when the USPS number can't be found (owner, Dec 5).
    // Developer Mode: always, first (the USPS look-up waits for it), so both numbers get verified.
    val base = androidx.compose.runtime.remember { AutoLookup.uspsNone }
    var autoUps by androidx.compose.runtime.saveable.rememberSaveable(key) { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(AutoLookup.uspsNone, state == null, AutoLookup.earlyBusy) {
        // Not while a mid-scan look-up is still open, and not for a 1Z ups.com was already asked about mid-scan.
        if (asRead.isNotEmpty() && !autoUps && !AutoLookup.earlyBusy && AutoLookup.upsAsked != asRead[0].tracking &&
            com.labelrescue.app.TrackActivity.autoOn(ctx) && (!simple || state == null || AutoLookup.uspsNone > base)) {
            autoUps = true
            openUps()
        }
    }
    androidx.compose.runtime.DisposableEffect(key) { onDispose { AutoLookup.upsBusy = false } }
    if (simple) {
        val showButton = u0.confidence > UPS_MIN_CONFIDENCE && uspsConfidence != null && uspsConfidence < USPS_MAX_CONFIDENCE
        if (!showButton) return
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FindOnUpsButton { openUps() }
            Text("Opens UPS inside the app and finds the USPS number for you.", style = MaterialTheme.typography.bodySmall)
            ClipboardPopup(state, listenAfterReturn = launched, onUse = onUse)
        }
        return
    }

    // Developer Mode: the same panel as the USPS one, on UPS brown.
    val u = all.getOrElse(selected) { u0 }
    val num = typed
    val valid = com.labelrescue.core.ups.UpsNumber.isValid(num)
    var picking by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Int?>(null) }
    var note by androidx.compose.runtime.saveable.rememberSaveable(key) { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val light = androidx.compose.ui.graphics.Color(0xFFF5EDE6)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = UpsBrown, contentColor = light)) {
            Column(Modifier.padding(16.dp).fillMaxWidth(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                Text("UPS · " + (if (selected == 0) "Best guess" else "Candidate ${selected + 1}"), style = MaterialTheme.typography.labelLarge, color = UpsGold)
                androidx.compose.foundation.layout.Spacer(Modifier.heightIn(min = 4.dp))
                // Big number; tap a character after "1Z" to change it.
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp, androidx.compose.ui.Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    var i = 0
                    for (g in listOf(2, 6, 2, 4, 4)) {
                        androidx.compose.foundation.layout.Row {
                            for (k in 0 until g) {
                                val pos = i + k
                                val c = num.getOrNull(pos) ?: '·'
                                val changed = pos < num.length && num[pos] != u.tracking.getOrNull(pos)
                                androidx.compose.foundation.layout.Box(
                                    Modifier.widthIn(min = 26.dp).heightIn(min = 52.dp)
                                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                                        .then(if (changed) Modifier.background(UpsGold.copy(alpha = 0.18f)) else Modifier)
                                        .then(if (pos >= 2) Modifier.clickable { picking = pos } else Modifier),
                                    contentAlignment = androidx.compose.ui.Alignment.Center,
                                ) {
                                    Text(
                                        c.toString(), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 32.sp,
                                        fontWeight = if (changed) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Normal,
                                        color = if (changed) UpsGold else light,
                                    )
                                }
                            }
                        }
                        i += g
                    }
                }
                androidx.compose.foundation.layout.Spacer(Modifier.heightIn(min = 8.dp))
                Text(
                    "${(u.confidence * 100).toInt()}% sure  ·  " + (if (u.source.contains("filled in")) "last character filled in from the check digit" else if (valid) "check digit valid" else "check digit WRONG"),
                    style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    color = if (valid) light else MaterialTheme.colorScheme.error,
                )
                Text(
                    "Read from the " + u.source +
                        (if (u.corrected) " · needed a correction: check every character" else "") +
                        (if (u.isUspsHandoff) " · Ground Saver / SurePost: delivered by USPS" else "") +
                        (if (verified == num) " · ✓ UPS.com knows this number" else ""),
                    style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Text("Tap a character to check it or pick a different one.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (onSaveUps != null) Button(onClick = {
            val from = if (sticker != null && sticker.tracking == num) "sticker" else "label"
            note = if (onSaveUps(num, from)) "UPS number confirmed." else "That isn't a valid UPS number (check digit). Check each character."
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)) {
            androidx.compose.material3.Icon(AppIcons.Check, null); androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
            Text("Mark UPS as confirmed", style = MaterialTheme.typography.titleMedium)
        }
        note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = if (it.startsWith("That")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
        FindOnUpsButton(if (all.size > 1) "Check top ${minOf(3, all.size)} on UPS.com" else "Check on UPS.com") { openUps(num.takeIf { com.labelrescue.core.ups.UpsNumber.isValid(it) }) }
        PasteNumberPanel(state, listenAfterReturn = launched, onUse = onUse)
        if (all.size > 1) {
            Text("Top UPS candidates (${all.size})", style = MaterialTheme.typography.titleMedium)
            for ((i, c) in all.take(20).withIndex()) {
                androidx.compose.foundation.layout.Row(
                    Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                        .background(if (i == selected) UpsBrown.copy(alpha = 0.6f) else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable { selected = i; typed = c.tracking; note = null }
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                ) {
                    Text(c.grouped, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, modifier = Modifier.weight(1f))
                    Text((if (verified == c.tracking) "✓ UPS.com  " else "") + (if (c.corrected) "corrected  " else "") + "${(c.confidence * 100).toInt()}%")
                }
            }
        }
    }
    picking?.let { pos ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { picking = null },
            title = { Text("Character ${pos + 1}") },
            text = {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (ch in "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ") {
                        OutlinedButton(onClick = {
                            typed = num.padEnd(18, '0').substring(0, pos) + ch + num.padEnd(18, '0').substring(pos + 1)
                            note = null; picking = null
                        }, modifier = Modifier.heightIn(min = 44.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) {
                            Text(ch.toString(), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                        }
                    }
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { picking = null }) { Text("Close") } },
        )
    }
}

/** Developer Mode: type in or correct the UPS digits and save them (teaches UPS digit reading). */
@Composable
private fun UpsSaveField(typed: String, onTyped: (String) -> Unit, fromSticker: Boolean, onSaveUps: (String, String) -> Boolean) {
    var note by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    androidx.compose.material3.OutlinedTextField(
        typed, { onTyped(it.filter { c -> c.isLetterOrDigit() }.uppercase().take(18)); note = null },
        Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Correct UPS number (1Z…)") },
    )
    Button(onClick = {
        note = if (onSaveUps(typed, if (fromSticker) "sticker" else "label")) "Saved." else "That isn't a valid UPS number (check digit). Check each digit."
    }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Save UPS number") }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}

/** Developer Mode, a dual label: skip UPS (can't confirm, no sticker), or its done state. */
@Composable
private fun UpsGate(pending: Boolean, done: Boolean, onSkip: () -> Unit, websiteWaiting: String? = null) {
    if (pending && websiteWaiting != null) Text("The website found ${com.labelrescue.core.usps.TrackingFormat.grouped(websiteWaiting)}. " +
        "Confirm the UPS number (or skip it) and it prints.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
    if (pending) OutlinedButton(onClick = onSkip, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Skip UPS (can't confirm / no sticker)") }
    else if (done) Text("UPS done: the USPS number can be confirmed now.", style = MaterialTheme.typography.bodySmall)
}

/** Developer Mode, a UPS label with no whole 1Z number read: type it in from the label or sticker. */
@Composable
private fun UpsTypeInCard(onSaveUps: (String, String) -> Boolean) {
    var typed by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("1Z") }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("UPS label: no whole UPS number read", style = MaterialTheme.typography.titleMedium)
            UpsSaveField(typed, { typed = it }, fromSticker = false, onSaveUps)
        }
    }
}

/** "Find USPS tracking on UPS.com": brown with gold lettering, gently pulsing, with a sweeping shine. */
@Composable
private fun FindOnUpsButton(label: String = "Find USPS tracking on UPS.com", onClick: () -> Unit) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "ups")
    val pulse by t.animateFloat(
        1f, 1.035f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(900), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "pulse",
    )
    val shine by t.animateFloat(
        -0.3f, 1.3f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(2200, easing = androidx.compose.animation.core.LinearEasing)),
        label = "shine",
    )
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .graphicsLayer { scaleX = pulse; scaleY = pulse }
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
            .background(UpsBrown)
            .drawWithContent {
                drawContent()
                val x = size.width * shine
                drawRect(
                    androidx.compose.ui.graphics.Brush.linearGradient(
                        listOf(androidx.compose.ui.graphics.Color.Transparent, UpsGold.copy(alpha = 0.35f), androidx.compose.ui.graphics.Color.Transparent),
                        start = androidx.compose.ui.geometry.Offset(x - 120f, 0f), end = androidx.compose.ui.geometry.Offset(x + 120f, size.height),
                    ),
                )
            }
            .border(2.dp, UpsGold.copy(alpha = 0.7f), androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        Text(label, color = UpsGold, style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
    }
}

@Composable
private fun EvidenceSummary(out: RecoveryOutput) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val full = out.fullDecode
            if (full != null) {
                Text("Read directly from the ${if (out.fullDecodeBy?.contains("data matrix") == true) "2D code" else "barcode"}", style = MaterialTheme.typography.titleMedium)
                Text("Check digit valid · ${out.fullDecodeBy}", style = MaterialTheme.typography.bodySmall)
                if (out.fullDecodeOnce) Text("Read only once and the printed number doesn't back it: check it on USPS before using it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            } else {
                Text("Recovered from: " + out.perSource.keys.joinToString(" + ") { it.label }, style = MaterialTheme.typography.titleMedium)
                val rec = out.recovered.filter { it.rawConfidence < 0.9 }
                if (rec.isNotEmpty()) {
                    Text(
                        "Barcode checksum filled in digit " + rec.joinToString(", ") { "${it.position + 1} = ${it.digit} (${formatPct(it.confidence * 100)})" },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (Source.BARCODE_PARTIAL !in out.perSource) Text("No usable barcode signal; using the printed digits.", style = MaterialTheme.typography.bodySmall)
            }
            out.zip?.let { Text("Destination ZIP from barcode: $it", style = MaterialTheme.typography.bodySmall) }
            val hints = out.serviceHints
            if (hints.isNotEmpty()) Text("Label says: " + hints.joinToString { it.service }, style = MaterialTheme.typography.bodySmall)
            val s = out.stats
            Text(
                "${s.frames} frames · ${s.variants} image variants · ${s.ocrReads} OCR reads · ${s.barcodeMeasurements} barcode scans · ${s.millis / 1000.0}s",
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

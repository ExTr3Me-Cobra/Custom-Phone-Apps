package com.labelrescue.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import android.widget.Toast
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.labelrescue.app.AppViewModel
import com.labelrescue.app.camera.CameraScreen
import com.labelrescue.app.camera.CropScreen

enum class Screen(val title: String) {
    HOME("Label Rescue"), MANUAL("Type digits"), CAMERA("Scan label"), CROP("Crop (optional)"), PROCESSING("Recovering"), RESULTS("Results"),
    HISTORY("Confirmed history"), SETTINGS("Settings"), BARCODE("Barcode"), STICKER("UPS sticker"), STICKER_COLLECT("Collect UPS stickers")
}

/**
 * The crop screen (drag boxes around the barcode and number) is hidden: the app locates both
 * itself, and a hand-drawn barcode box skipped the quick read and could cut the quiet zone the
 * damaged-barcode reader needs. Kept, unreachable, for development; true brings it back.
 */
private const val SHOW_CROP_SCREEN = false

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabelRescueApp(vm: AppViewModel = viewModel()) {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    var barcodeNumber by rememberSaveable { mutableStateOf<String?>(null) }
    /** Developer Mode, a dual label: a USPS number confirmed while UPS was still pending prints once UPS is done. */
    var afterUps by rememberSaveable { mutableStateOf<String?>(null) }
    /**
     * Prints at once in every mode (owner, Dec 15): Developer Mode's Training Pass runs in the background
     * (AppViewModel.queueTraining) and keeps the scan's training data on its own.
     */
    fun goPrint(t: String) {
        afterUps = null
        barcodeNumber = t; screen = Screen.BARCODE
    }
    // UPS Only Label: the jump to the print screen happens once per scan (Back must not bounce forward again).
    var upsAutoPrinted by rememberSaveable { mutableStateOf<String?>(null) }
    val onScanResult = { upsAutoPrinted = null; screen = Screen.RESULTS }
    /**
     * A number copied from USPS.com or ups.com and accepted: USPS confirmed it, so it goes straight to the
     * barcode screen in every mode (owner, Dec 16: the website is the confirmation). Developer Mode also shows
     * it in the scan's result when it fits one; a label whose scan stopped at the UPS number has no USPS result
     * to fit it into, and still prints (it used to open the typing screen, which never reached the print screen).
     */
    fun useCopied(n: com.labelrescue.core.usps.ParsedNumber) {
        vm.useUspsNumber(n)
        // Developer Mode, a dual label: the UPS number is confirmed or skipped first (owner, Dec 14).
        if (upsPendingNow(vm, n.tracking) && screen != Screen.PROCESSING) { afterUps = n.tracking; screen = Screen.RESULTS }
        else goPrint(n.tracking)
    }
    val dev by vm.devMode.collectAsStateWithLifecycle()
    // Mid-scan website check (owner, Dec 12): a barcode read once, or the top 3 at 50%+, looked up on USPS.com
    // while the scan runs. Taken (AutoTake rule, or the person picks) -> scan cancelled, number printed.
    val early by vm.earlyCheck.collectAsStateWithLifecycle()
    val earlyFailed = { vm.earlyCheck.value?.let { vm.earlyCheckFailed(it) }; Unit }
    // The 1Z that ups.com knew in a mid-scan UPS check (it then named the USPS number): proven, so it counts as confirmed.
    var earlyUps by remember { mutableStateOf<String?>(null) }
    /** Developer Mode dual label: the USPS number a mid-scan website check proved while UPS was still unconfirmed. */
    var earlyHeld by rememberSaveable { mutableStateOf<String?>(null) }
    // A mid-scan check that returned no USPS number. If it was ups.com and it knows the 1Z (a real UPS package), the
    // UPS number is proven all the same: Developer Mode counts it as confirmed, and a USPS answer kept back for it
    // prints at once (dual label: both are confirmed now).
    val earlyNone = {
        val u = earlyUps; earlyUps = null
        val held = earlyHeld?.let { com.labelrescue.core.usps.LabelFit.findUsps(it) }
        if (u != null && vm.devMode.value && vm.confirmUps(u, "website") && held != null && vm.running.value) {
            earlyHeld = null; vm.earlyTaken(); vm.useUspsNumber(held); goPrint(held.tracking)
        } else earlyFailed()
    }
    val earlyTrack = rememberTrackLauncher("early", onNone = earlyNone, onNoAnswer = earlyFailed, onStop = { vm.stopEarly() }, onUps = { earlyUps = it }) { n ->
        earlyUps?.let { if (vm.devMode.value) vm.confirmUps(it, "website"); earlyUps = null }
        // A clean barcode read already went to printing: it stands (a different website answer is ignored).
        if (screen == Screen.BARCODE && barcodeNumber != null && barcodeNumber != n.tracking) { earlyFailed(); return@rememberTrackLauncher }
        // Developer Mode, a dual label (UPS reads seen, UPS not confirmed yet): nothing prints until both numbers are
        // confirmed (owner, Dec 16). The USPS answer is kept, the scan goes on (the UPS check may be next in line), and
        // the results screen prints it once UPS is confirmed or skipped.
        if (vm.devMode.value && vm.running.value && vm.upsLive.value != null && !vm.upsDone.value) {
            com.labelrescue.app.data.CrashLog.note("mid-scan USPS answer ${n.tracking} kept until UPS is confirmed (dual label)")
            earlyHeld = n.tracking
            // Straight on to ups.com with the best 1Z read so far (barcode, or the printed reads' vote when its check digit holds).
            vm.upsLive.value?.let { l -> l.barcode ?: l.vote.takeIf(com.labelrescue.core.ups.UpsNumber::isValid) }
                ?.takeIf { it != AutoLookup.upsAsked }?.let { vm.askUpsNext(it) }
            earlyFailed(); return@rememberTrackLauncher
        }
        // Developer Mode: prints like User Mode; the scan's Training Pass runs in the background.
        if (vm.devMode.value && vm.running.value) { vm.earlyTaken(); vm.useUspsNumber(n); goPrint(n.tracking); return@rememberTrackLauncher }
        vm.cancelRecovery(); useCopied(n)
    }
    val earlyCtx = androidx.compose.ui.platform.LocalContext.current
    // A barcode read once that the printed number doesn't back: checked on USPS.com before printing (owner, Dec 12).
    val onceTrack = rememberTrackLauncher("once", onNone = { AutoLookup.uspsNone++ }) { n -> useCopied(n) }
    androidx.compose.runtime.LaunchedEffect(early) {
        AutoLookup.earlyBusy = early != null
        // Whichever number the scan was sure of first is looked up first: USPS.com for a USPS number, ups.com for a 1Z.
        // The same 1Z is asked on ups.com only once per scan.
        early?.takeIf { it.ups && it.numbers[0] == AutoLookup.upsAsked && vm.markEarlyOpened(it) }?.let { vm.earlyCheckFailed(it); return@LaunchedEffect }
        early?.takeIf { vm.markEarlyOpened(it) }?.let { l -> if (l.ups) AutoLookup.upsAsked = l.numbers[0]; earlyTrack(com.labelrescue.app.TrackActivity.intent(earlyCtx,
            if (l.ups) com.labelrescue.app.TrackActivity.upsUrl(l.numbers[0]) else uspsComUrl(l.numbers), l.numbers, l.confidences,
            l.zips, dev = dev, midScan = true)) }
    }
    /** User mode: the clean barcode read that already went straight to printing (once per scan). */
    var cleanShown by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var askDiscard by remember { mutableStateOf(false) }
    fun back() {
        if (screen == Screen.STICKER_COLLECT) {
            if (vm.stickerCollect.review.value != null) vm.stickerCollect.retake() else { screen = Screen.SETTINGS; vm.loadSettings() }
            return
        }
        // A sticker-only read with nothing read yet: Back from the sticker camera goes home.
        if (screen == Screen.STICKER && vm.stickerOnly.value && vm.stickerUps.value == null && !vm.stickerBusy.value && vm.photo.state.value == null) { screen = Screen.HOME; return }
        if (screen == Screen.BARCODE || screen == Screen.STICKER) { screen = Screen.RESULTS; return }
        // User mode: scan → reading → result, and back to the start (the scan is forgotten).
        if (!dev) {
            if (screen == Screen.PROCESSING) vm.cancelRecovery()
            if (screen == Screen.RESULTS || screen == Screen.PROCESSING) vm.endScan()
            screen = Screen.HOME
            return
        }
        screen = when (screen) {
            Screen.CROP -> Screen.HOME
            Screen.PROCESSING -> { vm.cancelRecovery(); if (SHOW_CROP_SCREEN) Screen.CROP else Screen.HOME }
            Screen.RESULTS -> if (SHOW_CROP_SCREEN) Screen.CROP else Screen.HOME
            else -> Screen.HOME
        }
    }
    BackHandler(enabled = screen != Screen.HOME) { back() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isNotEmpty()) vm.importUris(uris) {
            if (SHOW_CROP_SCREEN) screen = Screen.CROP
            else { screen = Screen.PROCESSING; vm.startRecovery(onScanResult) }
        }
    }
    fun pickPhotos() = picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let(vm::exportHistory) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importHistory) }
    val ctx = LocalContext.current
    val message by vm.message.collectAsStateWithLifecycle()
    LaunchedEffect(message) { message?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show(); vm.messageShown() } }
    if (askDiscard) androidx.compose.material3.AlertDialog(
        onDismissRequest = { askDiscard = false },
        title = { Text("Discard this scan?") },
        text = { Text("Everything from it is forgotten: the photos, the digits it read, your picks, and anything it saved for training. You go back to the start.", style = androidx.compose.material3.MaterialTheme.typography.bodyLarge) },
        confirmButton = { androidx.compose.material3.Button(onClick = { askDiscard = false; vm.discardScan { screen = Screen.HOME } }) { Text("Discard") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { askDiscard = false }) { Text("Keep it") } },
    )
    // An export too big for one upload was split: say so plainly, with the number of files.
    val split by vm.splitExport.collectAsStateWithLifecycle()
    split?.let { sp ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {},
            title = { Text("Export saved as ${sp.parts} files", style = androidx.compose.material3.MaterialTheme.typography.headlineSmall) },
            text = {
                androidx.compose.foundation.layout.Column {
                    Text("It was too big for one upload, so it was split into ${sp.parts} files, each under 30 MB.", style = androidx.compose.material3.MaterialTheme.typography.bodyLarge)
                    Text("\nSend all ${sp.parts}. They're in ${sp.where}, named …-part1of${sp.parts}.zip to …-part${sp.parts}of${sp.parts}.zip.", style = androidx.compose.material3.MaterialTheme.typography.bodyLarge)
                    Text("\nThey delete themselves in 10 minutes.", style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = { androidx.compose.material3.Button(onClick = vm::splitExportShown) { Text("OK, I'll send all ${sp.parts}") } },
        )
    }
    // A new scan starts clean: the same label scanned twice in a row prints on its own the second time too
    // (cleanShown used to keep the last scan's number, so the repeat stayed on the results screen).
    LaunchedEffect(screen) { if (screen == Screen.HOME || screen == Screen.CAMERA) { cleanShown = null; AutoLookup.upsAsked = null; earlyHeld = null } }
    LaunchedEffect(screen) { if (screen == Screen.HOME) afterUps = null; com.labelrescue.app.data.CrashLog.note("screen ${screen.name}"); if (screen == Screen.SETTINGS) vm.loadSettings() }
    // The progress screen with no scan running and no error to show: Android closed the app while
    // it was away (the screen is restored, the pictures and the scan are not), or no pictures came.
    // Leave it instead of showing "Working…" forever.
    val running by vm.running.collectAsStateWithLifecycle()
    val trainCount by vm.trainCount.collectAsStateWithLifecycle()
    LaunchedEffect(screen, running) {
        if (screen != Screen.PROCESSING || running) return@LaunchedEffect
        kotlinx.coroutines.delay(500)
        if (screen == Screen.PROCESSING && !vm.running.value && vm.status.value == null) {
            com.labelrescue.app.data.CrashLog.note("progress screen without a scan: back to home")
            if (vm.message.value == null) vm.showMessage("The scan was interrupted (the phone closed the app). Please scan again.")
            screen = Screen.HOME
        }
    }
    val reportCount by vm.reportCount.collectAsStateWithLifecycle()
    val reportPhoto by vm.reportPhoto.collectAsStateWithLifecycle()
    val reportPhotos by vm.reportPhotos.collectAsStateWithLifecycle()
    val exportLines by vm.exportLines.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshReportCount() }

    // Closing animation (owner, Dec 14): leaving the live scan view for the answer, the number zooms into the next screen.
    var outro by remember { mutableStateOf<String?>(null) }
    val lastScreen = remember { arrayOf(screen) }
    if (lastScreen[0] != screen) {
        if (lastScreen[0] == Screen.PROCESSING && (screen == Screen.RESULTS || screen == Screen.BARCODE))
            outro = if (screen == Screen.BARCODE) barcodeNumber else vm.answerNumber()
        lastScreen[0] = screen
    }
    Box(Modifier.fillMaxSize()) {
    Scaffold(
        topBar = {
            if (screen != Screen.HOME && screen != Screen.CAMERA && screen != Screen.BARCODE && screen != Screen.PROCESSING) TopAppBar(
                title = { Text(screen.title) },
                navigationIcon = { IconButton(onClick = { back() }) { Icon(AppIcons.ArrowBack, "Back") } },
                // Forget this scan entirely (photos, digits, picks, anything saved from it).
                actions = {
                    if (screen == Screen.PROCESSING || screen == Screen.RESULTS || screen == Screen.MANUAL)
                        androidx.compose.material3.TextButton(onClick = { askDiscard = true }) { Text("Discard scan", style = androidx.compose.material3.MaterialTheme.typography.titleMedium) }
                },
            )
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (screen) {
                Screen.HOME -> if (!dev) UserHomeScreen(
                    onScan = { vm.clearFrames(); screen = Screen.CAMERA },
                    onDeveloperMode = { vm.setDevMode(true) },
                ) else HomeScreen(
                    onScan = { vm.clearFrames(); screen = Screen.CAMERA },
                    onImport = { vm.clearFrames(); pickPhotos() },
                    onManual = { screen = Screen.MANUAL },
                    onUpsSticker = { if (vm.startStickerOnly()) screen = Screen.STICKER },
                    onHistory = { screen = Screen.HISTORY }, onSettings = { screen = Screen.SETTINGS },
                    trainingScans = trainCount,
                )
                Screen.MANUAL -> {
                    val text by vm.manualText.collectAsStateWithLifecycle()
                    val err by vm.manualError.collectAsStateWithLifecycle()
                    val st by vm.manual.state.collectAsStateWithLifecycle()
                    ManualScreen(
                        text, vm::onManualText, err, st,
                        ResultActions(
                            vm.manual::pick, vm.manual::unpick, vm.manual::select,
                            onConfirm = { vm.confirm(it, "manual"); goPrint(it) },   // a confirmed typed number prints, like a scanned one
                            // A number the website proved from the typing screen prints too (it used to only fill in the digits).
                            onUseNumber = { n -> useCopied(n) },
                        ),
                    )
                }
                Screen.CAMERA -> CameraScreen(onFrame = vm::addFrame, onBurstDone = {
                    // Straight to reading (the crop screen is hidden; see SHOW_CROP_SCREEN).
                    if (dev && SHOW_CROP_SCREEN) screen = Screen.CROP
                    else { screen = Screen.PROCESSING; vm.startRecovery(onScanResult) }
                }, liveFinish = !dev)
                Screen.STICKER -> {
                    var shot by remember { mutableStateOf<com.labelrescue.core.image.GrayImage?>(null) }
                    // The 1Z the preview confirmed arrives only once the photo is taken (CameraScreen.onUpsLive), right before onBurstDone.
                    var live by remember { mutableStateOf<com.labelrescue.core.ups.UpsLiveConfirm.Confirmed?>(null) }
                    CameraScreen(onFrame = { shot = it }, onBurstDone = {
                        val l = live
                        if (l != null) vm.useLiveUpsSticker(l, shot)
                        else shot?.let(vm::readUpsStickerImage) ?: vm.showMessage("No sticker photo was taken.")
                        screen = Screen.RESULTS
                    }, sticker = true, onUpsLive = { live = it },
                        onLiveRead = if (dev) { f, lines, exact, raw, leader, conf, guide -> vm.onStickerLive(f, lines, exact, raw, leader, conf, guide) } else null)
                }
                Screen.STICKER_COLLECT -> StickerCollectScreen(vm.stickerCollect, onDone = { screen = Screen.SETTINGS; vm.loadSettings() })
                Screen.CROP -> {
                    val preview by vm.preview.collectAsStateWithLifecycle()
                    val frames by vm.frames.collectAsStateWithLifecycle()
                    val bc by vm.barcodeCrop.collectAsStateWithLifecycle()
                    val nc by vm.numberCrop.collectAsStateWithLifecycle()
                    val p = preview
                    if (p == null) Text("No photo yet.", Modifier.padding(16.dp))
                    else CropScreen(p, frames.size, bc, nc, vm::setCrops,
                        onStart = { screen = Screen.PROCESSING; vm.startRecovery(onScanResult) },
                        onAddMore = { pickPhotos() })
                }
                Screen.PROCESSING -> {
                    val status by vm.status.collectAsStateWithLifecycle()
                    val progress by vm.progress.collectAsStateWithLifecycle()
                    val live by vm.liveLog.collectAsStateWithLifecycle()
                    val digits by vm.liveDigits.collectAsStateWithLifecycle()
                    val crops by vm.liveCrops.collectAsStateWithLifecycle()
                    val photo by vm.preview.collectAsStateWithLifecycle()
                    val step2 by vm.step2.collectAsStateWithLifecycle()
                    val ups by vm.upsLive.collectAsStateWithLifecycle()
                    LiveScanView(progress, status, live, digits, crops, photo, vm.scanStartedAt, web = early != null, webUps = early?.ups == true, onCancel = { back() }, gauges = dev, step2 = step2, ups = ups)
                }
                Screen.HISTORY -> {
                    val items by vm.history.collectAsStateWithLifecycle()
                    val learned by vm.learned.collectAsStateWithLifecycle()
                    HistoryScreen(
                        items, learned, vm::deleteConfirmed, vm::clearHistory,
                        onExport = { exporter.launch("label-rescue-history.json") },
                        onImport = { importer.launch(arrayOf("application/json", "text/plain", "*/*")) },
                    )
                }
                Screen.SETTINGS -> {
                    val ui by vm.settingsUi.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { vm.refreshExportLines() }
                    SettingsScreen(
                        ui, vm::setSaveCrops,
                        vm::exportTrainingData, vm::diagnosticLog, vm::clearTrainingCrops,
                        onQuickScan = vm::setQuickScan,
                        onLearnFromIntact = vm::setLearnFromIntact,
                        onCollectBursts = vm::setCollectBursts,
                        onCollectStickers = { vm.stickerCollect.open(); screen = Screen.STICKER_COLLECT },
                        onLeaveDevMode = { vm.setDevMode(false); screen = Screen.HOME },
                        exportLines = exportLines,
                        lastConfirmed = vm::lastConfirmed,
                        randomConfirmed = vm::randomConfirmed,
                        speedCheck = vm.speedCheck.collectAsStateWithLifecycle().value,
                        onSpeedCheck = vm::runSpeedCheck,
                        lastScanInfo = vm.lastScanInfo.collectAsStateWithLifecycle().value,
                        onExportLast = vm::exportLastScan,
                    )
                }
                Screen.BARCODE -> {
                    val t = barcodeNumber
                    // The ZIP only when the barcode itself proved it (a guessed ZIP would mis-sort the package).
                    val full = vm.photo.state.collectAsStateWithLifecycle().value?.photo?.output?.fullDecode
                    if (t != null) BarcodeScreen(
                        t, full?.zip?.takeIf { full.tracking == t },
                        onBack = { screen = Screen.RESULTS },
                        // Done confirms the number shown (owner, Dec 16); a number already confirmed is not saved twice.
                        onDone = { if (dev && vm.photo.state.value?.photo?.output != null && !com.labelrescue.core.usps.BarcodeImages.isUps(t)) vm.confirm(t, "photo"); vm.endScan(); AutoLookup.badBarcode = null; screen = Screen.HOME },
                        role = com.labelrescue.app.data.UserRole.current(androidx.compose.ui.platform.LocalContext.current),
                        badBarcode = AutoLookup.badBarcode == t,
                    )
                }
                Screen.RESULTS -> {
                    val st by vm.photo.state.collectAsStateWithLifecycle()
                    // User mode: a barcode read cleanly (certain) skips the online check and goes right to print.
                    val outNow = st?.photo?.output
                    val clean = outNow?.fullDecode?.tracking?.takeIf { !outNow.fullDecodeOnce }
                    val once = outNow?.fullDecode?.tracking?.takeIf { outNow.fullDecodeOnce }
                    androidx.compose.runtime.LaunchedEffect(once) {
                        if (once != null && cleanShown != once && com.labelrescue.app.TrackActivity.autoOn(earlyCtx)) {
                            cleanShown = once
                            onceTrack(com.labelrescue.app.TrackActivity.intent(earlyCtx, uspsComUrl(listOf(once)), listOf(once), listOf(1.0),
                                labelZips(st), dev = dev))
                        }
                    }
                    val upsDone by vm.upsDone.collectAsStateWithLifecycle()
                    val stickerUpsNow by vm.stickerUps.collectAsStateWithLifecycle()
                    val upsPending = upsPending(dev, outNow, stickerUpsNow, upsDone, listOf(st?.ranked?.best?.tracking, afterUps))
                    androidx.compose.runtime.LaunchedEffect(clean, dev, upsPending) {
                        if (clean != null && cleanShown != clean && !upsPending) {
                            cleanShown = clean
                            // Developer mode runs like user mode (owner, Dec 11) but still keeps the scan's training data.
                            vm.confirmClean(clean)
                            goPrint(clean)
                        }
                    }
                    // The scan ended with a mid-scan USPS answer kept back for UPS: it goes the usual way now
                    // (waits on this screen while UPS is pending, prints otherwise).
                    androidx.compose.runtime.LaunchedEffect(earlyHeld) {
                        earlyHeld?.let { t -> earlyHeld = null; com.labelrescue.core.usps.LabelFit.findUsps(t)?.let { useCopied(it) } }
                    }
                    // The website-confirmed USPS number waited for UPS (confirmed or skipped): now it prints.
                    androidx.compose.runtime.LaunchedEffect(upsPending, afterUps) {
                        val t = afterUps
                        if (t != null && !upsPending) { afterUps = null; goPrint(t) }
                    }
                    val none by vm.noResult.collectAsStateWithLifecycle()
                    val stickerUps by vm.stickerUps.collectAsStateWithLifecycle()
                    val stickerAsked by vm.stickerAsked.collectAsStateWithLifecycle()
                    val stickerBusy by vm.stickerBusy.collectAsStateWithLifecycle()
                    val stickerOnly by vm.stickerOnly.collectAsStateWithLifecycle()
                    var stickerUri by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
                    val takeSticker = androidx.activity.compose.rememberLauncherForActivityResult(
                        androidx.activity.result.contract.ActivityResultContracts.TakePicture(),
                    ) { ok ->
                        val u = stickerUri
                        if (ok && u != null) vm.readUpsSticker(android.net.Uri.parse(u))
                    }
                    PhotoResultsScreen(
                        st, none,
                        ResultActions(
                            vm.photo::pick, vm.photo::unpick, vm.photo::select,
                            // User mode: "This is correct" shows the number as barcodes (nothing is saved).
                            onConfirm = { if (dev) vm.confirm(it, "photo"); goPrint(it) },
                            onUseNumber = { n -> useCopied(n) },
                        ),
                        onManual = { screen = Screen.MANUAL },
                        onRetry = if (SHOW_CROP_SCREEN) { { screen = Screen.CROP } } else null,
                        reportCount = reportCount,
                        onExportTraining = vm::exportTrainingData,
                        reportPhotos = reportPhotos,
                        exportLines = exportLines,
                        reportPhoto = reportPhoto,
                        onUseUspsNumber = { n -> useCopied(n) },
                        simple = !dev,
                        stickerUps = stickerUps,
                        onSaveUps = if (dev) { t, f -> vm.confirmUps(t, f) } else null,
                        upsPending = upsPending,
                        upsDone = dev && upsDone,
                        onSkipUps = if (dev) vm::skipUps else null,
                        websiteWaiting = afterUps,
                        stickerAsked = stickerAsked,
                        stickerBusy = stickerBusy,
                        stickerOnly = stickerOnly && st == null,
                        onStickerNo = vm::stickerAnswered,
                        onUpsBarcode = { goPrint(it) },
                        onUpsAuto = { if (upsAutoPrinted != it) { upsAutoPrinted = it; goPrint(it) } },
                        onStickerPhoto = {
                            vm.stickerAnswered()
                            vm.clearStickerLive()
                            screen = Screen.STICKER
                        },
                    )
                }
            }
        }
    }
    outro?.let { n -> ScanOutro(n) { outro = null } }
    }
}

/** Developer Mode, a dual label (owner, Dec 14): the USPS number can't be confirmed until UPS is confirmed or skipped. */
internal fun upsPending(dev: Boolean, out: com.labelrescue.core.fusion.RecoveryOutput?, sticker: com.labelrescue.core.ups.UpsNumber?, done: Boolean,
                        usps: List<String?> = emptyList()): Boolean =
    dev && !done && out != null &&
        // UPS Mail Innovations: a 9261 29 number but no 1Z by design, so nothing to confirm with UPS.
        !(sticker == null && out.ups.isEmpty() && com.labelrescue.core.ups.UpsSigns.mailInnovationsOnly(out.labelText)) &&
        (sticker != null || out.ups.isNotEmpty() || out.labelText?.let(com.labelrescue.core.ups.UpsSigns::present) == true ||
            // The USPS number's own start (9261 29, 26 digits): a UPS label whose UPS marks are all gone.
            (usps + out.fullDecode?.tracking).any(com.labelrescue.core.ups.UpsSigns::uspsStart))

private fun upsPendingNow(vm: AppViewModel, usps: String? = null) =
    upsPending(vm.devMode.value, vm.photo.state.value?.photo?.output, vm.stickerUps.value, vm.upsDone.value, listOf(usps, vm.photo.state.value?.ranked?.best?.tracking))

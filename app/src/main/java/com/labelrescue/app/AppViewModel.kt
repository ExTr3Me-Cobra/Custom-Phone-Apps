package com.labelrescue.app

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.labelrescue.app.pipeline.Images
import com.labelrescue.app.pipeline.MlKitText
import com.labelrescue.core.candidates.CompositePrior
import com.labelrescue.core.candidates.HistoryPrior
import com.labelrescue.core.candidates.HistoryStats
import com.labelrescue.core.candidates.ManualEntry
import com.labelrescue.core.candidates.RankingPrior
import com.labelrescue.core.candidates.StructurePrior
import com.labelrescue.core.fusion.NormRect
import com.labelrescue.core.image.GrayImage
import com.labelrescue.app.pipeline.MlKitBarcode
import com.labelrescue.app.pipeline.OnDeviceModels
import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.fusion.CancelledException
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.app.pipeline.ZxingCppDecoder
import com.labelrescue.core.fusion.Progress
import com.labelrescue.core.fusion.RecoveryOutput
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.fusion.Source
import com.labelrescue.app.data.ConfirmedNumber
import com.labelrescue.app.data.HistoryDb
import com.labelrescue.app.data.HistoryFile
import com.labelrescue.app.data.Settings
import com.labelrescue.app.data.TrainingCrops
import com.labelrescue.app.data.TrainingReportStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

class AppViewModel(app: Application) : AndroidViewModel(app) {

    // ---- Learned history ----
    private val db = HistoryDb.get(app)
    val history: StateFlow<List<ConfirmedNumber>> =
        db.confirmed().all().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val historyStats = MutableStateFlow(HistoryStats.EMPTY)
    val learned: StateFlow<HistoryStats> = historyStats
    /** An export that was split into several files (shown as a popup until dismissed). */
    data class SplitExport(val parts: Int, val first: String, val where: String)
    private val _splitExport = MutableStateFlow<SplitExport?>(null)
    val splitExport: StateFlow<SplitExport?> = _splitExport
    fun splitExportShown() { _splitExport.value = null }

    private val _message = MutableStateFlow<String?>(null)
    /** One-off messages (toasts). */
    val message: StateFlow<String?> = _message
    fun messageShown() { _message.value = null }
    fun showMessage(m: String) { _message.value = m }

    private val crops by lazy { TrainingCrops(app) }
    private val barcodeExamples by lazy { com.labelrescue.app.data.BarcodeExamples(app) }
    private val scanCrops by lazy { com.labelrescue.app.data.ScanCrops(app) }
    private val barcodeLayouts by lazy { com.labelrescue.app.data.BarcodeLayouts(app) }
    private val bursts by lazy { com.labelrescue.app.data.BurstSamples(app) }
    /** Developer Mode "Collect UPS stickers" (owner, Dec 13): photos of UPS stickers with everything the reader saw. */
    val stickerCollect by lazy { com.labelrescue.app.StickerCollect(app, viewModelScope) }
    private val stickerSamples by lazy { com.labelrescue.app.data.StickerSamples(app) }

    /** Developer Mode "Collect burst samples": keeps this scan's frames once its number is proven (see BurstSamples). */
    private suspend fun keepBurst(tracking: String, out: RecoveryOutput?): String? {
        out ?: return null
        if (!_devMode.value) return null // user mode keeps nothing
        val st = settings()
        if (!st.collectBursts) return null
        val frames = _frames.value
        val id = scanId ?: return null
        return withContext(Dispatchers.IO) {
            val kind = bursts.kindOf(out, proven = true) ?: return@withContext null
            val note = runCatching { bursts.save(id, tracking, kind, frames, out.fullDecodeBy ?: "recovered") }.getOrNull()
            if (bursts.full) { st.collectBursts = false; (note ?: "") + " All burst samples collected; the switch is now off for good." } else note
        }?.also { _settingsUi.value = settingsUiFrom(st) }
    }

    /** Keep a damaged-barcode example when collecting training data is on (either setting). */
    private fun keepBarcodeExample(tracking: String, out: RecoveryOutput?, truthFrom: String) {
        out ?: return
        if (!_devMode.value) return // user mode keeps nothing
        val frames = _frames.value
        viewModelScope.launch(Dispatchers.IO) {
            val st = settings()
            if (st.saveTrainingCrops || st.learnFromIntact) runCatching { if (barcodeExamples.save(tracking, out, frames, truthFrom)) scanSavedBarcode = tracking }
            // UPS Character Crops: every 1Z number proven by a barcode or MaxiCode on this label.
            if (st.saveTrainingCrops) runCatching {
                out.ups.filter { it.tracking.startsWith("1Z") && (it.source.contains("barcode", true) || it.source.contains("MaxiCode", true)) }
                    .distinctBy { it.tracking }.forEach { crops.saveUps(it.tracking, out, frames) }
            }
        }
    }

    // ---- Training report (one compact entry per scan, cleared after export) ----
    private val report by lazy { TrainingReportStore(app) }
    private val _reportCount = MutableStateFlow(0)
    val reportCount: StateFlow<Int> = _reportCount
    private val _reportPhoto = MutableStateFlow<android.graphics.Bitmap?>(null)
    /** The latest report photo (names and addresses whited out), shown before export. */
    val reportPhoto: StateFlow<android.graphics.Bitmap?> = _reportPhoto
    private val _reportPhotos = MutableStateFlow(0)
    val reportPhotos: StateFlow<Int> = _reportPhotos

    /** What the next export holds, one line per kind with its count (only kinds it has). */
    private val _exportLines = MutableStateFlow<List<String>>(emptyList())
    val exportLines: StateFlow<List<String>> = _exportLines
    fun refreshExportLines() { viewModelScope.launch(Dispatchers.IO) { _exportLines.value = runCatching { exportContents() }.getOrDefault(emptyList()) } }

    private suspend fun exportContents(): List<String> {
        val ctx = getApplication<Application>()
        fun n(c: Int, one: String, many: String = one + "s") = "$c ${if (c == 1) one else many}"
        val out = mutableListOf<String>()
        val scans = report.count(); val photos = report.photos().size
        if (scans > 0) out += "Training report: ${n(scans, "scan")}, ${n(photos, "label photo")}"
        crops.count().takeIf { it > 0 }?.let { out += n(it, "Digit Crop") }
        barcodeExamples.count().takeIf { it > 0 }?.let { out += n(it, "damaged barcode example") }
        scanCrops.count().takeIf { it > 0 }?.let { out += n(it, "Barcode / Number Line / Data Matrix Crop") }
        runCatching { bursts.pending().size }.getOrDefault(0).takeIf { it > 0 }?.let { out += n(it, "burst sample") }
        runCatching { stickerSamples.pending().size }.getOrDefault(0).takeIf { it > 0 }?.let { out += n(it, "UPS sticker sample") }
        val problems = com.labelrescue.app.data.ScanHistory.files(ctx).map { it.name }.toSet()
        val dev = com.labelrescue.app.data.ScanHistory.devFiles(ctx)
        if (problems.isNotEmpty()) out += n(problems.size, "problem scan log") + " (wrong, slow, corrected, unsure or ended badly)"
        val clean = dev.count { it.name !in problems }
        if (clean > 0) out += n(clean, "other Developer Mode scan log") + " (%.1f MB in all)".format(dev.sumOf { it.length() } / 1e6)
        val crashDir = java.io.File(ctx.filesDir, "crash_logs")
        val crashes = crashDir.listFiles { f -> f.name.startsWith("crash-") }?.size ?: 0
        if (crashes > 0) out += n(crashes, "app crash record")
        if (java.io.File(crashDir, "scan_in_progress.txt").exists()) out += "1 scan that never finished (the app stopped during it)"
        java.io.File(ctx.filesDir, "web_test_log.txt").takeIf { it.exists() && it.length() > 0 }?.let { out += "In-app browser test log (${n(it.readLines().size, "line")})" }
        if (currentLog != null) out += "Last scan's full diagnostic log"
        runCatching { db.confirmed().allOnce().size }.getOrDefault(0).takeIf { it > 0 }?.let { out += n(it, "confirmed number") + " (the full list)" }
        return out
    }
    @Volatile private var scanId: String? = null
    @Volatile private var scanStartMs = 0L
    /** The barcode example this scan saved, if any (so a discard can remove it). */
    @Volatile private var scanSavedBarcode: String? = null
    @Volatile private var scanTime: String = ""
    /** Heat and memory at the scan's start and end (Developer Mode report). */
    @Volatile private var scanDevice: String = ""
    @Volatile private var scanConfirmed: String? = null
    @Volatile private var scanPasted: String? = null
    /** Developer Mode: the UPS number typed or corrected for this scan, and where from ("label" / "sticker"). */
    @Volatile private var scanUps: String? = null
    @Volatile private var scanUpsFrom: String? = null
    @Volatile private var lastRanked: com.labelrescue.core.candidates.RankResult? = null

    /** How the current scan ended (scan history file); empty while it runs. */
    @Volatile private var scanEnding: String = ""
    @Volatile private var scanEndMs = 0L
    /** The scan [photoOutput] belongs to (it outlives its scan). */
    @Volatile private var outScanId: String? = null
    @Volatile private var sameLabelAgain = false
    private val recentTops = ArrayList<Pair<String, Long>>()

    /** The current scan's history file (every mode; [ScanHistory]): id to text. */
    private fun scanHistoryText(): com.labelrescue.app.data.ScanHistory.Entry? {
        val id = scanId ?: return null
        val log = currentLog ?: return null
        val secs = ((if (scanEndMs > 0) scanEndMs else System.currentTimeMillis()) - scanStartMs) / 1000.0
        val out = photoOutput?.takeIf { outScanId == id }
        val sb = StringBuilder()
        sb.append("Label Rescue scan log · scan $id · $scanTime\n")
        sb.append("ENDED: ").append(scanEnding.ifEmpty { "still running when saved" }).append(" after %.1f s\n".format(secs))
        sb.append("app ${com.labelrescue.app.BuildConfig.VERSION_NAME} · ${if (_devMode.value) "Developer Mode" else "User Mode"} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · models: ${OnDeviceModels.status}\n")
        if (scanDevice.isNotEmpty()) sb.append("phone $scanDevice\n")
        sb.append(com.labelrescue.app.data.CrashLog.memory()).append("\n")
        sb.append("confirmed: ${scanConfirmed ?: "-"} · pasted from website: ${scanPasted ?: "-"} · UPS: ${scanUps ?: "-"}\n\n")
        sb.append("=== Result ===\n")
        if (out != null) {
            val entry = com.labelrescue.core.fusion.TrainingReport.entry(id, scanTime, "", out, lastRanked, scanConfirmed, scanPasted, scanUps, scanUpsFrom)
            sb.append(entry.lines().joinToString("\n") { DiagnosticLog.redactLine(it) }).append("\n")
        } else sb.append(if (_noResult.value != null) "no number found\n" else "(no result yet)\n")
        sb.append("\n=== Recent app events ===\n").append(com.labelrescue.app.data.CrashLog.events()).append("\n")
        val dev = _devMode.value
        if (dev) sb.append("\n=== Scan log (Developer Mode: full, names kept) ===\n").append(com.labelrescue.app.data.ScanHistory.clip(log.text(redact = false), com.labelrescue.app.data.ScanHistory.DEV_MAX_CHARS)).append("\n")
        else sb.append("\n=== Scan log (names and addresses hidden) ===\n").append(com.labelrescue.app.data.ScanHistory.clip(log.text(redact = true))).append("\n")
        // Problems worth keeping the log for (owner: keep only the last 10 problem scans).
        val problems = ArrayList<String>()
        val app = getApplication<Application>()
        val quickStop = secs < 10 && (scanEnding == "cancelled" || scanEnding.startsWith("stopped"))
        if (scanEnding.isNotEmpty() && !scanEnding.startsWith("finished") && !quickStop) problems += scanEnding
        // A dual label that stopped on a clean UPS read has no USPS answer by design; the website gives the USPS number.
        val upsStop = out?.ups?.isNotEmpty() == true && lastRanked?.best == null && out.fullDecode == null
        if (scanEnding == "finished: no number found" && !upsStop) problems += "no number found"
        val slow = com.labelrescue.app.data.ScanHistory.slowLimit(app)
        if (secs > slow) problems += "slow: %.0f s (this phone's limit %.0f s)".format(secs, slow)
        val norm = { t: String? -> t?.filter { it.isLetterOrDigit() }?.uppercase()?.takeIf { it.isNotEmpty() } }
        val best = lastRanked?.best
        val top = norm(best?.tracking ?: out?.fullDecode?.tracking)
        // Compare tracking parts (a 420+ZIP prefix or spacing is not a difference).
        val same = { a: String -> top != null && (a.endsWith(top) || top.endsWith(a)) }
        val conf = norm(scanConfirmed)
        conf?.takeIf { !same(it) }?.let { problems += if (lastRanked?.candidates.orEmpty().any { c -> norm(c.tracking) == it }) "answer corrected: the true number was ranked lower" else "answer corrected: the true number was not in the list" }
        norm(scanPasted)?.takeIf { top != null && !same(it) && it != conf }?.let { problems += "website number differed from the app's top answer" }
        if (top != null && norm(com.labelrescue.app.ui.AutoLookup.badBarcode)?.let { same(it) } == true) problems += "website flagged a bad barcode"
        com.labelrescue.app.data.ScanHistory.websiteTrouble?.let { problems += it }
        // Unsure answers count only when nobody confirmed the top answer.
        if (out != null && best != null && best.confidence < 0.5 && conf?.let { same(it) } != true) problems += "unsure answer (top %.0f%%)".format(best.confidence * 100)
        if (sameLabelAgain) problems += "same label scanned again within 10 min"
        return com.labelrescue.app.data.ScanHistory.Entry(id, sb.toString(), ended = scanEnding.isNotEmpty(), problems = problems, dev = dev)
    }

    private fun saveScanHistory() { viewModelScope.launch(Dispatchers.IO) { com.labelrescue.app.data.ScanHistory.save(getApplication()) } }

    private fun writeReport() {
        saveScanHistory()
        if (!_devMode.value) return // user mode keeps no training data (scan history above is the crash/hang log)
        val id = scanId ?: return
        val out = photoOutput ?: return
        val header = "app ${com.labelrescue.app.BuildConfig.VERSION_NAME} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} · models: ${OnDeviceModels.status}" + (if (scanDevice.isNotEmpty()) "\nphone $scanDevice" else "")
        val entry = com.labelrescue.core.fusion.TrainingReport.entry(id, scanTime, header, out, lastRanked, scanConfirmed, scanPasted, scanUps, scanUpsFrom?.let { "corrected in app, from the UPS $it" })
        // The burst's full-resolution photo when there is one: preview-sized frames are too small
        // to show a damaged 2D code's modules, and those are worth learning from.
        val full = _frames.value.maxByOrNull { it.width.toLong() * it.height } ?: _frames.value.getOrNull(out.privacyFrame)
        // The whole label at full resolution only when it wasn't read cleanly (the damaged ones are
        // what's worth studying); a clean read keeps a preview-sized photo. Crops are always full size.
        val damaged = out.fullDecode == null
        val frame = full
        val photoFrame = if (damaged) full else (_frames.value.getOrNull(out.privacyFrame) ?: full)
        val truth = scanConfirmed ?: scanPasted ?: out.fullDecode?.takeIf { !out.fullDecodeOnce }?.tracking
        viewModelScope.launch(Dispatchers.IO) {
            report.put(id, entry)
            // Full-resolution crops of the barcodes, number lines and 2D codes, readable or not.
            if (frame != null) runCatching { if (!scanCrops.has(id)) scanCrops.save(id, frame, truth) else if (truth != null) scanCrops.setTruth(id, truth) }
            // One photo per scan, as taken (training data is not redacted, by the user's choice).
            if (photoFrame != null && !report.hasPhoto(id)) {
                runCatching {
                    val bmp = com.labelrescue.app.pipeline.Images.toBitmap(photoFrame)
                    // Quality 85: about a third smaller than 92, no difference to reading the label.
                    val bytes = java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
                    report.putPhoto(id, bytes)
                    _reportPhoto.value = android.graphics.Bitmap.createScaledBitmap(bmp, 480, 480 * bmp.height / bmp.width, true)
                }
            }
            _reportCount.value = report.count(); _reportPhotos.value = report.photos().size
            refreshExportLines()
        }
    }

    fun refreshReportCount() { viewModelScope.launch(Dispatchers.IO) { _reportCount.value = report.count(); _reportPhotos.value = report.photos().size }; refreshExportLines() }

    /**
     * Everything for training in one ZIP in Downloads (report + photos, digit crops, barcode
     * examples, the last diagnostic log, confirmed numbers). The training report clears after.
     */
    fun exportTrainingData() {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    com.labelrescue.app.data.TrainingExport.write(
                        getApplication(), report, crops, barcodeExamples, diagnosticLog(redact = false),
                        db.confirmed().allOnce(), com.labelrescue.app.BuildConfig.VERSION_NAME, layout = barcodeLayouts.file, scanCrops = scanCrops, bursts = bursts, stickers = stickerSamples,
                    )
                }
            }
            res.onSuccess { r ->
                com.labelrescue.app.data.ExportCleanup.schedule(getApplication())
                // Everything exported is now with the developer: the phone keeps none of it.
                withContext(Dispatchers.IO) {
                    runCatching { scanCrops.clear(); crops.clear(); barcodeExamples.clear(); com.labelrescue.app.data.TrainingExport.forgetSent(getApplication()) }
                    // Logs too (owner, Dec 14): crash/hang logs, problem scans, every Developer Mode scan log and the
                    // in-app browser test log are all in this ZIP, so the phone keeps none of them.
                    runCatching { com.labelrescue.app.data.ScanHistory.clearDev(getApplication()) }
                    runCatching { com.labelrescue.app.data.CrashLog.clear(getApplication()) }
                    runCatching { com.labelrescue.app.WebTestLog.clear(getApplication()) }
                    runCatching { com.labelrescue.app.pipeline.PhoneSpeedCheck.file(getApplication()).delete() }
                }
                _reportCount.value = 0; _reportPhotos.value = 0; _reportPhoto.value = null
                refreshExportLines()
                if (r.parts > 1) _splitExport.value = SplitExport(r.parts, r.name, r.where)
                else _message.value = (if (r.parts > 1) "Saved ${r.parts} files (${r.name} and the next parts) to ${r.where}, each under 30 MB. Send them all" else "Saved ${r.name} to ${r.where} (${r.entries} files). Send that one file") + ": exports delete themselves in 10 minutes."
            }.onFailure { _message.value = "Couldn't save the export: ${it.message}" }
            loadSettings()
        }
    }

    /**
     * Developer Mode: the user typed or corrected the UPS 1Z number (read from the label or the UPS
     * sticker). Kept as a confirmed number and in this scan's report ("UPS REAL NUMBER"), so UPS
     * digit reading can be taught from it. Returns false (nothing kept) when the check digit fails.
     */
    fun confirmUps(tracking: String, from: String): Boolean {
        val t = tracking.filter { it.isLetterOrDigit() }.uppercase()
        if (!com.labelrescue.core.ups.UpsNumber.isValid(t)) return false
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { db.confirmed().insert(ConfirmedNumber(tracking = t, confirmedAt = System.currentTimeMillis(), source = "ups-$from")) }
            }
            currentLog?.line("UPS number confirmed in app ($from): $t")
            scanUps = t; scanUpsFrom = from; writeReport(); _upsDone.value = true
            _message.value = "Saved UPS number $t for teaching UPS digit reading."
        }
        return true
    }

    /**
     * Developer mode, a clean barcode read going straight to the barcode screen (runs like user mode, owner Dec 11):
     * the number is recorded as confirmed; its Digit Crops, burst and layout were already kept by learn mode above,
     * so nothing is saved twice.
     */
    fun confirmClean(tracking: String) {
        if (!_devMode.value || scanConfirmed == tracking) return
        viewModelScope.launch {
            db.confirmed().insert(ConfirmedNumber(tracking = tracking, confirmedAt = System.currentTimeMillis(), source = "photo"))
            scanConfirmed = tracking; writeReport()
        }
    }

    fun confirm(tracking: String, source: String) {
        viewModelScope.launch {
            db.confirmed().insert(ConfirmedNumber(tracking = tracking, confirmedAt = System.currentTimeMillis(), source = source))
            var res: TrainingCrops.SaveResult? = null
            if (source == "photo") afterTraining()
            val out = dataOut()
            if (source == "photo" && out != null && settings().saveTrainingCrops) {
                // Trusted only when the barcode itself proved the number (learn mode saves those).
                // A shipper already in the training data: easy clean digits are left out (a new shipper keeps all).
                res = withContext(Dispatchers.IO) { runCatching { crops.save(tracking, out, _frames.value, trusted = false, keepEasy = crops.labelsFromSameShipper(tracking) == 0) }.getOrNull() }
            }
            if (source == "photo") { scanConfirmed = tracking; writeReport(); keepBarcodeExample(tracking, out, "confirmed") }
            val burstNote = if (source == "photo") keepBurst(tracking, out) else null
            _message.value = "Saved $tracking. Its Mailer ID and service code now help rank future labels." + (res?.let { r ->
                " ${r.saved} digit crops kept for retraining" +
                    (if (r.skipped > 0) ", ${r.skipped} skipped (no reader agreed with the digit)" else "") +
                    (if (r.easy > 0) ", ${r.easy} easy ones left out" else "") + "."
            } ?: "") + (burstNote?.let { " $it" } ?: "")
        }
    }

    /**
     * A USPS number from elsewhere (copied from ups.com) for the photographed label: set as every
     * digit of the result when the formats match. False if they don't (the caller opens it as a
     * typed number instead).
     */
    fun useUspsNumber(n: com.labelrescue.core.usps.ParsedNumber): Boolean {
        // Whatever the format, it's the photographed label's real number: record it for the report.
        currentLog?.line("USPS number pasted from the website: ${n.tracking}")
        scanPasted = n.tracking
        writeReport()
        viewModelScope.launch { afterTraining(); keepBarcodeExample(n.tracking, dataOut(), "pasted") }
        val st = photo.state.value ?: return false
        if (st.format.trackingFormat != n.format.trackingFormat) return false
        val off = st.format.routingLength
        photo.pickAll(n.tracking.withIndex().associate { (i, c) -> off + i to c })
        return true
    }

    // ---- Training crop review ----

    fun clearTrainingCrops() {
        viewModelScope.launch { withContext(Dispatchers.IO) { crops.clear(); barcodeExamples.clear(); scanCrops.clear(); com.labelrescue.app.data.TrainingExport.forgetSent(getApplication()) }; loadSettings(); _message.value = "Training crops and barcode examples deleted." }
    }

    fun deleteConfirmed(id: Long) { viewModelScope.launch { db.confirmed().delete(id) } }
    /**
     * A random number for the browser test. USPS: one of your confirmed numbers. UPS: one of the UPS
     * 1Z numbers read on earlier exports' labels (all pass UPS's check digit); the phone doesn't keep
     * UPS numbers itself.
     */
    suspend fun randomConfirmed(ups: Boolean): String? =
        if (ups) UPS_TEST_NUMBERS.random() else db.confirmed().allOnce().filter { !it.source.startsWith("ups") }.map { it.tracking }.randomOrNull()
    suspend fun lastConfirmed(): String? = db.confirmed().allOnce().firstOrNull { !it.source.startsWith("ups") }?.tracking
    fun clearHistory() { viewModelScope.launch { db.confirmed().clear() } }

    fun exportHistory(uri: Uri) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val text = HistoryFile.encode(db.confirmed().allOnce())
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
                }.isSuccess
            }
            _message.value = if (ok) "History exported." else "Couldn't write the file."
        }
    }

    fun importHistory(uri: Uri) {
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val text = getApplication<Application>().contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
                    val items = HistoryFile.decode(text)
                    db.confirmed().insertAll(items)
                    items.size
                }
            }
            _message.value = r.fold({ "Imported $it numbers." }, { "Couldn't import: ${it.message}" })
        }
    }

    // ---- Developer / user mode ----
    private val _devMode = MutableStateFlow(false)
    /**
     * Developer mode: everything (training data, learn mode, logs, exports, details). User mode,
     * the default, shows only the scan and its result, and nothing of a scan is kept or learned.
     */
    val devMode: StateFlow<Boolean> = _devMode
    init { viewModelScope.launch { _devMode.value = settings().devMode } }

    fun setDevMode(on: Boolean) {
        viewModelScope.launch {
            val st = settings(); withContext(Dispatchers.IO) { st.devMode = on }
            _devMode.value = on
            _message.value = if (on) "Developer mode on" else "Developer mode off"
        }
    }

    /** User mode: forget the scan (photos, reading, log) once its result is left. */
    fun endScan() {
        if (_devMode.value) return
        clearFrames(); photo.clear(); photoOutput = null; trainOutput = null; currentLog = null; _noResult.value = null
        _stickerUps.value = null; _stickerAsked.value = false; _liveLog.value = emptyList()
        _liveDigits.value = null; _liveCrops.value = LiveCrops(); _upsDone.value = false; _step2.value = null; _upsLive.value = null
        runCatching { java.io.File(getApplication<Application>().cacheDir, "sticker").deleteRecursively() }
    }

    // ---- Settings ----
    private var settingsObj: Settings? = null
    private suspend fun settings(): Settings = settingsObj ?: withContext(Dispatchers.IO) { Settings(getApplication()) }.also { settingsObj = it }

    data class SettingsUi(
        val loaded: Boolean = false,
        val saveCrops: Boolean = false, val cropCount: Int = 0, val models: String = "",
        val quickScan: Boolean = true,
        val learnFromIntact: Boolean = false,
        val barcodeCount: Int = 0,
        val reportCount: Int = 0,
        val hasDiagnosticLog: Boolean = false,
        val collectBursts: Boolean = false,
        val burstCounts: String = "",
        val burstsFull: Boolean = false,
        val stickersKept: Int = 0,
    )
    private val _settingsUi = MutableStateFlow(SettingsUi())
    val settingsUi: StateFlow<SettingsUi> = _settingsUi

    fun loadSettings() {
        viewModelScope.launch {
            _settingsUi.value = settingsUiFrom(settings())
        }
        refreshExportLines()
    }

    private suspend fun settingsUiFrom(st: Settings) = withContext(Dispatchers.IO) {
        SettingsUi(
            true, st.saveTrainingCrops, crops.count(), OnDeviceModels.load(getApplication()).let { OnDeviceModels.status },
            st.quickScan, st.learnFromIntact, barcodeExamples.count(), report.count(), currentLog != null,
            collectBursts = st.collectBursts, burstCounts = bursts.counts(), burstsFull = bursts.full,
            stickersKept = runCatching { stickerSamples.pending().size }.getOrDefault(0),
        )
    }

    fun setLearnFromIntact(on: Boolean) {
        viewModelScope.launch { val st = settings(); withContext(Dispatchers.IO) { st.learnFromIntact = on }; _settingsUi.value = settingsUiFrom(st) }
    }

    fun setQuickScan(on: Boolean) {
        viewModelScope.launch { val st = settings(); withContext(Dispatchers.IO) { st.quickScan = on }; _settingsUi.value = settingsUiFrom(st) }
    }

    fun setCollectBursts(on: Boolean) {
        viewModelScope.launch { val st = settings(); withContext(Dispatchers.IO) { st.collectBursts = on && !bursts.full }; _settingsUi.value = settingsUiFrom(st) }
    }

    fun setSaveCrops(on: Boolean) {
        viewModelScope.launch { val st = settings(); withContext(Dispatchers.IO) { st.saveTrainingCrops = on }; _settingsUi.value = settingsUiFrom(st) }
    }

    private fun prior(structure: StructurePrior = StructurePrior()): RankingPrior =
        CompositePrior(listOf(structure, HistoryPrior(historyStats.value)))

    // ---- Manual entry ----
    private val _manualText = MutableStateFlow("")
    val manualText: StateFlow<String> = _manualText
    private val _manualError = MutableStateFlow<String?>(null)
    val manualError: StateFlow<String?> = _manualError
    val manual: ResultController = ResultController(
        viewModelScope,
        prior = { prior() },
    )

    fun onManualText(t: String) {
        _manualText.value = t
        if (t.isBlank()) { _manualError.value = null; manual.clear(); return }
        when (val r = ManualEntry.parse(t)) {
            is ManualEntry.Result.Error -> { _manualError.value = r.message; manual.clear() }
            is ManualEntry.Result.Ok -> {
                _manualError.value = null
                val cur = manual.state.value
                if (cur != null && cur.format == r.parsed.format && cur.baseSlots.map { it.toString() } == r.parsed.slots.map { it.toString() }) return
                manual.set(r.parsed.format, r.parsed.slots)
            }
        }
    }

    // ---- Photos ----
    private val _frames = MutableStateFlow<List<GrayImage>>(emptyList())
    val frames: StateFlow<List<GrayImage>> = _frames
    private val _preview = MutableStateFlow<Bitmap?>(null)
    val preview: StateFlow<Bitmap?> = _preview
    private val _barcodeCrop = MutableStateFlow<NormRect?>(null)
    val barcodeCrop: StateFlow<NormRect?> = _barcodeCrop
    private val _numberCrop = MutableStateFlow<NormRect?>(null)
    val numberCrop: StateFlow<NormRect?> = _numberCrop
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status

    fun clearFrames() {
        _frames.value = emptyList(); _preview.value = null
        _barcodeCrop.value = null; _numberCrop.value = null
    }

    fun addFrame(g: GrayImage) {
        _frames.value = _frames.value + g
        if (_preview.value == null) _preview.value = Images.toBitmap(g.limited(1600))
    }

    fun importUris(uris: List<Uri>, onDone: () -> Unit) {
        viewModelScope.launch {
            _status.value = "Loading ${uris.size} photo(s)…"
            val imgs = withContext(Dispatchers.IO) { uris.mapNotNull { runCatching { Images.fromUri(getApplication(), it) }.getOrNull() } }
            imgs.forEach { addFrame(it) }
            _status.value = if (imgs.isEmpty()) "Couldn't open those photos." else null
            if (imgs.isNotEmpty()) onDone()
        }
    }

    fun setCrops(barcode: NormRect?, number: NormRect?) { _barcodeCrop.value = barcode; _numberCrop.value = number }

    private var photoOutput: RecoveryOutput? = null

    /** Detailed log of the last photo recovery (for development; copy/share from the results). */
    @Volatile private var currentLog: DiagnosticLog? = null

    /** The last recovery's diagnostic log; [redact] hides names and addresses. */
    fun diagnosticLog(redact: Boolean): String? {
        val log = currentLog ?: return null
        val text = log.text(redact)
        return if (redact) text.lines().joinToString("\n") { DiagnosticLog.redactLine(it) } else text
    }
    val photo: ResultController = ResultController(
        viewModelScope,
        prior = { photoOutput?.prior(historyStats.value) ?: prior() },
        exactEvidence = { photoOutput?.exactEvidence() },
        check = { r -> photoOutput?.let { com.labelrescue.core.fusion.Sureness.applyTo(it, r) } ?: r },
        onRanked = { r ->
            currentLog?.candidates(r)
            // The report keeps the app's own ranking, not one after digits were picked or pasted.
            if (photo.state.value?.overrides.isNullOrEmpty()) lastRanked = r
            writeReport()
        },
    )
    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress
    private val _noResult = MutableStateFlow<RecoveryOutput?>(null)
    /** Set when the pipeline found no number at all. */
    val noResult: StateFlow<RecoveryOutput?> = _noResult
    private var job: Job? = null

    /**
     * Mid-scan website check (owner, Dec 12; User Mode with automatic look-ups): a barcode read once, or the
     * top 3 guesses once the top is at 50%+, are looked up on USPS.com while the scan keeps going. One is
     * taken (usps.AutoTake: only the top guess, the only real one, going to the label's ZIP; else the person
     * picks) -> the scan is cancelled and the number printed; otherwise the next set, else the scan goes on.
     */
    private val _earlyCheck = MutableStateFlow<RecoveryPipeline.Leaders?>(null)
    val earlyCheck: StateFlow<RecoveryPipeline.Leaders?> = _earlyCheck
    private val earlyQueue = java.util.ArrayDeque<RecoveryPipeline.Leaders>()
    /** No more mid-scan checks for this scan (the scan ended, or the person pressed Back on one). */
    @Volatile private var earlyStopped = false
    /** The check already opened (a recreated screen doesn't open it twice). */
    private var earlyOpened: RecoveryPipeline.Leaders? = null
    private fun offerEarly(gen: Int, l: RecoveryPipeline.Leaders) = synchronized(earlyQueue) {
        // Only from the scan that is running now (a cancelled scan's thread may still be finishing).
        if (gen != scanGen || earlyStopped) return@synchronized
        if (_earlyCheck.value == null) _earlyCheck.value = l else earlyQueue.add(l)
    }
    /** True once per check: the screen opens the look-up only the first time it sees it. */
    fun markEarlyOpened(l: RecoveryPipeline.Leaders): Boolean = synchronized(earlyQueue) {
        if (earlyOpened === l) false else { earlyOpened = l; true }
    }
    /** Back pressed on a mid-scan check: no more of them for this scan; the scan goes on. */
    /** Developer Mode: a mid-scan website answer was taken; the scan goes on for its training data, no more checks. */
    fun earlyTaken() = synchronized(earlyQueue) {
        currentLog?.line("mid-scan website answer taken; the scan goes on for training data (printing waits for it)")
        earlyStopped = true; earlyQueue.clear(); _earlyCheck.value = null
    }
    fun stopEarly() = synchronized(earlyQueue) {
        currentLog?.line("mid-scan website check: closed by the person; no more mid-scan checks this scan")
        earlyStopped = true; earlyQueue.clear(); _earlyCheck.value = null
    }
    /** The look-up of [l] took nothing: the scan goes on (and the next set is tried). */
    fun earlyCheckFailed(l: RecoveryPipeline.Leaders) = synchronized(earlyQueue) {
        currentLog?.line("mid-scan website check: nothing taken from ${l.numbers.joinToString()}, scan continues")
        if (_earlyCheck.value === l) _earlyCheck.value = earlyQueue.pollFirst()
    }
    private fun clearEarly() = synchronized(earlyQueue) { earlyQueue.clear(); _earlyCheck.value = null; earlyStopped = false }
    /** The scan ended: queued checks are dropped (the open one, if any, finishes; the end-of-scan look-up waits for it). */
    private fun endEarly() = synchronized(earlyQueue) { earlyStopped = true; earlyQueue.clear() }

    /**
     * Runs the whole pipeline on all frames: full barcode decodes (ML Kit + ZXing on every
     * variant), the partial Code 128 decoder, DataMatrix retries, OCR, consensus and fusion.
     */
    /** True while a reading job runs. The progress screen leaves when this is false (Android may
     *  have closed the app in the background: the screen comes back, the scan doesn't). */
    private val _running = MutableStateFlow(false)
    /** Developer Mode: the training pass after the answer is running (printing waits for it). */
    private val _training = MutableStateFlow(false)
    val training: StateFlow<Boolean> = _training
    /** The training pass's output for the current scan (more Digit Crops and examples than the answer's). */
    @Volatile private var trainOutput: RecoveryOutput? = null
    /** What training data is saved from: the training pass's output once it finished, else the answer's. */
    private fun dataOut(): RecoveryOutput? = trainOutput ?: photoOutput
    /** Waits for the training pass, if one runs (Developer Mode saves come after it). */
    private suspend fun afterTraining() { if (_training.value) job?.join() }
    val running: StateFlow<Boolean> = _running

    private val _speedCheck = MutableStateFlow<String?>(null)
    /** Phone Speed Check (audit A8): its progress line, then its numbers. */
    val speedCheck: StateFlow<String?> = _speedCheck
    private var speedJob: Job? = null
    fun runSpeedCheck() {
        if (speedJob?.isActive == true) return
        if (_running.value || _training.value) { _speedCheck.value = "Not now: a scan is running."; return }
        speedJob = viewModelScope.launch(Dispatchers.Default) {
            _speedCheck.value = "Starting (about a minute)..."
            val r = runCatching { com.labelrescue.app.pipeline.PhoneSpeedCheck.run(getApplication()) { _speedCheck.value = "Timing $it..." } }
            _speedCheck.value = r.getOrElse { "Speed check failed: ${it.javaClass.simpleName}: ${it.message}" }
            refreshExportLines()
        }
    }
    private var scanGen = 0

    fun startRecovery(onResult: () -> Unit) {
        // A scan replaced by a new one before a minute isn't a problem: drop its unfinished log.
        if (_running.value && scanEnding.isEmpty()) {
            val old = scanId
            if (old != null && System.currentTimeMillis() - scanStartMs < 60_000) viewModelScope.launch(Dispatchers.IO) { com.labelrescue.app.data.ScanHistory.drop(getApplication(), old) }
        }
        job?.cancel(); _training.value = false; trainOutput = null
        photo.clear(); _noResult.value = null; _status.value = null
        _stickerUps.value = null; _stickerAsked.value = false; _stickerOnly.value = false
        val frames = _frames.value
        if (frames.isEmpty()) {
            // Never a silent stop: the progress screen leaves (running stays false) with this note.
            com.labelrescue.app.data.CrashLog.note("startRecovery: no frames")
            showMessage("No pictures were captured. Please scan again.")
            return
        }
        val log = DiagnosticLog()
        currentLog = log
        scanEnding = ""; scanEndMs = 0L; sameLabelAgain = false; com.labelrescue.app.data.ScanHistory.websiteTrouble = null
        com.labelrescue.app.data.ScanHistory.builder = ::scanHistoryText
        com.labelrescue.app.data.CrashLog.redactProgress = !_devMode.value
        com.labelrescue.app.data.CrashLog.current = log
        com.labelrescue.app.data.NativeWatch.reset()
        com.labelrescue.app.data.CrashLog.note(com.labelrescue.app.data.CrashLog.memory())
        com.labelrescue.app.data.CrashLog.note("scan started: ${frames.size} frames " + frames.joinToString(",") { "${it.width}x${it.height}" }.take(200))
        // Live view of the log on the progress screen: names and addresses hidden, recent lines
        // only, refreshed a few times a second (lines arrive from several threads).
        val live = ArrayDeque<String>()
        val liveDirty = java.util.concurrent.atomic.AtomicBoolean(false)
        _liveLog.value = emptyList(); _liveDigits.value = null; _liveCrops.value = LiveCrops(); _upsDone.value = false; _step2.value = null; _upsLive.value = null
        // Digit Crops for the live view, cut as the digits are found (newest numbers only, off the UI thread).
        val cropJob = viewModelScope.launch(Dispatchers.Default) {
            val cache = HashMap<Int, Pair<com.labelrescue.core.fusion.Location, Bitmap>>()
            val boxes = HashMap<Int, android.graphics.RectF>()
            _liveDigits.collectLatest { d ->
                if (d == null) return@collectLatest
                var changed = false
                for ((k, loc) in d.locations) {
                    if (cache[k]?.first == loc) continue
                    val f = frames.getOrNull(loc.frame) ?: continue
                    val b = runCatching { Images.zoomCrop(f, loc.box, 96)?.let { if (loc.blank) Images.crossOut(it) else it } }.getOrNull() ?: continue
                    cache[k] = loc to b
                    boxes[k] = android.graphics.RectF(loc.box.left / f.width.toFloat(), loc.box.top / f.height.toFloat(), loc.box.right / f.width.toFloat(), loc.box.bottom / f.height.toFloat())
                    changed = true
                }
                if (changed) _liveCrops.value = LiveCrops(cache.mapValues { it.value.second }, HashMap(boxes))
            }
        }
        log.onLine = { l ->
            val shown = DiagnosticLog.redactLine(l).let { if (it.length > 140) it.take(139) + "…" else it }
            synchronized(live) { live.addLast(shown); while (live.size > LIVE_LINES) live.removeFirst() }
            liveDirty.set(true)
        }
        val ticker = viewModelScope.launch {
            var n = 0
            while (true) {
                if (liveDirty.getAndSet(false)) { _liveLog.value = synchronized(live) { live.toList() } }
                // The scan's log on disk every ~2 s: if the app dies (even in native code), it's there.
                if (++n % 25 == 0) withContext(Dispatchers.IO) { com.labelrescue.app.data.CrashLog.saveProgress() }
                // The scan history file every ~10 s too: a hang shows where it stopped.
                if (n % 125 == 0) withContext(Dispatchers.IO) { com.labelrescue.app.data.ScanHistory.save(getApplication()) }
                kotlinx.coroutines.delay(80)
            }
        }
        val now = java.util.Date()
        scanId = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(now)
        scanStartMs = System.currentTimeMillis(); scanSavedBarcode = null
        scanTime = java.text.DateFormat.getDateTimeInstance().format(now)
        clearEarly()
        scanDevice = "start: " + com.labelrescue.app.pipeline.DeviceState.snapshot(getApplication())
        scanConfirmed = null; scanPasted = null; scanUps = null; scanUpsFrom = null
        lastRanked = null
        _running.value = true
        ScanService.start(getApplication())
        val gen = ++scanGen
        job = viewModelScope.launch {
            _progress.value = Progress("Starting", 0, frames.size)
            /** Learn mode saves (Developer Mode only): from the training pass's output when it finished. */
            suspend fun saveLearned(out: RecoveryOutput) {
                // Learn mode: an intact label's barcode proved the number, so its located printed
                // digits are saved right away as trusted training crops (no confirmation needed).
                // A barcode read only once, unbacked, proves nothing yet: no training data from it.
                val fd = out.fullDecode?.takeIf { !out.fullDecodeOnce }
                // A 2D code (or another barcode) proved the number while the main 1D barcode didn't
                // read: that barcode is a labeled example of real damage.
                if (fd != null && !out.barcodeRead) keepBarcodeExample(fd.tracking, out, "2d-code")
                // A decode proves the number: perfect (clean early read) or damaged (only a 2D code read) burst samples.
                if (fd != null) keepBurst(fd.tracking, out)?.let { n -> if (_message.value == null) _message.value = n }
                // Learn mode: where this intact label's barcodes sat, to look there first on damaged ones.
                var layoutNote = ""
                if (fd != null && out.layoutSamples.isNotEmpty() && _devMode.value) {
                    val n = withContext(Dispatchers.IO) { runCatching { barcodeLayouts.add(out.layoutSamples) }.getOrNull() }
                    if (n != null) layoutNote = " Barcode position learned ($n known)."
                }
                if (fd != null && out.locations.isEmpty() && layoutNote.isNotEmpty()) _message.value = "Learn mode:$layoutNote"
                if (fd != null && out.locations.isNotEmpty() && _devMode.value && settings().learnFromIntact) {
                    val same = withContext(Dispatchers.IO) { this@AppViewModel.crops.labelsFromSameShipper(fd.tracking) }
                    if (same >= LEARN_LABELS_PER_SHIPPER) {
                        // Enough of this shipper's printer and font: more would only crowd out other fonts.
                        _message.value = "Learn mode: already have $same labels from this shipper, so this one isn't saved. Labels from other shippers help more." + layoutNote
                    } else {
                        val res = withContext(Dispatchers.IO) { runCatching { this@AppViewModel.crops.save(fd.tracking, out, frames, trusted = true, keepEasy = same == 0) }.getOrNull() }
                        _message.value = "Learn mode: ${res?.saved ?: 0} digit crops saved from this intact label" +
                            (res?.skipped?.takeIf { it > 0 }?.let { " ($it skipped)" } ?: "") + (res?.easy?.takeIf { it > 0 }?.let { " ($it easy ones left out)" } ?: "") + " (${same + 1} of $LEARN_LABELS_PER_SHIPPER from this shipper)." + layoutNote
                    }
                }
            }
            /**
             * Developer Mode (owner, Dec 14): the answer came from the fast pass; now every frame is read again with
             * no time limits so every bit of training data is kept. The answer shown never changes. Printing waits
             * for this (App: back to the processing screen).
             */
            suspend fun trainingPass(first: RecoveryOutput) {
                _training.value = true
                ScanService.start(getApplication())
                val t0 = System.currentTimeMillis()
                val full = try {
                    log.section("Training pass (Developer Mode): every frame, no time limits; the answer shown stays")
                    withContext(Dispatchers.Default) { readLabel(frames, log, gen, fast = false, cancelled = { !isActive }) }
                } catch (e: CancelledException) {
                    null
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    log.line("training pass failed: ${e.javaClass.simpleName}: ${e.message}")
                    com.labelrescue.app.data.CrashLog.caught(getApplication(), e)
                    null
                } catch (e: OutOfMemoryError) {
                    log.line("training pass: out of memory")
                    com.labelrescue.app.data.CrashLog.caught(getApplication(), e)
                    null
                } finally {
                    log.onLine = null; ticker.cancel(); cropJob.cancel()
                    if (gen == scanGen) { _progress.value = null; _training.value = false; ScanService.stop(getApplication()) }
                }
                if (gen != scanGen) return
                log.line("Training pass ${if (full != null) "done" else "stopped"} after %.1f s".format((System.currentTimeMillis() - t0) / 1000.0) +
                    (full?.let { f -> "; its barcode read: ${f.fullDecode?.tracking ?: "-"}; Digit Crops ${f.locations.size} (answer pass ${first.locations.size})" } ?: ""))
                if (full != null) trainOutput = full
                saveLearned(full ?: first)
                saveScanHistory()
            }
            // Developer Mode: after the answer, a training pass on the same frames (set in finally).
            var train = false
            val out = try {
                withContext(Dispatchers.Default) {
                    readLabel(frames, log, gen, fast = true, cancelled = { !isActive })
                }.also { if (gen == scanGen && scanEnding.isEmpty()) scanEnding = "finished" }
            } catch (e: CancelledException) {
                if (gen == scanGen) scanEnding = "cancelled"
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == scanGen) scanEnding = "ERROR: ${e.javaClass.simpleName}: ${e.message}"
                _status.value = "Something went wrong: ${e.message}"
                com.labelrescue.app.data.CrashLog.caught(getApplication(), e)
                null
            } catch (e: OutOfMemoryError) {
                // Huge photos on a small phone: a message instead of a crash.
                if (gen == scanGen) scanEnding = "OUT OF MEMORY"
                _status.value = "Not enough memory for this scan. Close other apps and try again."
                com.labelrescue.app.data.CrashLog.caught(getApplication(), e)
                null
            } finally {
                // Developer Mode keeps the live view going for the training pass (it stops it itself).
                train = _devMode.value && gen == scanGen && scanEnding == "finished"
                if (!train) { log.onLine = null; ticker.cancel(); cropJob.cancel() }
                if (gen == scanGen) {
                    scanEndMs = System.currentTimeMillis()
                    if (scanEnding.isEmpty()) scanEnding = "stopped before finishing (Back, cancel or a new scan)"
                    // "finished" is settled below (answer shown / no number); save the others now.
                    if (scanEnding != "finished") saveScanHistory()
                }
                // A newer scan may already be running: leave its progress and state alone.
                if (gen == scanGen) { _progress.value = null; com.labelrescue.app.data.CrashLog.scanEnded() }
            }
            if (gen == scanGen) { _running.value = false; ScanService.stop(getApplication()); endEarly() }
            if (out == null) {
                if (gen == scanGen && scanEnding == "finished") { scanEnding = "ended with no result"; saveScanHistory() }
                return@launch
            }
            val format = out.format
            if (format == null) {
                scanEnding = "finished: no number found"
                _noResult.value = out
                saveScanHistory()
                onResult()
                if (train) trainingPass(out)
                return@launch
            }
            val crops = withContext(Dispatchers.Default) {
                out.locations.mapNotNull { (pos, loc) ->
                    frames.getOrNull(loc.frame)?.let { f -> Images.zoomCrop(f, loc.box)?.let { pos to (if (loc.blank) Images.crossOut(it) else it) } }
                }.toMap()
            }
            photoOutput = out; outScanId = scanId
            scanEnding = "finished: answer shown"
            // Same label scanned again soon after = the person didn't trust the first answer.
            (lastRanked?.best?.tracking ?: out.fullDecode?.tracking)?.let { t ->
                val now = System.currentTimeMillis()
                synchronized(recentTops) {
                    recentTops.removeAll { now - it.second > 10 * 60_000 }
                    sameLabelAgain = recentTops.any { it.first == t }
                    recentTops += t to now
                }
            }
            com.labelrescue.app.data.ScanHistory.recordTime(getApplication(), (System.currentTimeMillis() - scanStartMs) / 1000.0)
            saveScanHistory()
            scanDevice += "; end: " + com.labelrescue.app.pipeline.DeviceState.snapshot(getApplication())
            val cropNotes = out.locations.mapNotNull { (pos, loc) ->
                when {
                    pos !in crops -> null
                    loc.blank -> pos to "No digit left here (white band or worn print): the digit grid shows where it was. Not saved for training."
                    loc.estimated -> pos to "No reader boxed this digit; position estimated from the digits beside it."
                    loc.source == Source.BARCODE_PARTIAL -> pos to "No printed digit found here; showing the barcode bars that hold this digit."
                    else -> null
                }
            }.toMap()
            photo.set(format, out.slots) { copy(photo = PhotoEvidence(out, crops, cropNotes)) }
            onResult()
            if (train) trainingPass(out) else saveLearned(out)
}
    }

    /**
     * One reading of the burst. [fast] = the answer pass: User Mode's limits in every mode (owner, Dec 14:
     * Developer Mode solves as fast as User Mode). Not fast = Developer Mode's training pass afterwards: no
     * time limits, every frame, so all the training data is gathered; it never changes the answer shown.
     */
    private suspend fun readLabel(frames: List<GrayImage>, log: DiagnosticLog, gen: Int, fast: Boolean, cancelled: () -> Boolean): RecoveryOutput =
        MlKitBarcode().use { mb ->
            // Text reading engine: see TextReader (PaddleOCR now, ML Kit kept).
            com.labelrescue.app.pipeline.TextReader.forScan(getApplication()).let { (mt, textEngine) ->
                val app = getApplication<Application>()
                val models = OnDeviceModels.load(app)
                // As many frames at once as the cores allow (PaddleOCR keeps several copies busy).
                RecoveryPipeline.MAX_WORKERS = com.labelrescue.app.pipeline.ScanSpeed.level.frames
                val paddle = OnDeviceModels.paddle(app)
                val quick = settings().quickScan
                // User mode learns nothing from a scan.
                val learn = _devMode.value && settings().learnFromIntact
                val layout = runCatching { barcodeLayouts.load() }.getOrNull()?.takeIf { it.size > 0 }
                if (fast) log.line("learned barcode positions: ${layout?.size ?: 0}")
                if (fast) log.section("Label Rescue ${com.labelrescue.app.BuildConfig.VERSION_NAME} diagnostic log")
                if (fast) log.line("device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${Runtime.getRuntime().availableProcessors()} cores, speed level ${com.labelrescue.app.pipeline.ScanSpeed.index + 1} of ${com.labelrescue.app.pipeline.ScanSpeed.LEVELS.size}: ${com.labelrescue.app.pipeline.ScanSpeed.level}")
                if (fast) log.line("phone $scanDevice")
                if (fast) log.line("models: ${OnDeviceModels.status}; PaddleOCR runs on ${OnDeviceModels.paddleOn ?: "(not loaded)"}; text reader: $textEngine")
                val modelsBefore = OnDeviceModels.textModelCounters()
                RecoveryPipeline(
                    listOf(mb, ZxingCppDecoder(), ZxingDecoder()), mt,
                    // PaddleOCR as the main reader already reads every line: a second PaddleOCR pass
                    // changed nothing on the 20 damaged test labels and doubled the line reading.
                    models = models, text2 = if (textEngine == "PaddleOCR") null else paddle, log = log,
                ).also { p ->
                    p.live = { if (gen == scanGen) _liveDigits.value = it }
                    p.step2 = { v -> if (gen == scanGen) _step2.value = LiveStep2(v, com.labelrescue.app.pipeline.Images.toBitmap(v.image)) }
                    p.upsLive = { v -> if (gen == scanGen) _upsLive.value = v }
                }.run(
                    frames,
                    RecoveryPipeline.Options(barcodeCrop = _barcodeCrop.value, numberCrop = _numberCrop.value, earlyStop = quick, learnFromIntact = learn, layout = layout,
                        // User mode: done once the UPS number is solid, and an answer within about a minute.
                        // Developer mode keeps solving (training).
                        stopOnUps = fast, timeBudgetMs = if (fast) 60_000L else Long.MAX_VALUE, giveUpWhenEmpty = fast,
                        rescueBudgetMs = if (fast) 30_000L else 45_000L,
                        barcodeFrames = if (fast) 3 else Int.MAX_VALUE,
                        // The answer pass checks a sure number on USPS.com at once (automatic look-ups on).
                        onLeader = if (fast && com.labelrescue.app.TrackActivity.autoOn(app)) { l -> offerEarly(gen, l) } else null),
                    progress = { pr -> if (gen == scanGen) _progress.value = if (fast) pr else pr.copy(phase = "Training data: " + pr.phase) },
                    cancelled = cancelled,
                ).also { log.line("text model times (wait for a free copy vs run): ${OnDeviceModels.textModelTimes(modelsBefore)}") }
            }
        }

    override fun onCleared() { ScanService.stop(getApplication()); super.onCleared() }

    fun cancelRecovery() { if (_running.value && scanEnding.isEmpty()) scanEnding = "stopped by the person (Back or cancel)"; clearEarly(); job?.cancel(); _running.value = false; _training.value = false; ScanService.stop(getApplication()); _progress.value = null; _status.value = null; com.labelrescue.app.data.CrashLog.scanEnded() }


    /**
     * Forgets the current scan entirely: stops it if it's still reading, and removes everything it
     * left behind (report entry and photo, full-resolution crops, any digit crops or barcode
     * example it saved, a number confirmed during it). Learned barcode positions are kept: they
     * only come from intact labels, where the barcode proved them.
     */
    fun discardScan(onDone: () -> Unit) {
        cancelRecovery()
        val id = scanId; val start = scanStartMs; val conf = scanConfirmed; val bc = scanSavedBarcode
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    id?.let { report.remove(it); scanCrops.remove(it) }
                    bc?.let { barcodeExamples.remove(it) }
                    conf?.let { t ->
                        crops.removeTracking(t)
                        db.confirmed().allOnce().filter { it.tracking == t && it.confirmedAt >= start }.forEach { db.confirmed().delete(it.id) }
                    }
                }
            }
            scanId = null; scanConfirmed = null; scanPasted = null; scanUps = null; scanUpsFrom = null; scanSavedBarcode = null; lastRanked = null
            clearFrames(); photo.clear(); photoOutput = null; trainOutput = null; currentLog = null; _noResult.value = null
            _stickerUps.value = null; _stickerAsked.value = false; _liveLog.value = emptyList()
            _reportCount.value = withContext(Dispatchers.IO) { report.count() }; _reportPhotos.value = withContext(Dispatchers.IO) { report.photos().size }; _reportPhoto.value = null
            _message.value = "Scan discarded: nothing from it is kept."
            onDone()
        }
    }

    // ---- UPS routing sticker (when both the UPS and the USPS number are unsure) ----
    private val _stickerUps = MutableStateFlow<com.labelrescue.core.ups.UpsNumber?>(null)
    /** The 1Z number read from a photo of the UPS sticker, for the current scan. */
    val stickerUps: StateFlow<com.labelrescue.core.ups.UpsNumber?> = _stickerUps
    private val _stickerAsked = MutableStateFlow(false)
    /** The sticker question was answered for the current scan (don't ask again). */
    val stickerAsked: StateFlow<Boolean> = _stickerAsked
    private val _stickerBusy = MutableStateFlow(false)
    val stickerBusy: StateFlow<Boolean> = _stickerBusy

    fun stickerAnswered() { _stickerAsked.value = true }

    private val _stickerOnly = MutableStateFlow(false)
    /** Developer Mode home's UPS Sticker button: a sticker read on its own, with no label scan. */
    val stickerOnly: StateFlow<Boolean> = _stickerOnly

    /** Starts a sticker-only read (Developer Mode home, owner Dec 14): the last scan's result is left behind. False while a scan runs. */
    fun startStickerOnly(): Boolean {
        if (_running.value || _training.value) { showMessage("A scan is still running. Wait for it to finish first."); return false }
        scanId = null; scanConfirmed = null; scanPasted = null; scanUps = null; scanUpsFrom = null; scanSavedBarcode = null; lastRanked = null
        photo.clear(); photoOutput = null; trainOutput = null; currentLog = null; _noResult.value = null
        _stickerUps.value = null; _stickerAsked.value = true; _upsDone.value = false; _stickerOnly.value = true
        return true
    }

    /** Where the camera app saves the sticker photo (a content URI to the app's cache). */
    fun stickerPhotoUri(): Uri {
        val app = getApplication<Application>()
        val f = java.io.File(java.io.File(app.cacheDir, "sticker").apply { mkdirs() }, "sticker.jpg")
        return androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".files", f)
    }

    /** Reads the 1Z number off the sticker photo; it then fills the UPS card with its confidence. */
    fun readUpsSticker(uri: Uri) = readSticker { Images.fromUri(getApplication(), uri) }

    /** The sticker photo from the in-app sticker camera (already turned upright, maybe upside down). */
    fun readUpsStickerImage(img: GrayImage) = readSticker { img }

    /** The sticker's 1Z number confirmed on the live preview (no photo was needed). */
    fun useLiveUpsSticker(c: com.labelrescue.core.ups.UpsLiveConfirm.Confirmed) {
        val n = com.labelrescue.core.ups.UpsNumber(c.tracking, "UPS sticker (live, ${c.frames} frames${if (c.fused) " fused" else " agree"})", false, c.confidence)
        _stickerUps.value = n
        currentLog?.line("UPS sticker live: ${n.tracking}, ${c.frames} frames, fused=${c.fused}")
        _message.value = "UPS sticker read: ${n.grouped} (${(n.confidence * 100).toInt()}% sure)."
    }

    private fun readSticker(load: () -> GrayImage?) {
        viewModelScope.launch {
            _stickerBusy.value = true
            val r = withContext(Dispatchers.Default) {
                runCatching {
                    val img = load() ?: return@runCatching null
                    val t = com.labelrescue.app.pipeline.TextReader.single(getApplication())
                    // Held sideways the other way round, it arrives upside down: try that too.
                    // A sideways sticker the camera didn't turn upright: try the quarter turns last.
                    try { listOf(0, 2, 1, 3).firstNotNullOfOrNull { q -> com.labelrescue.core.ups.UpsSticker.read(t, if (q == 0) img else img.rotated90(q).first) } }
                    finally { (t as? AutoCloseable)?.close() }
                }.getOrNull()
            }
            _stickerBusy.value = false
            if (r == null) {
                _stickerAsked.value = false
                _message.value = "Couldn't read a UPS number on that photo. Take it closer, straight on, with the 1Z number sharp."
            } else {
                _stickerUps.value = r.number
                currentLog?.line("UPS sticker: ${r.number.tracking}, ${r.agreeing} of ${r.reads} reads agree, ${(r.number.confidence * 100).toInt()}%")
                _message.value = "UPS sticker read: ${r.number.grouped} (${(r.number.confidence * 100).toInt()}% sure)."
            }
            runCatching { java.io.File(java.io.File(getApplication<Application>().cacheDir, "sticker"), "sticker.jpg").delete() }
        }
    }

    private val _liveLog = MutableStateFlow<List<String>>(emptyList())
    /** Live scan view (owner, Dec 14): what the scan has read so far, and its Digit Crops as they appear. */
    private val _liveDigits = MutableStateFlow<com.labelrescue.core.fusion.LiveDigits?>(null)
    val liveDigits: StateFlow<com.labelrescue.core.fusion.LiveDigits?> = _liveDigits
    private val _liveCrops = MutableStateFlow(LiveCrops())
    val liveCrops: StateFlow<LiveCrops> = _liveCrops
    private val _step2 = MutableStateFlow<LiveStep2?>(null)
    private val _upsLive = MutableStateFlow<com.labelrescue.core.fusion.UpsLive?>(null)
    val upsLive: StateFlow<com.labelrescue.core.fusion.UpsLive?> = _upsLive
    /** Step 2's current barcode area and cleanup, with its cleaned-up image (live view). */
    val step2: StateFlow<LiveStep2?> = _step2
    /** When the current scan started (the live view's clock). */
    val scanStartedAt: Long get() = scanStartMs
    /** Developer Mode, a UPS label: the UPS number was confirmed or skipped (the USPS number may be confirmed after it). */
    private val _upsDone = MutableStateFlow(false)
    val upsDone: StateFlow<Boolean> = _upsDone
    fun skipUps() { currentLog?.line("UPS number skipped (can't confirm / no sticker)"); _upsDone.value = true }
    /** The number the scan ended on, for the closing animation. */
    fun answerNumber(): String? = photo.state.value?.ranked?.best?.tracking ?: photoOutput?.fullDecode?.tracking ?: _liveDigits.value?.top
    /** The latest diagnostic lines while a scan is processed (redacted). */
    val liveLog: StateFlow<List<String>> = _liveLog

    private companion object {
        /** Lines kept for the live view on the progress screen. */
        const val LIVE_LINES = 300
        /** Learn mode keeps at most this many intact labels per shipper (Mailer ID). */
        const val LEARN_LABELS_PER_SHIPPER = 5
    }

    // Declared last: uses the result controllers above.
    init {
        viewModelScope.launch {
            history.collect { list ->
                val stats = HistoryStats.from(list.filter { !it.source.startsWith("ups") }.map { it.tracking })
                if (stats != historyStats.value) {
                    historyStats.value = stats
                    // New learned priors: re-rank what's on screen.
                    manual.rerank(); photo.rerank()
                }
            }
        }
    }

}

/** UPS 1Z numbers from the owner's earlier exports, for the developer-mode browser test only. */
private val UPS_TEST_NUMBERS = listOf(
        "1Z16D1R0YN93545119",
        "1Z1969JFYW04614428",
        "1Z1BR496YW10171700",
        "1Z1W14X8YN98792941",
        "1Z207R7YYW05784076",
        "1Z22X54JYW83747209",
        "1Z299312YP57583007",
        "1Z2K1W60YW51415838",
        "1Z2K1W60YW66542860",
        "1Z2K1W60YW86370615",
        "1Z2K1W60YW95714656",
        "1Z2K2880YN24673330",
        "1Z3004Y3YW00693659",
        "1Z3Y568WYW00631694",
        "1Z596A4FYW01906035",
        "1Z877Y28YN10828353",
        "1Z8WY430YW26004514",
        "1ZH5A091YW41469254",
        "1ZK120V4YW07021715",
        "1ZK6B764YW65978013",
        "1ZY64289YN20279818",
        "1ZY8F962YW00368659",
        "1ZY8R144YW00767774"
)

/** Digit Crops cut during a scan (key = printed position) and where each sat in its photo (0..1). */
class LiveCrops(val crops: Map<Int, Bitmap> = emptyMap(), val boxes: Map<Int, android.graphics.RectF> = emptyMap())
/** Step 2 in the live view: what the barcode readers are on, with that cleaned-up copy. */
class LiveStep2(val view: com.labelrescue.core.fusion.Step2View, val image: Bitmap)

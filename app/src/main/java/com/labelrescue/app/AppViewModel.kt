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
import com.labelrescue.app.data.TrainQueueDisk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
    private suspend fun keepBurst(tracking: String, out: RecoveryOutput?, s: ScanState = cur): String? {
        out ?: return null
        if (!_devMode.value || s.discarded) return null // user mode keeps nothing
        val st = settings()
        if (!st.collectBursts) return null
        val frames = s.frames
        val id = s.id ?: return null
        return withContext(Dispatchers.IO) {
            val kind = bursts.kindOf(out, proven = true) ?: return@withContext null
            val note = runCatching { bursts.save(id, tracking, kind, frames, out.fullDecodeBy ?: "recovered") }.getOrNull()
            if (bursts.full) { st.collectBursts = false; (note ?: "") + " All burst samples collected; the switch is now off for good." } else note
        }?.also { _settingsUi.value = settingsUiFrom(st) }
    }

    /** Keep a damaged-barcode example when collecting training data is on (either setting). */
    private fun keepBarcodeExample(tracking: String, out: RecoveryOutput?, truthFrom: String, s: ScanState = cur) {
        out ?: return
        if (!_devMode.value || s.discarded) return // user mode keeps nothing
        val frames = s.frames
        hubScope.launch(Dispatchers.IO) {
            val st = settings()
            if (st.saveTrainingCrops || st.learnFromIntact) runCatching { if (barcodeExamples.save(tracking, out, frames, truthFrom)) s.savedBarcode = tracking }
            saveUpsCrops(out, s)
        }
    }

    /**
     * UPS Character Crops of every 1Z this scan proved by a barcode or MaxiCode, plus [owner] (a 1Z the owner confirmed).
     * Developer Mode, every scan, whatever happens to the USPS number (owner, Dec 19: every label gives every kind of data).
     * Runs on the caller's thread (IO); saving twice writes the same files again.
     */
    private fun saveUpsCrops(out: RecoveryOutput, s: ScanState, owner: String? = null) {
        if (!_devMode.value || s.discarded) return
        runCatching {
            val proven = out.ups.filter { it.tracking.startsWith("1Z") && (it.source.contains("barcode", true) || it.source.contains("MaxiCode", true)) }.map { it.tracking }
            // A clean barcode read or a UPS stop ends before any text is read (export 20261221-1911: 16 of 17 proven 1Z
            // numbers gave "0 printed 1Z lines read"): then the text reader looks at the first two photos for this alone.
            var extra: Pair<List<com.labelrescue.core.image.GrayImage>, List<com.labelrescue.core.ups.UpsLine>>? = null
            (proven + listOfNotNull(owner)).distinct().forEach { t ->
                if (t in s.savedUps) return@forEach
                // A rescan of the same package no longer overwrites the first scan's Character Crops, and discarding the
                // rescan no longer deletes them (Developer Mode audit, Dec 23): they are not this scan's.
                if (crops.hasUps(t)) { s.log?.line("UPS Character Crops for $t: kept from an earlier scan, not cut again"); return@forEach }
                var n = crops.saveUps(t, out, s.frames); var late = false
                if (n == 0 && out.upsLines.isEmpty()) {
                    val e = extra ?: run {
                        val small = s.frames.take(2).map { it.limited(1440) }
                        val reader = com.labelrescue.app.pipeline.TextReader.single(getApplication())
                        val lines = try {
                            small.flatMapIndexed { fi, f ->
                                reader.recognize(f).lines.filter { it.text.replace(" ", "").contains("1Z", ignoreCase = true) }.map { l ->
                                    com.labelrescue.core.ups.UpsLine(fi, l.elements.flatMap { it.symbols }
                                        .filter { it.text.length == 1 && it.text[0].isLetterOrDigit() && it.box != null }
                                        .map { it.text[0].uppercaseChar() to it.box!! })
                                }
                            }.filter { it.chars.size >= 18 }.take(8)
                        } finally { (reader as? AutoCloseable)?.close() }
                        (small to lines).also { extra = it }
                    }
                    n = crops.saveUps(t, e.second, e.first); late = true
                }
                if (n > 0) s.savedUps += t
                s.log?.line("UPS Character Crops for $t: $n saved (${if (late) "${extra?.second?.size ?: 0} printed 1Z lines read afterwards on 2 photos" else "${out.upsLines.size} printed 1Z lines read"}, ${s.frames.size} photos" + (if (t == owner && t !in proven) ", number confirmed by the owner" else "") + ")")
            }
            if (owner == null && proven.isEmpty() && out.ups.any { it.tracking.startsWith("1Z") })
                s.log?.line("UPS Character Crops: none saved, no 1Z of this scan is proven by a barcode (${out.ups.joinToString { it.source }})")
        }.onFailure { s.log?.line("UPS Character Crops: failed (${it.javaClass.simpleName})") }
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
    fun refreshExportLines() { viewModelScope.launch(Dispatchers.IO) { _exportLines.value = runCatching { exportContents() }.getOrDefault(emptyList()); refreshLastScanInfo() } }

    private suspend fun exportContents(): List<String> {
        val ctx = getApplication<Application>()
        fun n(c: Int, one: String, many: String = one + "s") = "$c ${if (c == 1) one else many}"
        val out = mutableListOf<String>()
        val scans = report.count(); val photos = report.photos().size
        if (scans > 0) out += "Training report: ${n(scans, "scan")}, ${n(photos, "label photo")}"
        crops.count().takeIf { it > 0 }?.let { out += n(it, "Digit Crop") }
        (crops.upsDir.listFiles()?.size ?: 0).takeIf { it > 0 }?.let { out += n(it, "UPS Character Crop") }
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
    /**
     * One scan's state. Developer Mode's Training Pass runs in the background after the answer (owner, Dec 15),
     * so an older scan's state must outlive the next scan: its pass, saves and log use its own [ScanState].
     */
    private class ScanState {
        @Volatile var id: String? = null
        @Volatile var startMs = 0L
        /** The barcode example this scan saved, if any (so a discard can remove it). */
        @Volatile var savedBarcode: String? = null
        @Volatile var time: String = ""
        /** Heat and memory at the scan's start and end (Developer Mode report). */
        @Volatile var device: String = ""
        @Volatile var confirmed: String? = null
        @Volatile var pasted: String? = null
        /** The number a confirm was already started for (set at once, so Done or a website answer never saves twice). */
        @Volatile var confirmAsked: String? = null
        /** Developer Mode: the UPS number typed or corrected for this scan, and where from ("label" / "sticker"). */
        @Volatile var ups: String? = null
        /** The 1Z numbers this scan saved UPS Character Crops for (Export Last Label sends them, a discard removes them). */
        val savedUps: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        /** Sticker sample folders this scan saved (Developer Mode): a discarded scan takes them along. */
        val stickerSampleIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        @Volatile var upsFrom: String? = null
        @Volatile var lastRanked: com.labelrescue.core.candidates.RankResult? = null
        /** How the scan ended (scan history file); empty while it runs. */
        @Volatile var ending: String = ""
        @Volatile var endMs = 0L
        @Volatile var sameLabelAgain = false
        @Volatile var log: DiagnosticLog? = null
        /** The answer pass's output (the results screen's evidence). */
        @Volatile var out: RecoveryOutput? = null
        @Volatile var noResult = false
        @Volatile var frames: List<GrayImage> = emptyList()
        @Volatile var uprightChecked = false
        @Volatile var barcodeCrop: NormRect? = null
        @Volatile var numberCrop: NormRect? = null
        /** The Training Pass's output (more Digit Crops and examples than the answer's). */
        @Volatile var trainOutput: RecoveryOutput? = null
        /** The output of a scan that found no USPS number (nothing found, UPS stop, UPS Only Label): its report + photo are kept too. */
        @Volatile var noOut: RecoveryOutput? = null
        /** Its queued background Training Pass (Developer Mode), if any. */
        @Volatile var item: TrainItem? = null
        /** Discarded by the person: its pass stops and nothing more of it is saved. */
        @Volatile var discarded = false
        /** Developer Mode: a website answer taken mid-scan cut its answer pass short (its report comes from the Training Pass). */
        @Volatile var earlyTake = false
        /** Mode at the scan's start, and the website troubles seen for it: its history file is rewritten after newer scans start. */
        @Volatile var dev = false
        @Volatile var websiteTrouble: String? = null
        @Volatile var badBarcode: String? = null
        /** Developer Mode: rebuilt from private storage at app start (its Training Pass was lost when the app closed). */
        @Volatile var resumed = false
        /** A photo confirm / website number whose saves wait for the Training Pass (kept on disk for a resumed pass). */
        @Volatile var confirmSave = false
        @Volatile var pasteSave = false
        /** Sent alone with Export Last Label: nothing more of it is written (its files left the phone). */
        @Volatile var exported = false
    }
    /** Copies this scan's website troubles (kept in globals that the next scan resets) into its state. */
    private fun noteWebsite(s: ScanState) {
        com.labelrescue.app.data.ScanHistory.websiteTrouble?.let { s.websiteTrouble = it }
        com.labelrescue.app.ui.AutoLookup.badBarcode?.let { s.badBarcode = it }
    }
    @Volatile private var cur = ScanState()
    private var scanId: String? get() = cur.id; set(v) { cur.id = v }
    private var scanStartMs: Long get() = cur.startMs; set(v) { cur.startMs = v }
    private var scanSavedBarcode: String? get() = cur.savedBarcode; set(v) { cur.savedBarcode = v }
    private var scanTime: String get() = cur.time; set(v) { cur.time = v }
    private var scanDevice: String get() = cur.device; set(v) { cur.device = v }
    private var scanConfirmed: String? get() = cur.confirmed; set(v) { cur.confirmed = v }
    private var scanPasted: String? get() = cur.pasted; set(v) { cur.pasted = v }
    private var scanUps: String? get() = cur.ups; set(v) { cur.ups = v }
    private var scanUpsFrom: String? get() = cur.upsFrom; set(v) { cur.upsFrom = v }
    private var lastRanked: com.labelrescue.core.candidates.RankResult? get() = cur.lastRanked; set(v) { cur.lastRanked = v }
    private var scanEnding: String get() = cur.ending; set(v) { cur.ending = v }
    private var scanEndMs: Long get() = cur.endMs; set(v) { cur.endMs = v }
    private var sameLabelAgain: Boolean get() = cur.sameLabelAgain; set(v) { cur.sameLabelAgain = v }
    private val recentTops = ArrayList<Pair<String, Long>>()

    /** The current scan's history file (every mode; [ScanHistory]): id to text. */
    private fun scanHistoryText(s: ScanState = cur): com.labelrescue.app.data.ScanHistory.Entry? {
        if (s.exported) return null
        val id = s.id ?: return null
        val log = s.log ?: return null
        if (s === cur) noteWebsite(s)
        val scanStartMs = s.startMs; val scanEndMs = s.endMs; val scanTime = s.time; val scanDevice = s.device
        val scanConfirmed = s.confirmed; val scanPasted = s.pasted; val scanUps = s.ups; val scanUpsFrom = s.upsFrom
        val lastRanked = s.lastRanked; val scanEnding = s.ending; val sameLabelAgain = s.sameLabelAgain
        val secs = ((if (scanEndMs > 0) scanEndMs else System.currentTimeMillis()) - scanStartMs) / 1000.0
        val out = s.out
        val sb = StringBuilder()
        sb.append("Label Rescue scan log · scan $id · $scanTime\n")
        sb.append("ENDED: ").append(scanEnding.ifEmpty { "still running when saved" }).append(" after %.1f s\n".format(secs))
        sb.append("app ${com.labelrescue.app.BuildConfig.VERSION_NAME} · ${if (s.dev) "Developer Mode" else "User Mode"} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · models: ${OnDeviceModels.status}\n")
        if (scanDevice.isNotEmpty()) sb.append("phone $scanDevice\n")
        sb.append(com.labelrescue.app.data.CrashLog.memory()).append("\n")
        sb.append("confirmed: ${scanConfirmed ?: "-"} · pasted from website: ${scanPasted ?: "-"} · UPS: ${scanUps ?: "-"}\n\n")
        sb.append("=== Result ===\n")
        if (out != null) {
            val entry = com.labelrescue.core.fusion.TrainingReport.entry(id, scanTime, "", out, lastRanked, scanConfirmed, scanPasted, scanUps, scanUpsFrom)
            sb.append(entry.lines().joinToString("\n") { DiagnosticLog.redactLine(it) }).append("\n")
        } else sb.append(if (s.noResult) "no number found\n" else "(no result yet)\n")
        sb.append("\n=== Recent app events ===\n").append(com.labelrescue.app.data.CrashLog.events()).append("\n")
        val dev = s.dev
        if (dev) sb.append("\n=== Scan log (Developer Mode: full, names kept) ===\n").append(com.labelrescue.app.data.ScanHistory.clip(log.text(redact = false), com.labelrescue.app.data.ScanHistory.DEV_MAX_CHARS)).append("\n")
        else sb.append("\n=== Scan log (names and addresses hidden) ===\n").append(com.labelrescue.app.data.ScanHistory.clip(log.text(redact = true))).append("\n")
        // Problems worth keeping the log for (owner: keep only the last 10 problem scans).
        val problems = ArrayList<String>()
        val app = getApplication<Application>()
        val quickStop = secs < 10 && (scanEnding == "cancelled" || scanEnding.startsWith("stopped"))
        if (scanEnding.isNotEmpty() && !scanEnding.startsWith("finished") && !quickStop) problems += scanEnding
        // A dual label that stopped on a clean UPS read has no USPS answer by design; the website gives the USPS number.
        val upsStop = (out?.ups?.isNotEmpty() == true || scanUps != null) && lastRanked?.best == null && out?.fullDecode == null
        if (scanEnding == "finished: no number found" && !upsStop) problems += "no number found"
        val slow = com.labelrescue.app.data.ScanHistory.slowLimit(app)
        if (secs > slow) problems += "slow: %.0f s (this phone's limit %.0f s)".format(secs, slow)
        val norm = { t: String? -> t?.filter { it.isLetterOrDigit() }?.uppercase()?.takeIf { it.isNotEmpty() } }
        val best = lastRanked?.best
        val top = norm(best?.tracking ?: out?.fullDecode?.tracking)
        // Compare tracking parts (a 420+ZIP prefix or spacing is not a difference).
        val same = { a: String -> top != null && (a.endsWith(top) || top.endsWith(a)) }
        val conf = norm(scanConfirmed)
        // A scan stopped before it had an answer (website answer taken mid-scan, UPS stop) has nothing to correct.
        conf?.takeIf { !same(it) && !(top == null && (s.earlyTake || upsStop)) }?.let { problems += if (lastRanked?.candidates.orEmpty().any { c -> norm(c.tracking) == it }) "answer corrected: the true number was ranked lower" else "answer corrected: the true number was not in the list" }
        norm(scanPasted)?.takeIf { top != null && !same(it) && it != conf }?.let { problems += "website number differed from the app's top answer" }
        if (top != null && norm(s.badBarcode)?.let { same(it) } == true) problems += "website flagged a bad barcode"
        s.websiteTrouble?.let { problems += it }
        // Unsure answers count only when nobody confirmed the top answer.
        if (out != null && best != null && best.confidence < 0.5 && conf?.let { same(it) } != true) problems += "unsure answer (top %.0f%%)".format(best.confidence * 100)
        if (sameLabelAgain) problems += "same label scanned again within 10 min"
        return com.labelrescue.app.data.ScanHistory.Entry(id, sb.toString(), ended = scanEnding.isNotEmpty(), problems = problems, dev = dev)
    }

    private fun saveScanHistory(s: ScanState = cur) {
        val app = getApplication<Application>()
        hubScope.launch(Dispatchers.IO) {
            // A resumed Training Pass: its log goes under the scan's earlier log (the answer pass's result isn't in memory).
            if (s.resumed) {
                val id = s.id ?: return@launch
                val text = s.log?.text(redact = false) ?: return@launch
                com.labelrescue.app.data.ScanHistory.appendDev(app, id, "=== Training Pass resumed after the app was closed ===\n" +
                    com.labelrescue.app.data.ScanHistory.clip(text, com.labelrescue.app.data.ScanHistory.DEV_MAX_CHARS))
                return@launch
            }
            scanHistoryText(s)?.let { com.labelrescue.app.data.ScanHistory.saveEntry(app, it) }
        }
    }

    private fun writeReport(s: ScanState = cur) {
        saveScanHistory(s)
        if (!_devMode.value || s.discarded) return // user mode keeps no training data (scan history above is the crash/hang log)
        val id = s.id ?: return
        // A scan that ended with no USPS answer (UPS stop, nothing found) whose number the owner then confirmed or pasted is
        // reported from the Training Pass's output (export 20261221-1911: scan 182534 had Digit Crops but no report entry or photo).
        // Dec 23 (Developer Mode audit): a scan with no USPS answer and no confirmed number got no report entry and no photo
        // at all (plain UPS labels, labels the app could not read: exactly the ones worth seeing). It is reported as it ended.
        val out = s.out ?: s.trainOutput?.takeIf { s.noResult && (s.confirmed ?: s.pasted) != null } ?: s.noOut ?: return
        val frames = s.frames
        val scanDevice = s.device; val scanTime = s.time; val lastRanked = s.lastRanked; val scanConfirmed = s.confirmed
        val scanPasted = s.pasted; val scanUps = s.ups; val scanUpsFrom = s.upsFrom
        val header = "app ${com.labelrescue.app.BuildConfig.VERSION_NAME} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} · models: ${OnDeviceModels.status}" + (if (scanDevice.isNotEmpty()) "\nphone $scanDevice" else "")
        val entry = com.labelrescue.core.fusion.TrainingReport.entry(id, scanTime, header, out, lastRanked, scanConfirmed, scanPasted, scanUps, scanUpsFrom?.let { "corrected in app, from the UPS $it" })
        // The burst's full-resolution photo when there is one: preview-sized frames are too small
        // to show a damaged 2D code's modules, and those are worth learning from.
        val full = frames.maxByOrNull { it.width.toLong() * it.height } ?: frames.getOrNull(out.privacyFrame)
        // The whole label at full resolution only when it wasn't read cleanly (the damaged ones are
        // what's worth studying); a clean read keeps a preview-sized photo. Crops are always full size.
        val damaged = out.fullDecode == null
        val frame = full
        val photoFrame = if (damaged) full else (frames.getOrNull(out.privacyFrame) ?: full)
        val truth = scanConfirmed ?: scanPasted ?: out.fullDecode?.takeIf { !out.fullDecodeOnce }?.tracking
        hubScope.launch(Dispatchers.IO) {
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
        // An export deletes what it sent: one taken while a background Training Pass still saves would lose that scan's data.
        if (hubCount.value > 0 || savesPending.get() > 0) {
            _message.value = "Not yet: the background Training Pass is still collecting data (see Home). Export once it's done."
            return
        }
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
                    // No Training Pass is queued (checked above): any scan folder left in private storage goes too.
                    TrainQueueDisk.clear(getApplication())
                }
                _reportCount.value = 0; _reportPhotos.value = 0; _reportPhoto.value = null
                refreshExportLines()
                if (r.parts > 1) _splitExport.value = SplitExport(r.parts, r.name, r.where)
                else _message.value = (if (r.parts > 1) "Saved ${r.parts} files (${r.name} and the next parts) to ${r.where}, each under 30 MB. Send them all" else "Saved ${r.name} to ${r.where} (${r.entries} files). Send that one file") + ": exports delete themselves in 10 minutes."
            }.onFailure { _message.value = "Couldn't save the export: ${it.message}" }
            loadSettings()
        }
    }

    /** The newest scan started in this app run (Export Last Label); null after a discard or before the first scan. */
    @Volatile private var lastScan: ScanState? = null

    private val _lastScanInfo = MutableStateFlow<String?>(null)
    /** What Export Last Label would send (null: nothing). */
    val lastScanInfo: StateFlow<String?> = _lastScanInfo

    /** The last scan's id and its number (confirmed, else pasted): from memory, else (app restarted) from its newest Developer Mode log. */
    private fun lastScanTarget(): Triple<String, String?, ScanState?>? {
        val ctx = getApplication<Application>()
        lastScan?.takeIf { !it.exported }?.let { s -> s.id?.let { return Triple(it, s.confirmed ?: s.pasted, s) } }
        if (lastScan != null) return null   // the last scan was already sent: older ones stay with the main export
        val f = com.labelrescue.app.data.ScanHistory.devFiles(ctx).firstOrNull() ?: return null
        val id = f.name.removePrefix("scan-").removeSuffix(".txt")
        val line = runCatching { f.useLines { l -> l.take(12).firstOrNull { it.startsWith("confirmed: ") } } }.getOrNull()
        val num = line?.split(" · ")?.mapNotNull { p -> p.substringAfter(": ", "").trim().takeIf { it.length >= 18 && it.all(Char::isLetterOrDigit) } }?.firstOrNull()
        return Triple(id, num, null)
    }

    private fun refreshLastScanInfo() {
        _lastScanInfo.value = runCatching {
            lastScanTarget()?.let { (id, num, s) ->
                "Scan $id" + (s?.time?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "") + (num?.let { " · $it" } ?: "") +
                    (if (s == null) " (from its log: the app restarted since)" else "")
            }
        }.getOrNull()
    }

    /**
     * Developer Mode "Export Last Label" (owner, Dec 15): everything of the last scan (its frames, full log, report
     * entry and photo, Barcode / Number Line / Data Matrix Crops, Digit Crops, barcode example, burst sample) in its own
     * ZIP in Downloads, deleted after 10 minutes like every export. Its files then leave the phone, so the main export
     * no longer holds them.
     */
    fun exportLastScan() {
        val app = getApplication<Application>()
        val target = lastScanTarget()
        if (target == null) { _message.value = "No scan to export (the last one was already sent or discarded)."; return }
        val s = target.third
        if (s != null && ((cur === s && _running.value) || pendingPass(s) != null || savesPending.get() > 0)) {
            _message.value = "Not yet: this scan is still running or its background Training Pass is still collecting data. Try again once it's done."
            return
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val (id, num, _) = target
                    val texts = ArrayList<Pair<String, ByteArray>>()
                    val files = ArrayList<Triple<String, java.io.File, Int>>()
                    val notes = StringBuilder()
                    notes.append("Label Rescue ${com.labelrescue.app.BuildConfig.VERSION_NAME} · Export Last Label · scan $id · ${java.util.Date()}\n")
                    notes.append("number: ${num ?: "-"}" + (s?.let { " · confirmed ${it.confirmed ?: "-"} · pasted ${it.pasted ?: "-"} · UPS ${it.ups ?: "-"} · ended: ${it.ending.ifEmpty { "-" }}" } ?: "") + "\n")
                    // The full log of this scan (not redacted), and its saved log files.
                    s?.log?.let { texts += "scan_log.txt" to it.text(redact = false).toByteArray() }
                    val hist = com.labelrescue.app.data.ScanHistory
                    val devLog = java.io.File(hist.devDir(app), "scan-$id.txt"); val probLog = java.io.File(hist.dir(app), "scan-$id.txt")
                    files += Triple("logs/developer_scan-$id.txt", devLog, 0); files += Triple("logs/problem_scan-$id.txt", probLog, 0)
                    // Every frame: from memory, else from the queued Training Pass's folder.
                    val frames = s?.frames?.takeIf { it.isNotEmpty() } ?: TrainQueueDisk.frames(app, id).orEmpty()
                    frames.forEachIndexed { i, f ->
                        val bmp = Images.toBitmap(f)
                        val bo = java.io.ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 92, bo); bmp.recycle()
                        texts += "frames/f%02d.jpg".format(i) to bo.toByteArray()
                    }
                    notes.append("frames: ${frames.size}" + (if (frames.isEmpty()) " (not in memory any more)" else "") + "\n")
                    // Training report entry and photo.
                    val rep = java.io.File(app.filesDir, "training_report")
                    files += Triple("report/$id.txt", java.io.File(rep, "$id.txt"), 0); files += Triple("report/$id.jpg", java.io.File(rep, "$id.jpg"), 1)
                    // Barcode / Number Line / Data Matrix Crops (+ their csv rows).
                    scanCrops.dir.listFiles { f -> f.name.startsWith("${id}_") }.orEmpty().forEach { files += Triple("scan_crops/${it.name}", it, 1) }
                    java.io.File(scanCrops.dir, "scan_crops.csv").takeIf { it.exists() }?.let { c ->
                        val l = c.readLines(); texts += "scan_crops/scan_crops.csv" to (l.take(1) + l.drop(1).filter { it.split(',').getOrNull(1) == id }).joinToString("\n", postfix = "\n").toByteArray()
                    }
                    // Digit Crops, the damaged barcode example and UPS Character Crops of its number(s).
                    val digit = num?.let { t -> crops.items().filter { it.tracking == t } }.orEmpty()
                    digit.forEach { files += Triple("training_crops/${it.file.name}", it.file, 3) }
                    if (digit.isNotEmpty()) texts += "training_crops/labels.csv" to digit.joinToString("", prefix = "file,digit,trusted,agreed_by,tracking\n") { "${it.file.name},${it.digit},${if (it.trusted) 1 else 0},${it.agreedBy},${it.tracking}\n" }.toByteArray()
                    val bc = s?.savedBarcode ?: num
                    val bcFiles = bc?.let { b -> barcodeExamples.dir.listFiles { f -> f.name.startsWith(b + "_") }.orEmpty().toList() }.orEmpty()
                    bcFiles.forEach { files += Triple("barcode_examples/${it.name}", it, 3) }
                    val upsNums = (s?.savedUps.orEmpty() + listOfNotNull(s?.ups) + (s?.trainOutput ?: s?.out)?.ups.orEmpty().map { it.tracking }).toSet()
                    val upsFiles = crops.upsDir.listFiles { f -> upsNums.any { u -> f.name.startsWith(u + "_") } }.orEmpty().toList()
                    upsFiles.forEach { files += Triple("ups_crops/${it.name}", it, 3) }
                    // Burst sample (Developer Mode switch).
                    val burstDirs = bursts.dir.listFiles { f -> f.isDirectory && f.name.endsWith("_$id") }.orEmpty().toList()
                    for (d in burstDirs) d.listFiles().orEmpty().forEach { files += Triple("burst_samples/${d.name}/${it.name}", it, if (it.extension == "png") 6 else 5) }
                    // UPS sticker samples of this scan (its 1Z, or saved since it started), crash records and the Phone Speed Check.
                    val stickerDirs = runCatching { stickerSamples.pending() }.getOrDefault(emptyList())
                        .filter { d -> upsNums.any { d.name.contains(it) } || (s != null && s.startMs > 0 && d.lastModified() >= s.startMs) }
                    for (d in stickerDirs) d.walkTopDown().filter { it.isFile }.forEach { f -> files += Triple("sticker_samples/${d.name}/${f.relativeTo(d).invariantSeparatorsPath}", f, if (f.extension == "txt") 0 else 2) }
                    val crashFiles = java.io.File(app.filesDir, "crash_logs").listFiles { f -> f.isFile }.orEmpty().toList()
                    crashFiles.forEach { files += Triple("crash_logs/${it.name}", it, 0) }
                    com.labelrescue.app.pipeline.PhoneSpeedCheck.file(app).takeIf { it.exists() && it.length() > 0 }?.let { files += Triple(com.labelrescue.app.pipeline.PhoneSpeedCheck.FILE, it, 0) }
                    notes.append("Digit Crops ${digit.size} · barcode examples ${bcFiles.size} · UPS Character Crops ${upsFiles.size} · burst samples ${burstDirs.size} · UPS sticker samples ${stickerDirs.size} · crash records ${crashFiles.size}\n")
                    notes.append("Explain this label to Claude in chat; this ZIP deletes itself from Downloads in 10 minutes.\n")
                    texts.add(0, "README.txt" to notes.toString().toByteArray())
                    val r = com.labelrescue.app.data.TrainingExport.writeLast(app, id, texts, files)
                    // Sent: this scan's files leave the phone (the main export no longer holds them); nothing more of it is written.
                    s?.exported = true; s?.discarded = true
                    devLog.delete(); probLog.delete()
                    report.remove(id); scanCrops.remove(id); TrainQueueDisk.delete(app, id)
                    digit.forEach { crops.delete(it) }
                    bc?.let { b -> if (bcFiles.isNotEmpty()) barcodeExamples.remove(b) }
                    upsFiles.forEach { it.delete() }
                    burstDirs.forEach { it.deleteRecursively() }
                    // Found from its log (app restarted): remembered as sent, so the next press doesn't send an older scan.
                    if (s == null) lastScan = ScanState().also { it.id = id; it.exported = true }
                    r
                }
            }
            res.onSuccess { r ->
                com.labelrescue.app.data.ExportCleanup.schedule(app)
                _message.value = (if (r.parts > 1) "Saved ${r.parts} files (${r.name} and the next parts) to ${r.where}, each under 30 MB. Send them all"
                    else "Saved ${r.name} to ${r.where} (${r.entries} files). Send that one file") + ": it deletes itself in 10 minutes. This scan is no longer in the main export."
            }.onFailure { _message.value = "Couldn't export the last scan: ${it.message}" }
            withContext(Dispatchers.IO) { _reportCount.value = report.count(); _reportPhotos.value = report.photos().size }
            refreshExportLines()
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
        val s = cur
        // At once: a website answer handled right after this must already see UPS as done.
        _upsDone.value = true
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { db.confirmed().insert(ConfirmedNumber(tracking = t, confirmedAt = System.currentTimeMillis(), source = "ups-$from")) }
            }
            s.log?.line("UPS number confirmed in app ($from): $t")
            s.ups = t; s.upsFrom = from; writeReport(s); persistMeta(s)
            (s.trainOutput ?: s.out)?.let { o -> withContext(Dispatchers.IO) { saveUpsCrops(o, s, owner = t) } }
            keepStickerShot(t, from)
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
        val s = cur
        s.confirmAsked = tracking
        viewModelScope.launch {
            db.confirmed().insert(ConfirmedNumber(tracking = tracking, confirmedAt = System.currentTimeMillis(), source = "photo"))
            s.confirmed = tracking; writeReport(s)
        }
    }

    fun confirm(tracking: String, source: String) {
        // This scan's state: the person may be on a newer scan by the time its background Training Pass ends.
        val s = cur
        if (s.confirmAsked == tracking || s.confirmed == tracking) return
        s.confirmAsked = tracking
        savesPending.incrementAndGet()
        // Not viewModelScope: the saves wait for the Training Pass, which outlives this screen (closing the app).
        hubScope.launch {
          try {
            db.confirmed().insert(ConfirmedNumber(tracking = tracking, confirmedAt = System.currentTimeMillis(), source = source))
            var res: TrainingCrops.SaveResult? = null
            if (source == "photo") { s.confirmed = tracking; writeReport(s) }
            if (source == "photo") pendingPass(s)?.let {
                // On disk too: if Android closes the app first, the resumed pass makes these saves.
                s.confirmSave = true; persistMeta(s)
                _message.value = "Saved $tracking. Its training data is kept once this scan's background Training Pass ends."; it.await()
            }
            if (s.discarded) return@launch
            val out = s.trainOutput ?: s.out
            if (source == "photo" && out != null && settings().saveTrainingCrops) {
                // Trusted only when the barcode itself proved the number (learn mode saves those).
                // A shipper already in the training data: easy clean digits are left out (a new shipper keeps all).
                res = withContext(Dispatchers.IO) { runCatching { crops.save(tracking, out, s.frames, trusted = false, keepEasy = crops.labelsFromSameShipper(tracking) == 0) }.getOrNull() }
            }
            if (source == "photo") keepBarcodeExample(tracking, out, "confirmed", s)
            val burstNote = if (source == "photo") keepBurst(tracking, out, s) else null
            _message.value = "Saved $tracking. Its Mailer ID and service code now help rank future labels." + (res?.let { r ->
                " ${r.saved} digit crops kept for retraining" +
                    (if (r.skipped > 0) ", ${r.skipped} skipped (no reader agreed with the digit)" else "") +
                    (if (r.easy > 0) ", ${r.easy} easy ones left out" else "") + (if (r.damagedLine) " (damaged number line, kept whole)" else "") + (if (r.odd > 0) " (${r.odd} odd-looking by picture)" else "") + "."
            } ?: "") + (burstNote?.let { " $it" } ?: "")
          } finally { savesPending.decrementAndGet() }
        }
    }

    /**
     * A USPS number from elsewhere (copied from ups.com) for the photographed label: set as every
     * digit of the result when the formats match. False if they don't (the caller opens it as a
     * typed number instead).
     */
    fun useUspsNumber(n: com.labelrescue.core.usps.ParsedNumber): Boolean {
        // Whatever the format, it's the photographed label's real number: record it for the report.
        val s = cur
        s.log?.line("USPS number pasted from the website: ${n.tracking}")
        s.pasted = n.tracking
        writeReport(s)
        if (_devMode.value) {
            // The website is the confirmation (owner, Dec 16): saved like "This is correct" (Digit Crops, barcode example, burst).
            confirm(n.tracking, "photo")
        } else {
            savesPending.incrementAndGet()
            pendingPass(s)?.let { s.pasteSave = true }
            persistMeta(s)
            hubScope.launch { try { pendingPass(s)?.await(); keepBarcodeExample(n.tracking, s.trainOutput ?: s.out, "pasted", s) } finally { savesPending.decrementAndGet() } }
        }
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
    init { viewModelScope.launch { _devMode.value = settings().devMode; resumeLostPasses() } }

    fun setDevMode(on: Boolean) {
        viewModelScope.launch {
            val st = settings(); withContext(Dispatchers.IO) { st.devMode = on }
            _devMode.value = on
            _message.value = if (on) "Developer mode on" else "Developer mode off"
        }
    }

    /** User mode: forget the scan (photos, reading, log) once its result is left. */
    fun endScan() {
        noteWebsite(cur)
        if (_devMode.value) return
        clearFrames(); photo.clear(); photoOutput = null; trainOutput = null; currentLog = null; _noResult.value = null; cur.frames = emptyList()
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

    private var photoOutput: RecoveryOutput? get() = cur.out; set(v) { cur.out = v }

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
    /**
     * Developer Mode: a mid-scan website answer was taken. The answer pass stops like User Mode's (the number
     * prints at once) and the scan's Training Pass is queued once that pass has ended (main thread).
     */
    fun earlyTaken() {
        val s = cur
        s.log?.line("mid-scan website answer taken; the scan stops here and its Training Pass runs in the background")
        if (s.ending.isEmpty()) s.ending = "finished: website answer taken mid-scan"
        s.earlyTake = true
        val j = job
        // The item exists at once, so the website number's save (useUspsNumber, right after) waits for this pass.
        val item = if (_devMode.value && !s.discarded && s.item == null) TrainItem(s, null).also { s.item = it } else null
        cancelRecovery()
        if (item != null) hubScope.launch { j?.join(); queueTraining(s, null, item) }
    }
    /**
     * Developer Mode dual label: the USPS number is already proven mid-scan and only UPS is missing, so ups.com is asked
     * next, ahead of anything else waiting, with the best 1Z read so far (the print screen needs both confirmed).
     */
    fun askUpsNext(n: String) = synchronized(earlyQueue) {
        if (earlyStopped) return@synchronized
        currentLog?.line("mid-scan website check (UPS, to finish a dual label): $n")
        earlyQueue.addFirst(RecoveryPipeline.Leaders(listOf(n), listOf(1.0), emptyList(), ups = true))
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
    // Every live screen's answer pass pauses the background Training Passes (the queue is app-wide, see Hub).
    init { liveVms.add(this) }
    /** Developer Mode: a background Training Pass is queued or running (app-wide). */
    val training: StateFlow<Boolean> = hubTraining
    /** How many scans' Training Passes are queued or running (Developer Mode home shows it; app-wide). */
    val trainCount: StateFlow<Int> = hubCount
    /** The current scan's Training Pass output. */
    private var trainOutput: RecoveryOutput? get() = cur.trainOutput; set(v) { cur.trainOutput = v }
    /** [s]'s background Training Pass while it is still queued or running (its saves wait for it), else null. */
    private fun pendingPass(s: ScanState) = s.item?.done?.takeIf { !it.isCompleted }
    val running: StateFlow<Boolean> = _running

    /**
     * Developer Mode Background Training Pass (owner, Dec 15): after the answer is shown, every frame is read again with
     * no time limits so all the training data is kept, while the person prints and goes home. One pass at a time, in
     * scan order; a new scan's answer pass has priority: the pass pauses (inside its cancelled() checks) while any answer
     * pass runs, and the paused time doesn't count against its time limits. The answer shown never changes.
     */
    private inner class TrainItem(val s: ScanState, val first: RecoveryOutput?) {
        /** The screen that queued it (its pass runs there even after the screen closes). */
        val vm: AppViewModel get() = this@AppViewModel
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        val queuedMs = System.currentTimeMillis()
        /** Times its pass started (kept on disk: a pass that already died once while resumed isn't tried again). */
        @Volatile var attempts = 0
        /** Its pass ended: a disk save still in flight writes nothing. */
        @Volatile var finished = false
        private var pausedTotal = 0L
        private var pausedSince = 0L
        @Volatile var pauses = 0
        @Synchronized fun pausedMs(): Long = pausedTotal + if (pausedSince > 0) System.currentTimeMillis() - pausedSince else 0L
        /** Blocks the pass's thread while a newer scan's answer pass runs or the camera is open. */
        fun waitForAnswerPass(active: () -> Boolean) {
            if (!holdPass()) return
            synchronized(this) { if (pausedSince == 0L) { pausedSince = System.currentTimeMillis(); pauses++ } }
            try {
                while (holdPass() && !s.discarded && active()) Thread.sleep(50)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                synchronized(this) { if (pausedSince > 0) { pausedTotal += System.currentTimeMillis() - pausedSince; pausedSince = 0L } }
            }
        }
    }

    /** The scan service (wake lock) stays on while any screen's answer pass or a Training Pass runs. */
    private fun stopServiceIfIdle() { if (!anyAnswering() && hubCount.value == 0) ScanService.stop(getApplication()) }

    /** [s]'s fields for its folder in private storage (null: discarded or its pass already ended, nothing is kept). */
    private fun metaOf(s: ScanState, item: TrainItem): Map<String, String>? {
        if (s.discarded || item.finished) return null
        val m = linkedMapOf(
            "id" to (s.id ?: return null), "startMs" to "${s.startMs}", "time" to s.time, "device" to s.device,
            "ending" to s.ending, "endMs" to "${s.endMs}", "earlyTake" to "${s.earlyTake}", "queuedMs" to "${item.queuedMs}",
            "attempts" to "${item.attempts}", "confirmSave" to "${s.confirmSave}", "pasteSave" to "${s.pasteSave}",
        )
        fun put(k: String, v: String?) { if (v != null) m[k] = v }
        fun rect(r: NormRect?) = r?.let { "${it.left},${it.top},${it.right},${it.bottom}" }
        put("confirmed", s.confirmed); put("pasted", s.pasted); put("ups", s.ups); put("upsFrom", s.upsFrom)
        put("websiteTrouble", s.websiteTrouble); put("badBarcode", s.badBarcode); put("savedBarcode", s.savedBarcode)
        put("barcodeCrop", rect(s.barcodeCrop)); put("numberCrop", rect(s.numberCrop))
        return m
    }

    /** Rewrites [s]'s saved fields (a confirm or website number while its pass waits); not saved: nothing. */
    private fun persistMeta(s: ScanState) {
        val item = s.item ?: return
        val id = s.id ?: return
        val app = getApplication<Application>()
        hubScope.launch(Dispatchers.IO) { TrainQueueDisk.update(app, id) { metaOf(s, item) } }
    }

    /** A scan rebuilt from its folder (its photos load when its pass starts). */
    private fun scanFrom(m: Map<String, String>): ScanState = ScanState().apply {
        fun rect(k: String) = m[k]?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 4 }?.let { NormRect(it[0], it[1], it[2], it[3]) }
        id = m["id"]; startMs = m["startMs"]?.toLongOrNull() ?: 0L; time = m["time"].orEmpty(); device = m["device"].orEmpty()
        ending = m["ending"].orEmpty(); endMs = m["endMs"]?.toLongOrNull() ?: 0L; earlyTake = m["earlyTake"] == "true"
        confirmed = m["confirmed"]; pasted = m["pasted"]; ups = m["ups"]; upsFrom = m["upsFrom"]
        websiteTrouble = m["websiteTrouble"]; badBarcode = m["badBarcode"]; savedBarcode = m["savedBarcode"]
        barcodeCrop = rect("barcodeCrop"); numberCrop = rect("numberCrop")
        confirmSave = m["confirmSave"] == "true"; pasteSave = m["pasteSave"] == "true"
        dev = true; resumed = true; log = DiagnosticLog()
    }

    /**
     * Once per app start (owner, Dec 15): Training Passes lost when Android closed the app run again from private
     * storage; ones that can't are deleted. Both are noted in crash_logs/training_passes.txt (exported).
     */
    private suspend fun resumeLostPasses() {
        if (startupChecked) return
        startupChecked = true
        val app = getApplication<Application>()
        // Only folders from before this start (a scan queued meanwhile is this run's own).
        val left = withContext(Dispatchers.IO) { TrainQueueDisk.leftovers(app).filter { it.dir.lastModified() < PROCESS_START_MS } }
        if (left.isEmpty()) return
        val resumed = ArrayList<String>(); val lost = ArrayList<String>()
        for (l in left) {
            val m = l.meta
            val attempts = m?.get("attempts")?.toIntOrNull() ?: 0
            val why = when {
                m == null || m["id"] != l.id -> "its photos weren't fully saved"
                !_devMode.value -> "Developer Mode is off"
                attempts >= 2 -> "the app stopped again during its resumed pass"
                else -> null
            }
            if (why != null) { lost += "${l.id} ($why)"; withContext(Dispatchers.IO) { TrainQueueDisk.delete(app, l.id) }; continue }
            val s = scanFrom(m!!)
            s.log?.line("Training pass resumed at app start (the app was closed before it finished; ${if (attempts == 0) "it hadn't started" else "it had started"})")
            val item = TrainItem(s, null).also { it.attempts = attempts }
            s.item = item
            enqueue(item)
            resumed += l.id
        }
        val line = "app start: ${resumed.size} Training Pass(es) resumed" + (if (resumed.isNotEmpty()) " (${resumed.joinToString()})" else "") +
            "; ${lost.size} lost" + (if (lost.isNotEmpty()) ": ${lost.joinToString()}" else "")
        com.labelrescue.app.data.CrashLog.note(line)
        withContext(Dispatchers.IO) { TrainQueueDisk.note(app, line) }
        if (resumed.isNotEmpty()) _message.value = "Resumed ${resumed.size} background Training Pass${if (resumed.size == 1) "" else "es"} stopped when the app was closed."
    }

    /** Adds [item] to the app-wide queue and starts the runner (main thread). */
    private fun enqueue(item: TrainItem) {
        hubQueue.addLast(item)
        hubCount.value = hubQueue.size; hubTraining.value = true
        ScanService.start(getApplication())
        if (hubRunner?.isActive != true) hubRunner = hubScope.launch { runTrainQueue() }
    }

    /** Queues [s]'s Training Pass (main thread). [first] = the answer pass's output (null: a website answer cut it short). */
    private fun queueTraining(s: ScanState, first: RecoveryOutput?, pre: TrainItem? = null) {
        if (s.discarded || (s.item != null && s.item !== pre)) { pre?.done?.complete(Unit); stopServiceIfIdle(); return }
        // Waiting = not yet started (the first item is running while the runner is active).
        val waiting = hubQueue.size - if (hubRunner?.isActive == true && hubQueue.isNotEmpty()) 1 else 0
        if (waiting >= TRAIN_QUEUE_MAX) {
            pre?.done?.complete(Unit)
            stopServiceIfIdle()
            // Each waiting scan holds its photos in memory: past this, the answer pass's training data is kept instead.
            s.log?.line("Training pass skipped: $TRAIN_QUEUE_MAX scans already waiting; training data kept from the answer pass")
            _message.value = "$TRAIN_QUEUE_MAX Training Passes are already waiting, so this scan keeps the answer pass's training data only."
            if (first != null) hubScope.launch { saveLearned(s, first) }
            return
        }
        val item = pre ?: TrainItem(s, first)
        s.item = item
        enqueue(item)
        // Kept in private storage too, so a pass lost when Android closes the app runs at the next start.
        val id = s.id
        if (id != null) {
            val app = getApplication<Application>(); val frames = s.frames
            hubScope.launch(Dispatchers.IO) {
                if (!TrainQueueDisk.save(app, id, frames) { metaOf(s, item) } && !item.finished && !s.discarded)
                    s.log?.line("Training pass: couldn't keep this scan in private storage (its pass runs only while the app stays open)")
            }
        }
    }

    /** One pass at a time, oldest first, app-wide (main thread; the passes themselves run on IO threads). */
    private suspend fun runTrainQueue() {
        while (true) {
            val item = hubQueue.firstOrNull() ?: break
            // Each item runs on the screen that queued it (a closed screen's scans still finish).
            try { item.vm.trainingPass(item) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                item.s.log?.line("training pass: saving failed: ${e.javaClass.simpleName}: ${e.message}")
                com.labelrescue.app.data.CrashLog.caught(getApplication(), e)
            } finally {
                hubQueue.remove(item)
                hubCount.value = hubQueue.size
                // Its pass ended (or was discarded): its folder in private storage goes.
                item.finished = true
                item.s.id?.let { id -> val app = getApplication<Application>(); hubScope.launch(Dispatchers.IO) { TrainQueueDisk.delete(app, id) } }
                item.done.complete(Unit)
            }
        }
        hubTraining.value = false
        stopServiceIfIdle()
    }

    private suspend fun trainingPass(item: TrainItem) {
        val s = item.s
        val log = s.log ?: return
        if (s.discarded) { log.line("Training pass: not run (scan discarded)"); return }
        val app = getApplication<Application>()
        val id = s.id
        // Counted on disk before it runs: a resumed pass that dies again isn't tried a third time.
        item.attempts++
        if (id != null) withContext(Dispatchers.IO) { TrainQueueDisk.update(app, id) { metaOf(s, item) } }
        if (s.resumed && s.frames.isEmpty()) {
            val frames = id?.let { withContext(Dispatchers.IO) { TrainQueueDisk.frames(app, it) } }
            if (frames == null) {
                val line = "Training pass $id lost: its saved photos couldn't be read"
                com.labelrescue.app.data.CrashLog.note(line)
                withContext(Dispatchers.IO) { TrainQueueDisk.note(app, line) }
                return
            }
            s.frames = frames
        }
        val t0 = System.currentTimeMillis()
        val runner = kotlin.coroutines.coroutineContext[Job]
        val active = { runner?.isActive != false }
        // The scan's log file every ~10 s while the pass runs: a hang shows where it stopped (a resumed pass appends once, at its end).
        val ticker = if (s.resumed) null else hubScope.launch(Dispatchers.IO) {
            while (true) { kotlinx.coroutines.delay(10_000); scanHistoryText(s)?.let { com.labelrescue.app.data.ScanHistory.saveEntry(app, it) } }
        }
        val full = try {
            log.section("Training pass (Developer Mode, in the background): every frame, no time limits; the answer shown stays")
            if (t0 - item.queuedMs > 1000) log.line("waited %.1f s for older scans' Training Passes".format((t0 - item.queuedMs) / 1000.0))
            withContext(Dispatchers.IO) {
                // Tried again after the app stopped during it (owner's crash, Dec 18: inside ML Kit's barcode reader, twice): this
                // time without that reader, so the pass ends and the app doesn't stop a second time.
                val retry = item.attempts > 1
                if (retry) log.line("Training pass tried again after the app stopped during it: ML Kit's barcode reader left out this time")
                try { readLabel(s, log, gen = -1, fast = false, cancelled = { item.waitForAnswerPass(active); s.discarded || !active() }, pausedMs = item::pausedMs, retry = retry) }
                finally { com.labelrescue.app.data.CrashLog.passEnded() }
            }
        } catch (e: CancelledException) {
            null
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log.line("training pass failed: ${e.javaClass.simpleName}: ${e.message}")
            com.labelrescue.app.data.CrashLog.caught(app, e)
            null
        } catch (e: OutOfMemoryError) {
            log.line("training pass: out of memory")
            com.labelrescue.app.data.CrashLog.caught(app, e)
            null
        } finally {
            ticker?.cancel()
        }
        val first = item.first
        log.line("Training pass ${if (full != null) "done" else "stopped"} after %.1f s".format((System.currentTimeMillis() - t0) / 1000.0) +
            (if (item.pauses > 0) " (paused ${item.pauses}x, %.1f s, while newer scans found their answers or the camera was open)".format(item.pausedMs() / 1000.0) else "") +
            (full?.let { f -> "; its barcode read: ${f.fullDecode?.tracking ?: "-"}; Digit Crops ${f.locations.size} (answer pass ${first?.locations?.size ?: "-"})" } ?: ""))
        if (s.discarded) { saveScanHistory(s); return }
        if (full != null) s.trainOutput = full
        // A website answer taken mid-scan cut the answer pass short: the report is made from this pass instead.
        val noAnswer = s.earlyTake && s.out == null
        if (noAnswer && full?.format != null) s.out = full
        (full ?: first)?.let { saveLearned(s, it) }
        if (s.resumed) resumedSaves(s)
        if ((noAnswer && s.out != null) || (s.noResult && s.out == null && full != null && (s.confirmed ?: s.pasted) != null)) writeReport(s) else saveScanHistory(s)
    }

    /** A resumed pass makes the saves that a confirm or website number was waiting for when the app closed. */
    private suspend fun resumedSaves(s: ScanState) {
        val out = s.trainOutput ?: return
        if (s.discarded) return
        if (s.confirmSave) s.confirmed?.let { t ->
            if (settings().saveTrainingCrops) withContext(Dispatchers.IO) { runCatching { crops.save(t, out, s.frames, trusted = false, keepEasy = crops.labelsFromSameShipper(t) == 0) } }
            keepBarcodeExample(t, out, "confirmed", s)
            keepBurst(t, out, s)
            s.log?.line("training data for confirmed number $t kept (confirmed before the app closed)")
        }
        if (s.pasteSave) s.pasted?.let { keepBarcodeExample(it, out, "pasted", s); s.log?.line("damaged barcode example for website number $it kept") }
    }

    /** Learn mode saves (Developer Mode only): from the Training Pass's output when it finished. */
    private suspend fun saveLearned(s: ScanState, out: RecoveryOutput) {
        if (s.discarded) return
        // UPS Character Crops of every barcode-proven 1Z, on every scan (UPS stop, UPS-only label, clean USPS read alike).
        withContext(Dispatchers.IO) { saveUpsCrops(out, s) }
        val frames = s.frames
        // Learn mode: an intact label's barcode proved the number, so its located printed
        // digits are saved right away as trusted training crops (no confirmation needed).
        // A barcode read only once, unbacked, proves nothing yet: no training data from it.
        val fd = out.fullDecode?.takeIf { !out.fullDecodeOnce }
        // A 2D code (or another barcode) proved the number while the main 1D barcode didn't
        // read: that barcode is a labeled example of real damage.
        if (fd != null && !out.barcodeRead) keepBarcodeExample(fd.tracking, out, "2d-code", s)
        // A decode proves the number: perfect (clean early read) or damaged (only a 2D code read) burst samples.
        if (fd != null) keepBurst(fd.tracking, out, s)?.let { n -> if (_message.value == null) _message.value = n }
        // Learn mode: where this intact label's barcodes sat, to look there first on damaged ones.
        var layoutNote = ""
        if (fd != null && out.layoutSamples.isNotEmpty() && _devMode.value) {
            val n = withContext(Dispatchers.IO) { runCatching { barcodeLayouts.add(out.layoutSamples) }.getOrNull() }
            if (n != null) layoutNote = " Barcode position learned ($n known)."
        }
        if (fd != null && out.locations.isEmpty() && layoutNote.isNotEmpty()) _message.value = "Learn mode:$layoutNote"
        if (fd != null && out.locations.isNotEmpty() && _devMode.value && settings().learnFromIntact) {
            val same = withContext(Dispatchers.IO) { crops.labelsFromSameShipper(fd.tracking) }
            if (same >= LEARN_LABELS_PER_SHIPPER) {
                // Enough of this shipper's printer and font: more clean digits would only crowd out other fonts.
                // Digits a reader was not sure of are real damage with a proven number: always kept (owner, Dec 19).
                val res = withContext(Dispatchers.IO) { runCatching { crops.save(fd.tracking, out, frames, trusted = true, keepEasy = false, hardOnly = true) }.getOrNull() }
                _message.value = if ((res?.saved ?: 0) > 0)
                    "Learn mode: already have $same labels from this shipper; ${res?.saved} hard digit crops saved" + (if (res?.damagedLine == true) " (damaged number line, kept whole)" else "") + (res?.odd?.takeIf { it > 0 }?.let { " ($it odd-looking by picture)" } ?: "") + "." + layoutNote
                else "Learn mode: already have $same labels from this shipper, so this one isn't saved. Labels from other shippers help more." + layoutNote
            } else {
                val res = withContext(Dispatchers.IO) { runCatching { crops.save(fd.tracking, out, frames, trusted = true, keepEasy = same == 0) }.getOrNull() }
                _message.value = "Learn mode: ${res?.saved ?: 0} digit crops saved from this intact label" +
                    (res?.skipped?.takeIf { it > 0 }?.let { " ($it skipped)" } ?: "") + (res?.easy?.takeIf { it > 0 }?.let { " ($it easy ones left out)" } ?: "") + (if (res?.damagedLine == true) " (damaged number line, kept whole)" else "") + (res?.odd?.takeIf { it > 0 }?.let { " ($it odd-looking by picture)" } ?: "") + " (${same + 1} of $LEARN_LABELS_PER_SHIPPER from this shipper)." + layoutNote
            }
        }
    }

    private val _speedCheck = MutableStateFlow<String?>(null)
    /** Phone Speed Check (audit A8): its progress line, then its numbers. */
    val speedCheck: StateFlow<String?> = _speedCheck
    private var speedJob: Job? = null
    fun runSpeedCheck() {
        if (speedJob?.isActive == true) return
        if (_running.value || hubTraining.value) { _speedCheck.value = "Not now: a scan or a background Training Pass is running."; return }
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
        // Only the answer pass is cancelled: older scans' background Training Passes go on (paused while this one runs).
        job?.cancel()
        photo.clear(); _noResult.value = null; _status.value = null
        _stickerUps.value = null; _stickerAsked.value = false; _stickerOnly.value = false
        keepStickerShot(null, "")
        val frames = _frames.value
        if (frames.isEmpty()) {
            // Never a silent stop: the progress screen leaves (running stays false) with this note.
            com.labelrescue.app.data.CrashLog.note("startRecovery: no frames")
            showMessage("No pictures were captured. Please scan again.")
            return
        }
        val log = DiagnosticLog()
        noteWebsite(cur)
        val s = ScanState().also { it.log = log; it.frames = frames; it.barcodeCrop = _barcodeCrop.value; it.numberCrop = _numberCrop.value; it.dev = _devMode.value }
        cur = s
        lastScan = s
        currentLog = log
        com.labelrescue.app.data.ScanHistory.websiteTrouble = null
        com.labelrescue.app.ui.AutoLookup.badBarcode = null
        com.labelrescue.app.data.ScanHistory.builder = { scanHistoryText() }
        com.labelrescue.app.data.CrashLog.redactProgress = !_devMode.value
        com.labelrescue.app.data.CrashLog.current = log
        com.labelrescue.app.data.NativeWatch.reset()
        com.labelrescue.app.data.CrashLog.note(com.labelrescue.app.data.CrashLog.memory())
        com.labelrescue.app.ui.AutoLookup.scanNo++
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
                    val f = s.frames.getOrNull(loc.frame) ?: continue
                    val b = runCatching { Images.digitCrop(f, loc.box, 96).let { if (loc.blank) Images.crossOut(it) else it } }.getOrNull() ?: continue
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
        scanStartMs = System.currentTimeMillis()
        scanTime = java.text.DateFormat.getDateTimeInstance().format(now)
        clearEarly()
        scanDevice = "start: " + com.labelrescue.app.pipeline.DeviceState.snapshot(getApplication())
        _running.value = true
        ScanService.start(getApplication())
        val gen = ++scanGen
        job = viewModelScope.launch {
            _progress.value = Progress("Starting", 0, frames.size)
            // Developer Mode: after the answer, a background Training Pass on the same frames (set in finally).
            var train = false
            val out = try {
                withContext(Dispatchers.Default) {
                    readLabel(s, log, gen, fast = true, cancelled = { !isActive })
                }.also { if (gen == scanGen && s.ending.isEmpty()) s.ending = "finished" }
            } catch (e: CancelledException) {
                if (gen == scanGen && s.ending.isEmpty()) s.ending = "cancelled"
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == scanGen) s.ending = "ERROR: ${e.javaClass.simpleName}: ${e.message}"
                _status.value = "Something went wrong: ${e.message}"
                com.labelrescue.app.data.CrashLog.caught(getApplication(), e)
                null
            } catch (e: OutOfMemoryError) {
                // Huge photos on a small phone: a message instead of a crash.
                if (gen == scanGen) s.ending = "OUT OF MEMORY"
                _status.value = "Not enough memory for this scan. Close other apps and try again."
                com.labelrescue.app.data.CrashLog.caught(getApplication(), e)
                null
            } finally {
                // The live view ends with the answer (Developer Mode's Training Pass runs in the background, unseen).
                train = _devMode.value && gen == scanGen && s.ending == "finished"
                log.onLine = null; ticker.cancel(); cropJob.cancel()
                if (gen == scanGen) {
                    s.endMs = System.currentTimeMillis()
                    if (s.ending.isEmpty()) s.ending = "stopped before finishing (Back, cancel or a new scan)"
                    // "finished" is settled below (answer shown / no number); save the others now.
                    if (s.ending != "finished") saveScanHistory(s)
                }
                // A newer scan may already be running: leave its progress and state alone.
                if (gen == scanGen) { _progress.value = null; com.labelrescue.app.data.CrashLog.scanEnded() }
                // In finally: a job cancelled by a new scan that then had no frames must not leave running on
                // (every background Training Pass would wait for it). The service stops after the pass is queued.
                if (gen == scanGen) { _running.value = false; endEarly(); if (!train) stopServiceIfIdle() }
            }
            if (out == null) {
                if (gen == scanGen && s.ending == "finished") { s.ending = "ended with no result"; saveScanHistory(s) }
                stopServiceIfIdle()
                return@launch
            }
            val format = out.format
            if (format == null) {
                s.ending = "finished: no number found"
                _noResult.value = out; s.noResult = true; s.noOut = out
                writeReport(s)
                onResult()
                if (train) queueTraining(s, out) else stopServiceIfIdle()
                return@launch
            }
            val crops = withContext(Dispatchers.Default) {
                out.locations.mapNotNull { (pos, loc) ->
                    s.frames.getOrNull(loc.frame)?.let { f -> Images.zoomCrop(f, loc.box)?.let { pos to (if (loc.blank) Images.crossOut(it) else it) } }
                }.toMap()
            }
            s.out = out
            s.ending = "finished: answer shown"
            // Same label scanned again soon after = the person didn't trust the first answer.
            (s.lastRanked?.best?.tracking ?: out.fullDecode?.tracking)?.let { t ->
                val now = System.currentTimeMillis()
                synchronized(recentTops) {
                    recentTops.removeAll { now - it.second > 10 * 60_000 }
                    s.sameLabelAgain = recentTops.any { it.first == t }
                    recentTops += t to now
                }
            }
            com.labelrescue.app.data.ScanHistory.recordTime(getApplication(), (System.currentTimeMillis() - s.startMs) / 1000.0)
            saveScanHistory(s)
            s.device += "; end: " + com.labelrescue.app.pipeline.DeviceState.snapshot(getApplication())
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
            if (train) queueTraining(s, out) else { stopServiceIfIdle(); saveLearned(s, out) }
        }
    }

    /**
     * One reading of the burst. [fast] = the answer pass: User Mode's limits in every mode (owner, Dec 14:
     * Developer Mode solves as fast as User Mode). Not fast = Developer Mode's training pass afterwards: no
     * time limits, every frame, so all the training data is gathered; it never changes the answer shown.
     */
    private suspend fun readLabel(s: ScanState, log: DiagnosticLog, gen: Int, fast: Boolean, cancelled: () -> Boolean, pausedMs: () -> Long = { 0L }, retry: Boolean = false): RecoveryOutput =
        MlKitBarcode(trainingPass = if (fast) null else (s.id ?: "?"), off = !fast && retry).use { mb ->
            // Sideways Label Check (LR_NO_SIDEWAYS): a label photographed on its side is turned upright first, once per scan
            // (the Training Pass reuses the turned photos).
            if (fast && !s.uprightChecked) {
                s.uprightChecked = true
                val page = if (com.labelrescue.core.ocr.SidewaysCheck.ON) OnDeviceModels.paddlePage(getApplication()) else null
                if (page != null && s.frames.isNotEmpty()) {
                    val v = runCatching { com.labelrescue.core.ocr.SidewaysCheck.check(s.frames[0], page::detect, page.lineReader) }.getOrNull()
                    if (v == null) log.line("sideways check: failed, photos kept as taken")
                    else if (v.turns == 0) log.line("sideways check: ${v.note} (${v.ms} ms)")
                    else {
                        if (gen == scanGen) _progress.value = Progress("Turning the label upright", 0, s.frames.size)
                        val turned = com.labelrescue.core.ocr.SidewaysCheck.turn(s.frames, v.turns)
                        s.frames = turned
                        s.barcodeCrop = com.labelrescue.core.ocr.SidewaysCheck.turn(s.barcodeCrop, v.turns)
                        s.numberCrop = com.labelrescue.core.ocr.SidewaysCheck.turn(s.numberCrop, v.turns)
                        if (gen == scanGen) _frames.value = turned
                        log.line((if (v.turns == 2) "upside-down label: turned half a turn" else "sideways label: turned ${v.turns} quarter turn(s) clockwise") + " (${v.note}; ${v.ms} ms)")
                    }
                }
            }
            val frames = s.frames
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
                if (fast) log.line("phone ${s.device}")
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
                    p.pausedMs = pausedMs
                }.run(
                    frames,
                    RecoveryPipeline.Options(barcodeCrop = s.barcodeCrop, numberCrop = s.numberCrop, earlyStop = quick, learnFromIntact = learn, layout = layout,
                        upsToo = _devMode.value,
                        // User mode: done once the UPS number is solid, and an answer within about a minute.
                        // Developer mode keeps solving (training).
                        stopOnUps = fast, timeBudgetMs = if (fast) 60_000L else Long.MAX_VALUE, giveUpWhenEmpty = fast,
                        rescueBudgetMs = if (fast) 30_000L else 45_000L,
                        barcodeFrames = if (fast) 3 else Int.MAX_VALUE,
                        // The answer pass checks a sure number on USPS.com at once (automatic look-ups on).
                        onLeader = if (fast && com.labelrescue.app.TrackActivity.autoOn(app)) { l -> offerEarly(gen, l) } else null),
                    progress = { pr -> if (gen == scanGen) _progress.value = pr },
                    cancelled = cancelled,
                ).also { log.line("text model times (wait for a free copy vs run): ${OnDeviceModels.textModelTimes(modelsBefore)}") }
            }
        }

    // Background Training Passes keep running app-wide; the service stops once nothing runs.
    override fun onCleared() { keepStickerShot(null, ""); liveVms.remove(this); stopServiceIfIdle(); super.onCleared() }

    fun cancelRecovery() { if (_running.value && scanEnding.isEmpty()) scanEnding = "stopped by the person (Back or cancel)"; clearEarly(); job?.cancel(); _running.value = false; stopServiceIfIdle(); _progress.value = null; _status.value = null; com.labelrescue.app.data.CrashLog.scanEnded() }


    /**
     * Forgets the current scan entirely: stops it if it's still reading, and removes everything it
     * left behind (report entry and photo, full-resolution crops, any digit crops or barcode
     * example it saved, a number confirmed during it). Learned barcode positions are kept: they
     * only come from intact labels, where the barcode proved them.
     */
    fun discardScan(onDone: () -> Unit) {
        // Its background Training Pass (if any) stops at its next check and saves nothing more.
        val s = cur
        s.discarded = true
        cancelRecovery()
        val id = s.id; val start = s.startMs; val conf = s.confirmed; val bc = s.savedBarcode; val upsSaved = s.savedUps.toList(); val samples = s.stickerSampleIds.toList()
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    id?.let { report.remove(it); scanCrops.remove(it); TrainQueueDisk.delete(getApplication(), it) }
                    bc?.let { barcodeExamples.remove(it) }
                    samples.forEach { java.io.File(stickerSamples.dir, it).deleteRecursively() }
                    upsSaved.forEach { u -> crops.upsDir.listFiles { f -> f.name.startsWith(u + "_") }?.forEach { it.delete() } }
                    conf?.let { t ->
                        crops.removeTracking(t)
                        db.confirmed().allOnce().filter { it.tracking == t && it.confirmedAt >= start }.forEach { db.confirmed().delete(it.id) }
                    }
                }
            }
            // A fresh state (a newer scan, if one started meanwhile, keeps its own).
            if (cur === s) { cur = ScanState(); clearFrames(); photo.clear(); currentLog = null; _noResult.value = null }
            if (lastScan === s) lastScan = null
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
        if (_running.value) { showMessage("A scan is still running. Wait for it to finish first."); return false }
        keepStickerShot(null, "")
        clearStickerLive()
        // A fresh state: the last scan's own (and its background Training Pass, if any) is left as it is.
        cur = ScanState()
        photo.clear(); currentLog = null; _noResult.value = null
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

    /** The sticker's 1Z number confirmed on the live preview; [photo] = the sticker photo taken after it (kept with the sample; null = the camera gave none). */
    fun useLiveUpsSticker(c: com.labelrescue.core.ups.UpsLiveConfirm.Confirmed, photo: GrayImage? = null) {
        // The photo is read as well (owner, Dec 22: the preview may have read one package and the photo shows another):
        // a photo that reads a clearly different 1Z (more than 2 characters apart) wins, since the photo is what was aimed at.
        if (photo != null) { readSticker(live = c) { photo }; return }
        applyLiveUpsSticker(c, null, "")
    }

    private fun applyLiveUpsSticker(c: com.labelrescue.core.ups.UpsLiveConfirm.Confirmed, photo: GrayImage?, photoNote: String) {
        holdStickerShot(photo, c.tracking, "live preview, ${c.frames} frames${if (c.fused) " fused" else " agree"}${if (photo != null) ", photo taken ($photoNote)" else ", no photo"}")
        val n = com.labelrescue.core.ups.UpsNumber(c.tracking, "UPS sticker (live, ${c.frames} frames${if (c.fused) " fused" else " agree"})", false, c.confidence)
        _stickerUps.value = n
        currentLog?.line("UPS sticker live: ${n.tracking}, ${c.frames} frames, fused=${c.fused}" + (if (photo != null) "; photo: $photoNote" else "; no photo"))
        _message.value = "UPS sticker read: ${n.grouped} (${(n.confidence * 100).toInt()}% sure)." + (if (n.source.contains("filled in")) " Last character was hidden: filled in from the check digit, ups.com confirms." else "")
    }

    // ---- Developer Mode: every sticker read keeps a UPS sticker sample (owner, Dec 17) ----
    // The owner read ~18 stickers with the home screen's UPS Sticker button and the export held none: only
    // Settings > "Collect UPS stickers" kept samples. Now each sticker read here is held, and kept (StickerSamples,
    // sent with the next export) once its 1Z is confirmed (ups.com or the owner): the last preview frames, the photo
    // when one was taken, the reads, and UPS Character Crops cut with the confirmed number as truth. A read that is
    // never confirmed is kept without truth and without Character Crops.
    private class StickerShot(val frames: List<Pair<GrayImage, String>>, val log: String, val photo: GrayImage?, val read: String, val how: String)
    private val stickerLive = ArrayDeque<Pair<GrayImage, String>>()
    private val stickerLiveLog = StringBuilder()
    private var stickerShot: StickerShot? = null

    /** Each live text read in the sticker camera (Developer Mode): the last frames and a line per read. */
    fun onStickerLive(frame: GrayImage, lines: List<String>, exact: List<String>, raw: List<String>, leader: String?,
                      confirmed: com.labelrescue.core.ups.UpsLiveConfirm.Confirmed?, guide: String) {
        if (!_devMode.value) return
        val line = "exact=${exact.joinToString("/")} raw=${raw.joinToString("/")} leader=${leader ?: "-"}" +
            (confirmed?.let { " CONFIRMED ${it.tracking} frames=${it.frames} fused=${it.fused}" } ?: "") + " guide=[$guide] lines=" + lines.joinToString(" | ")
        synchronized(stickerLive) {
            if (stickerLiveLog.length > 200_000) stickerLiveLog.delete(0, stickerLiveLog.length - 100_000)   // the camera can stay open a long time now
            stickerLiveLog.append(line).append('\n')
            stickerLive.addLast(frame to line)
            while (stickerLive.size > com.labelrescue.app.StickerCollect.LIVE_KEEP) stickerLive.removeFirst()
        }
    }

    /** Opening the sticker camera: preview frames of an earlier visit that ended without a photo must not end up in this sticker's sample. */
    fun clearStickerLive() { synchronized(stickerLive) { stickerLive.clear(); stickerLiveLog.setLength(0) } }

    private fun holdStickerShot(photo: GrayImage?, read: String, how: String) {
        if (!_devMode.value) return
        synchronized(stickerLive) {
            stickerShot = StickerShot(stickerLive.toList(), stickerLiveLog.toString(), photo, read, how)
            stickerLive.clear(); stickerLiveLog.setLength(0)
        }
    }

    /** Keeps the held sticker read as a sample. [truth]: the confirmed 1Z (null = never confirmed). */
    private fun keepStickerShot(truth: String?, from: String) {
        val shot = synchronized(stickerLive) { stickerShot.also { stickerShot = null } } ?: return
        val app = getApplication<Application>()
        hubScope.launch(Dispatchers.Default) {
            runCatching {
                var crops: Pair<List<Pair<Int, FloatArray>>, String>? = null
                var reads = emptyList<Pair<Int, String>>()
                var input: GrayImage? = shot.photo
                run {
                    val t = com.labelrescue.app.pipeline.TextReader.single(app)
                    try {
                        if (truth != null)
                        // The photo first, then the preview frames from the newest back; each also upside down and sideways.
                        search@ for (img in listOfNotNull(shot.photo) + shot.frames.map { it.first }.reversed().take(3)) {
                            for (q in listOf(0, 2, 1, 3)) {
                                val d = com.labelrescue.core.ups.UpsSticker.readDetailed(t, if (q == 0) img else img.rotated90(q).first)
                                val cut = com.labelrescue.core.ups.UpsSticker.characterCrops(d, truth) ?: continue
                                crops = cut; input = d.image; reads = listOf(q to com.labelrescue.core.ups.StickerSampleReport.reads(d, q))
                                break@search
                            }
                        }
                        // Not confirmed, or no line matched the number: the reader's lines and boxes on the picture are kept all
                        // the same (Developer Mode audit, Dec 23: the samples most needed, unread or misread stickers, had none).
                        if (reads.isEmpty()) (shot.photo ?: shot.frames.lastOrNull()?.first)?.let { img ->
                            reads = listOf(0 to com.labelrescue.core.ups.StickerSampleReport.reads(com.labelrescue.core.ups.UpsSticker.readDetailed(t, img), 0))
                        }
                    } finally { (t as? AutoCloseable)?.close() }
                }
                val meta = listOf(
                    "truth" to (truth ?: ""), "typed" to (truth ?: shot.read),
                    "truth_how" to (if (truth == null) "not confirmed (not training truth)" else "confirmed in the app ($from) after a sticker read"),
                    "collected" to "automatically, from a UPS Sticker read (not the Collect UPS Stickers screen)",
                    "reader_answer" to shot.read, "reader_how" to shot.how,
                    "reader_right" to (truth?.let { (it == shot.read).toString() } ?: ""),
                    "live_reads" to shot.log.lines().count { it.isNotBlank() }.toString(),
                    "photo" to (shot.photo?.let { "${it.width}x${it.height} (grey, as read)" } ?: "none: read on the live preview"),
                    "character_crops" to (crops?.let { "${it.first.size}: ${it.second}" } ?: if (truth != null) "none (no line matched)" else "not cut (not confirmed)"),
                    "phone" to "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (Android ${android.os.Build.VERSION.RELEASE})",
                    "app" to com.labelrescue.app.BuildConfig.VERSION_NAME,
                )
                // photo.jpg = the photo as taken (grey: the colour JPEG is not kept in the scan flow); reader_input.jpg may be a turned copy.
                val jpeg = shot.photo?.let { p -> runCatching {
                    val bmp = com.labelrescue.app.pipeline.Images.toBitmap(p)
                    try { java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray() } finally { bmp.recycle() }
                }.getOrNull() }
                cur.stickerSampleIds += stickerSamples.save(com.labelrescue.app.data.StickerSamples.Sample(jpeg, 0, input, reads, shot.frames, shot.log, crops?.first.orEmpty(), truth ?: "", meta))
            }.onFailure { android.util.Log.w("LabelRescue", "sticker sample not kept", it); currentLog?.line("UPS sticker sample not kept (${it.javaClass.simpleName})") }
            refreshExportLines()
        }
    }

    private fun readSticker(live: com.labelrescue.core.ups.UpsLiveConfirm.Confirmed? = null, load: () -> GrayImage?) {
        viewModelScope.launch {
            _stickerBusy.value = true
            val r = withContext(Dispatchers.Default) {
                runCatching {
                    val img = load() ?: return@runCatching null
                    val t = com.labelrescue.app.pipeline.TextReader.single(getApplication())
                    // Held sideways the other way round, it arrives upside down: try that too.
                    // A sideways sticker the camera didn't turn upright: try the quarter turns last.
                    try {
                        val seen = ArrayList<String>()
                        val own = listOf(0, 2, 1, 3).firstNotNullOfOrNull { q ->
                            com.labelrescue.core.ups.UpsSticker.readDetailed(t, if (q == 0) img else img.rotated90(q).first).also { seen += com.labelrescue.core.ups.UpsSticker.rawReads(it) }.result
                        }
                        // Sticker And Label Merge: the sticker photo did not read surely -> what the label scan read of the
                        // printed 1Z is put together with it (only when both clearly show the same package).
                        val label = photo.state.value?.photo?.output ?: _noResult.value
                        val merged = if (own != null && own.number.confidence >= com.labelrescue.core.ups.UpsStickerMerge.SURE || label == null) null
                            else com.labelrescue.core.ups.UpsStickerMerge.merge(seen, label.upsRaw, label.ups.filter { !it.corrected }.map { it.tracking })
                        if (merged != null) {
                            currentLog?.line("sticker and label merge: sticker alone ${own?.number?.tracking ?: "nothing"}${own?.let { " ${(it.number.confidence * 100).toInt()}%" } ?: ""}; " +
                                "${merged.stickerReads} sticker reads + ${merged.labelReads} label reads, ${merged.apart} of ${merged.shared} shared clear characters apart -> " +
                                "${merged.number.tracking} ${(merged.number.confidence * 100).toInt()}% (${merged.number.source})")
                            com.labelrescue.core.ups.UpsSticker.Result(merged.number, own?.agreeing ?: 0, own?.reads ?: 0)
                        } else own
                    }
                    finally { (t as? AutoCloseable)?.close() }
                }.getOrNull()
            }
            _stickerBusy.value = false
            if (live != null) {
                val p = r?.number?.tracking
                val apart = if (p == null) -1 else if (p.length != live.tracking.length) 99 else p.indices.count { p[it] != live.tracking[it] }
                if (apart <= 2) {
                    applyLiveUpsSticker(live, runCatching { load() }.getOrNull(),
                        if (p == null) "photo not read" else if (apart == 0) "photo reads the same" else "photo reads $p, $apart character(s) apart: same sticker")
                    return@launch
                }
                currentLog?.line("UPS sticker: the live preview had ${live.tracking}, the photo reads $p ($apart characters apart): another sticker, the photo's number is used")
            }
            if (r == null) {
                // Developer Mode: the photo of a sticker that could not be read is the sample we most need (owner, Dec 19): kept at once, without truth.
                if (_devMode.value) { holdStickerShot(runCatching { load() }.getOrNull(), "", "photo, not read"); keepStickerShot(null, "") }
                _stickerAsked.value = false
                _message.value = "Couldn't read a UPS number on that photo. Take it closer, straight on, with the 1Z number sharp."
            } else {
                _stickerUps.value = r.number
                holdStickerShot(runCatching { load() }.getOrNull(), r.number.tracking, "photo, ${r.agreeing} of ${r.reads} reads agree")
                currentLog?.line("UPS sticker: ${r.number.tracking}, ${r.agreeing} of ${r.reads} reads agree, ${(r.number.confidence * 100).toInt()}%")
                _message.value = "UPS sticker read: ${r.number.grouped} (${(r.number.confidence * 100).toInt()}% sure)." + (if (r.number.source.contains("label scan")) " Put together with the label scan's read of the 1Z." else "") + (if (r.number.source.contains("filled in")) " Last character was hidden: filled in from the check digit, ups.com confirms." else "")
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
        /** Developer Mode: at most this many scans wait for (or run) a background Training Pass; each holds its photos. */
        const val TRAIN_QUEUE_MAX = 3

        // ---- Hub: Developer Mode's Training Pass queue, app-wide (owner, Dec 15) ----
        // Not in viewModelScope: closing the screen (swiping the app away) keeps queued passes running while the
        // scan service keeps the app alive; a pass lost anyway (Android killed the app) resumes from TrainQueueDisk.
        val hubScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val hubQueue = ArrayDeque<TrainItem>()
        var hubRunner: Job? = null
        val hubCount = MutableStateFlow(0)
        val hubTraining = MutableStateFlow(false)
        /** Saves waiting for a background Training Pass (confirm, website number): an export now would miss or delete them. */
        val savesPending = java.util.concurrent.atomic.AtomicInteger()
        /** Live screens: any one's answer pass pauses the Training Passes. */
        val liveVms: MutableSet<AppViewModel> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        fun anyAnswering() = liveVms.any { it._running.value }
        fun holdPass() = anyAnswering() || CameraHold.holds()
        @Volatile var startupChecked = false
        val PROCESS_START_MS = System.currentTimeMillis()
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

/** The camera screen is open (owner's freeze, Dec 22: the app was halted from outside while the live camera read frames and a
 *  Training Pass ran behind it): a Training Pass waits while it is, at most [MAX_MS] in one go, so a camera left open does
 *  not hold the training data back for good. */
object CameraHold {
    @Volatile var openSince = 0L
    const val MAX_MS = 120_000L
    fun holds(): Boolean { val t = openSince; return t > 0 && System.currentTimeMillis() - t < MAX_MS }
}

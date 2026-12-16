package com.labelrescue.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray

/**
 * USPS.com / ups.com inside the app (Dec 2026). Only top-level pages on usps.com / ups.com open here;
 * any other link goes to the normal browser. The app never clicks or types on the sites.
 *
 * - Guided (auto off): web_guide.js marks what to tap (UPS: the USPS number link; USPS: the real
 *   result's Copy) with a pulse and a bouncing arrow; a copied USPS number brings the user back, where
 *   the results screen offers it from the clipboard as before.
 * - Auto (on, experimental): the app reads the page itself. USPS: of the guesses searched, the ones
 *   with a real status; exactly one real result whose destination ZIP is one printed on the label is
 *   taken at once. Otherwise a popup lists the real ones (the app's probability among them, USPS
 *   status, ZIP match) for the user to check on a postal computer and pick. UPS: the USPS number UPS
 *   names for the package is taken. The number goes back to the results screen as the label's number.
 * - User mode keeps nothing: cookies and site data are cleared when the page closes.
 */
class TrackActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var status: TextView
    private var log = ""
    private var started = 0L
    private var subErrors = 0
    private var copyTappedAt = 0L
    private var leaving = false
    private var decided = false
    /** The USPS number UPS named; it is being checked on USPS (Bad Barcode if USPS doesn't know it). */
    private var fromUps: String? = null
    /** ups.com: which of the UPS guesses is open now (they are tried one by one, most likely first). */
    private var upsIdx = 0
    /** The UPS guess ups.com knows (a real package), once found. */
    private var upsReal: String? = null
    private var deadline = 0L
    private lateinit var cover: LinearLayout
    private lateinit var bar: android.widget.ProgressBar
    private lateinit var step: TextView

    /** Auto mode's progress screen: how far along and what the app is doing now. */
    private fun progress(p: Int, s: String) {
        bar.progress = maxOf(bar.progress, p); step.text = s
        if (dev) WebTestLog.add(this, "progress $p%: $s")
    }

    /** Auto mode can't finish on its own: show the page with the guide's marks. */
    private fun reveal(why: String) {
        cover.visibility = android.view.View.GONE
        status.visibility = android.view.View.VISIBLE
        say(why)
    }
    private val nums by lazy { intent.getStringArrayListExtra(EXTRA_NUMBERS).orEmpty() }
    private val probs by lazy { intent.getDoubleArrayExtra(EXTRA_PROBS) ?: DoubleArray(0) }
    private val zips by lazy { intent.getStringArrayListExtra(EXTRA_ZIPS).orEmpty().map { it.take(5) }.toSet() }
    private val real by lazy { intent.getStringExtra(EXTRA_REAL).orEmpty() }
    private val auto by lazy { intent.getBooleanExtra(EXTRA_AUTO, false) }
    private val dev by lazy { intent.getBooleanExtra(EXTRA_DEV, true) }
    /** Numbers the scan is sure of without the website (barcode read twice, Data Matrix, barcode + printed number). */
    private val sure by lazy { intent.getStringArrayListExtra(EXTRA_SURE).orEmpty().toSet() }
    /** A check while the scan runs: "none of these" goes back to the scan instead of showing the page. */
    private val midScan by lazy { intent.getBooleanExtra(EXTRA_MID_SCAN, false) }
    private val isUpsPage get() = web.url.orEmpty().contains("ups.com/")
    private val clipboard by lazy { getSystemService(android.content.ClipboardManager::class.java) }

    /** The page's Copy put a number on the clipboard: go back to the app (guided mode). */
    private val clipListener = android.content.ClipboardManager.OnPrimaryClipChangedListener {
        val text = runCatching { clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() }.getOrNull().orEmpty()
        val n = text.filter { it.isLetterOrDigit() }.uppercase()
        // Only a USPS number ends the visit (UPS's own copy icon puts the 1Z number there).
        val usps = isUsps(n)
        val verdict = when {
            n.isEmpty() -> "clipboard changed (couldn't read it)"
            real.isNotEmpty() && n == real -> "copied the REAL number $n (correct)"
            n in nums && real.isNotEmpty() -> "copied $n (not the real one: $real)"
            usps -> "copied USPS number $n"
            else -> "copied something else: ${text.take(40)}"
        }
        note(verdict + (if (copyTappedAt > 0) " · ${System.currentTimeMillis() - copyTappedAt} ms after the tap" else ""))
        if (usps && !leaving) {
            leaving = true
            android.widget.Toast.makeText(this, "Copied. Back to Label Rescue.", android.widget.Toast.LENGTH_SHORT).show()
            web.postDelayed({ finish() }, 700)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL) ?: return finish()
        status = TextView(this).apply {
            setBackgroundColor(Color.parseColor("#202020")); setTextColor(Color.WHITE)
            textSize = if (dev) 13f else 16f; setPadding(24, 16, 24, 16); gravity = Gravity.START
        }
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        // Only the guide's report lines come back (usps.com / ups.com pages; anything else opens outside).
        web.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface fun report(msg: String) { runOnUiThread { note(msg.take(400)) } }
            @android.webkit.JavascriptInterface fun chosen(n: String) { runOnUiThread {
                note(if (real.isEmpty()) "guide picked $n" else if (n == real) "guide picked the REAL number (correct)" else "guide picked $n, but the real one is $real (WRONG)") } }
            @android.webkit.JavascriptInterface fun copyTapped(n: String) { runOnUiThread { note("Copy tapped for $n"); copyTappedAt = System.currentTimeMillis()
                web.postDelayed({ if (!isFinishing) note("clipboard didn't change within 3 s of the tap") }, 3000) } }
            @android.webkit.JavascriptInterface fun stage(s: String) { runOnUiThread { if (auto && !decided)
                progress(55, if (isUpsPage) "Reading UPS's page for the USPS number…" else "Reading USPS's results for ${nums.size} number${if (nums.size == 1) "" else "s"}…") } }
            @android.webkit.JavascriptInterface fun results(json: String) { runOnUiThread { onUspsResults(json) } }
            @android.webkit.JavascriptInterface fun upsUsps(n: String) { runOnUiThread { onUpsUsps(n) } }
            @android.webkit.JavascriptInterface fun upsNone(why: String) { runOnUiThread { onUpsNone(why) } }
        }, "LRTest")
        clipboard.addPrimaryClipChangedListener(clipListener)
        if (dev) {
            WebTestLog.add(this, "---- ${if (auto) "auto" else "guided"} ${android.net.Uri.parse(url).host} · ${nums.size} number(s): ${nums.joinToString(" ")}" +
                (if (real.isNotEmpty()) " · real $real" else "") + (if (zips.isNotEmpty()) " · label ZIPs ${zips.joinToString(" ")}" else " · no label ZIP"))
            WebTestLog.add(this, "browser engine: " + (WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } ?: "unknown"))
            WebTestLog.add(this, "user agent: " + web.settings.userAgentString)
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, u: String, favicon: Bitmap?) {
                started = System.currentTimeMillis(); subErrors = 0
                if (dev) WebTestLog.add(this@TrackActivity, "page start: " + u.take(200))
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host.orEmpty()
                if (allowed(host)) return false
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                return true
            }

            override fun onPageFinished(view: WebView, u: String) {
                if (auto && !decided) progress(35, "Page loaded. Waiting for the results…")
                if (dev) {
                    note("loaded ${view.title.orEmpty().take(60)}")
                    val host = android.net.Uri.parse(u).host.orEmpty()
                    WebTestLog.add(this@TrackActivity, "page done in ${System.currentTimeMillis() - started} ms: title '${view.title.orEmpty().take(80)}', " +
                        "cookies for $host: ${CookieManager.getInstance().getCookie(u)?.split(';')?.size ?: 0}, failed sub-requests: $subErrors")
                    view.evaluateJavascript(TEXT_JS) { r -> WebTestLog.add(this@TrackActivity, "page text start: " + r.trim('"').take(300)) }
                }
                view.evaluateJavascript(CHECK_JS) { r ->
                    val v = r.trim('"'); if (dev) note("page check: $v")
                    // A hard block page (captcha, access denied): never read it as results.
                    if (v.startsWith("HARD BLOCK")) {
                        if (auto && !decided) {
                            decided = true
                            if (midScan) none("auto: block page mid-scan ($v); scan continues", "USPS's site didn't load normally. The scan goes on.")
                            else reveal("USPS's site didn't load normally. Here's the page; try again in a minute.")
                        } else say("The site didn't load normally. Try again in a minute.")
                        return@evaluateJavascript
                    }
                    if (!dev && v != "normal") say("The site didn't load normally. Try again in a minute.")
                    injectGuide(view, u)
                }
            }

            private fun injectGuide(view: WebView, u: String) {
                val guide = runCatching { assets.open("web_guide.js").bufferedReader().readText() }.getOrDefault("")
                // Step 2 of the UPS guide: the USPS page UPS linked to names its number in origTrackNum.
                val pageNums = android.net.Uri.parse(u).let { p ->
                    if (p.host.orEmpty().endsWith("usps.com")) (p.getQueryParameter("origTrackNum")?.filter(Char::isLetterOrDigit)?.takeIf { isUsps(it) }
                    ?.also { if (fromUps == null && intent.getStringExtra(EXTRA_URL).orEmpty().contains("ups.com")) fromUps = it } ?: fromUps)?.let { listOf(it) } else null } ?: nums
                val list = pageNums.joinToString(",") { "'" + it.filter(Char::isLetterOrDigit) + "'" }
                view.evaluateJavascript("window.LR_NUMS=[$list];window.LR_AUTO=$auto;\n$guide", null)
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) note("HTTP ${response.statusCode} ${response.reasonPhrase.orEmpty()}")
                else { subErrors++; if (dev && subErrors <= 8) WebTestLog.add(this@TrackActivity, "sub-request HTTP ${response.statusCode}: ${request.url.host}${request.url.path.orEmpty().take(60)}") }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) { note("error: ${error.description}"); offline() }
            }

            override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
                handler.cancel(); note("certificate error: ${error.primaryError}"); offline()
            }
        }
        // Auto mode: the page loads under a black cover with a progress bar and what the app is doing.
        bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = 5 }
        step = TextView(this).apply { setTextColor(Color.WHITE); textSize = 20f; gravity = Gravity.CENTER; setPadding(0, 32, 0, 0) }
        // Big site-coloured animation (owner, Dec 14): USPS blue, UPS brown and gold.
        val ups = url.contains("ups.com")
        cover = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(if (ups) Color.parseColor("#2A160F") else Color.parseColor("#0B1A45")); setPadding(64, 0, 64, 0)
            isClickable = true
            addView(TextView(this@TrackActivity).apply { text = "Label Rescue"; setTextColor(Color.parseColor("#9E9E9E")); textSize = 16f; gravity = Gravity.CENTER; setPadding(0, 0, 0, 24) })
            addView(TextView(this@TrackActivity).apply {
                text = if (ups) "Checking UPS.com" else "Checking USPS.com"; textSize = 30f; gravity = Gravity.CENTER
                setTextColor(if (ups) Color.parseColor("#FFB71B") else Color.WHITE); setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            val d = resources.displayMetrics.density
            addView(SiteRings(this@TrackActivity, if (ups) Color.parseColor("#FFB71B") else Color.parseColor("#38C8FF")),
                LinearLayout.LayoutParams((220 * d).toInt(), (220 * d).toInt()))
            addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(step)
            visibility = if (auto) android.view.View.VISIBLE else android.view.View.GONE
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(android.widget.FrameLayout(this@TrackActivity).apply {
                addView(web, android.widget.FrameLayout.LayoutParams(-1, -1))
                addView(cover, android.widget.FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        })
        if (auto && !dev) status.visibility = android.view.View.GONE
        if (auto) {
            progress(10, "Opening ${if (url.contains("ups.com")) "UPS" else "USPS"} tracking…")
            armTimeout()
        }
        val site = if (android.net.Uri.parse(url).host.orEmpty().endsWith("ups.com")) "UPS" else "USPS"
        if (!auto || dev) say(if (dev) "opening ${android.net.Uri.parse(url).host}" else "Opening $site…")
        web.loadUrl(url)
        if (!auto) web.postDelayed({ if (!leaving) say("Tap what's marked. Copying the USPS number brings you back.") }, 2500)
    }

    /** The page couldn't load (no internet, certificate problem): don't wait 45 s on an error page. */
    private fun offline() {
        if (!auto || decided || leaving) return
        decided = true
        if (midScan) none("auto: page didn't load mid-scan; scan continues", "No internet. The scan goes on.")
        else none("auto: page didn't load", "Couldn't reach the site. Check the internet and try again.")
    }

    /** A result card from the page: the number, whether USPS shows a real status, and its text; unsure when the guide couldn't tell. */
    private class Found(val n: String, val real: Boolean, val text: String, val unsure: Boolean = false) {
        val zips: Set<String> = Regex("(?<![0-9])([0-9]{5})(?:-[0-9]{4})?(?![0-9])").findAll(text).map { it.groupValues[1] }.toSet()
        /** USPS's latest status, without the card's buttons. */
        val status: String get() = text.substringAfter("Informed Delivery", text).trim().replace(Regex("\\s+"), " ").take(110)
        /** A few words: USPS's status headline and the place, e.g. "Delivered · CRANDALL, GA 30711". */
        val shortStatus: String get() {
            val t = status
            val head = STATUS_WORDS.mapNotNull { w -> t.indexOf(w, ignoreCase = true).takeIf { it >= 0 }?.let { it to w } }.minByOrNull { it.first }?.second
            val place = Regex("([A-Z][A-Z .'-]{1,28}), ([A-Z]{2})(?: ([0-9]{5}))?").find(t)?.let { m ->
                listOf(m.groupValues[1].trim(), m.groupValues[2]).joinToString(", ") + m.groupValues[3].let { if (it.isEmpty()) "" else " $it" } }
            return listOfNotNull(head, place).joinToString(" · ").ifEmpty { t.take(60) + if (t.length > 60) "…" else "" }
        }
    }

    /** Never stuck: if nothing is decided in 45 s (from the last page change), show the page with the guide. */
    private fun armTimeout() {
        deadline = System.currentTimeMillis() + 45_000
        web.postDelayed({ if (!decided && !leaving && System.currentTimeMillis() >= deadline - 50) {
            // Mid-scan: never put a page in front of the running scan; it goes on.
            if (midScan) { decided = true; none("auto: no answer in 45 s mid-scan; scan continues", "USPS is slow. The scan goes on.") }
            else reveal("This is taking too long. Here's the page: tap what's marked.") } }, 45_000)
    }

    private fun onUspsResults(json: String) {
        if (decided || leaving) return
        val found = runCatching { JSONArray(json) }.getOrNull()?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { Found(it.getString("n"), it.getBoolean("real"), it.getString("txt"), it.optBoolean("unsure")) }
        }.orEmpty()
        // UPS named this USPS number and USPS doesn't know it: keep it anyway, flagged Bad Barcode (owner, Dec 11).
        fromUps?.let { u ->
            val mine = found.filter { it.n == u }
            // What USPS's card said goes into the app events (every export), so a wrong verdict can be traced.
            fun cardNote(v: String) = com.labelrescue.app.data.CrashLog.note("USPS card for UPS's number $u ($v): " + mine.joinToString(" | ") { it.text.take(300) })
            // An unclear card (a status next to a "not found" word, or no status the guide knows) is NOT "USPS doesn't know it":
            // UPS named the number, so it is taken without the Bad Barcode flag (Dec 16: a delivered package was flagged).
            if (mine.isNotEmpty() && mine.none { it.real } && mine.any { it.unsure } && auto) {
                decided = true
                cardNote("unclear")
                note("auto: USPS's card for UPS's number $u is unclear; taken on UPS's word, no Bad Barcode")
                finishWith(u, "UPS says USPS delivers it under this number. USPS's page was unclear.")
                return
            }
            if (mine.isNotEmpty() && mine.none { it.real || it.unsure }) {
                decided = true
                cardNote("not known")
                note("UPS's USPS number $u is not valid on USPS: Bad Barcode")
                if (auto) progress(95, "USPS doesn't know ${com.labelrescue.core.usps.TrackingFormat.grouped(u)}. Bad Barcode.")
                finishWith(u, "UPS gave this number; USPS doesn't know it. Bad Barcode.", bad = true)
                return
            }
            if (mine.any { it.real && !it.unsure } && auto) {
                decided = true
                note("auto: USPS confirms UPS's number $u")
                // Same 05641 check as any look-up: a package shown going elsewhere is asked about, not taken.
                val d = com.labelrescue.core.usps.AutoTake.decide(sure + u, zips,
                    mine.map { com.labelrescue.core.usps.AutoTake.Result(it.n, it.real, it.zips) }, midScan)
                when (d) {
                    is com.labelrescue.core.usps.AutoTake.Decision.Take -> finishWith(u, "UPS says USPS delivers it under this number; USPS confirms it.")
                    is com.labelrescue.core.usps.AutoTake.Decision.Ask -> choose(mine.take(1), d.why)
                    else -> if (midScan) none("auto: UPS's USPS number not safe to take mid-scan; scan continues", "Not sure enough yet. The scan goes on.")
                        else choose(mine.take(1), "")
                }
                return
            }
        }
        if (!auto) return
        val realOnes = found.filter { it.real }
        decided = true
        // The guide couldn't tell for some card (no known status, no "not found"): never guess.
        if (found.any { it.unsure }) {
            if (midScan) none("auto: unsure result(s) ${found.filter { it.unsure }.joinToString { it.n }} mid-scan; scan continues", "Couldn't read USPS's answer. The scan goes on.")
            else reveal("Couldn't read USPS's answer for every number. Here's the page: tap Copy on the right one.")
            return
        }
        progress(85, "USPS knows ${realOnes.size} of the ${found.size} number${if (found.size == 1) "" else "s"}.")
        fun take(n: String, why: String) {
            val f = found.first { it.n == n }
            note("auto: took $n ($why); ZIPs on its result ${f.zips.joinToString().ifEmpty { "none" }}, label ${zips.joinToString().ifEmpty { "none" }}")
            if (real.isNotEmpty()) note(if (n == real) "auto picked the REAL number (correct)" else "auto picked $n, real is $real (WRONG)")
            finishWith(n, why)
        }
        // The picker is a last resort (owner, Dec 12): only several real packages with no tie-breaker (AutoTake).
        val d = com.labelrescue.core.usps.AutoTake.decide(sure, zips,
            found.map { com.labelrescue.core.usps.AutoTake.Result(it.n, it.real, it.zips) }, midScan,
            found.associate { it.n to probOf(it.n) })
        when (d) {
            is com.labelrescue.core.usps.AutoTake.Decision.Take -> take(d.n, d.why)
            is com.labelrescue.core.usps.AutoTake.Decision.Unreadable ->
                if (midScan) none("auto: couldn't read USPS's results mid-scan; scan continues", "Couldn't read USPS's results. The scan goes on.")
                else reveal("Couldn't read USPS's results. Here's the page: tap Copy on the right one.")
            is com.labelrescue.core.usps.AutoTake.Decision.None ->
                if (realOnes.isEmpty()) none("auto: none of ${found.size} is real", "None of the ${found.size} guesses is a real package on USPS.")
                else none("auto: mid-scan, not safe to take (${realOnes.size} real; ZIPs ${found.filter { it.real }.joinToString { it.zips.joinToString("/").ifEmpty { "none" } }}); scan continues",
                    "USPS knows it, but not sure enough yet. The scan goes on.")
            is com.labelrescue.core.usps.AutoTake.Decision.Ask -> choose(found.filter { it.n in d.options }, d.why)
        }
    }

    private fun none(log: String, shown: String) {
        note(log)
        progress(100, shown)
        setResult(RESULT_NONE, Intent().apply { upsReal?.let { putExtra(RESULT_UPS, it) } })
        web.postDelayed({ finish() }, if (midScan) 800 else 3000)
    }

    /** Several real results (or one that can't be checked): the user checks on a postal computer and picks. */
    private fun choose(found: List<Found>, why: String) {
        note("auto: ${found.size} real result(s); asking. $why")
        // Easy to scan (owner, Dec 14): most likely first; the digits that tell them apart in bold colour;
        // the chance and the ZIP mark on line 2; USPS's status cut to a few words on line 3.
        val options = found.sortedByDescending { probOf(it.n) }
        val total = options.sumOf { probOf(it.n) }.takeIf { it > 0 }
        val len = options.minOf { it.n.length }
        val differs = (0 until len).filter { k -> options.map { it.n[k] }.distinct().size > 1 }.toSet()
        val accent = android.graphics.Color.rgb(0x1E, 0x6F, 0xD9)
        val items = options.map { f ->
            val sb = android.text.SpannableStringBuilder()
            var d = 0
            for (ch in com.labelrescue.core.usps.TrackingFormat.grouped(f.n)) {
                val start = sb.length
                sb.append(ch)
                if (ch.isDigit()) {
                    if (d in differs) {
                        sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, sb.length, 0)
                        sb.setSpan(android.text.style.ForegroundColorSpan(accent), start, sb.length, 0)
                        sb.setSpan(android.text.style.RelativeSizeSpan(1.25f), start, sb.length, 0)
                    }
                    d++
                }
            }
            sb.setSpan(android.text.style.TypefaceSpan("monospace"), 0, sb.length, 0)
            val marks = listOfNotNull(
                total?.let { "${Math.round(probOf(f.n) / it * 100)}% likely" },
                when {
                    HOME_ZIP_MARK in f.zips -> "✓ goes to $HOME_ZIP_MARK"
                    zips.isNotEmpty() && f.zips.any { it in zips } -> "✓ ZIP on label"
                    else -> null
                },
            )
            if (marks.isNotEmpty()) {
                val start = sb.length + 1
                sb.append("\n").append(marks.joinToString("   "))
                sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, sb.length, 0)
            }
            sb.append("\n").append(f.shortStatus)
            sb.append("\n")
            sb
        }.toTypedArray<CharSequence>()
        AlertDialog.Builder(this)
            .setTitle("Which package is this?")
            .setItems(items) { _, i -> finishWith(options[i].n, "You picked it from USPS's results.") }
            .setNegativeButton(if (midScan) "None of these: keep scanning" else "None of these: show the page") { d, _ ->
                d.dismiss()
                if (midScan) none("auto: the person said none of ${options.size} is this package; scan continues", "Not this one. The scan goes on.")
                else reveal("Look at the page; tap Copy on the right one.")
            }
            .setCancelable(false)
            .show()
        if (why.isNotEmpty()) android.widget.Toast.makeText(this, why + " Not sure? Check it on a postal computer.", android.widget.Toast.LENGTH_LONG).show()
    }

    private fun probOf(n: String): Double = nums.indexOf(n).takeIf { it >= 0 }?.let { probs.getOrNull(it) } ?: 0.0

    /**
     * ups.com shows no USPS number for the open guess: "real" (UPS shows the package), "invalid" (UPS doesn't
     * know it) or "none" (nothing clear). An unknown guess moves on to the next UPS guess, like USPS's list.
     */
    private fun onUpsNone(why: String) {
        if (!auto || decided || fromUps != null) return
        val cur = nums.getOrNull(upsIdx).orEmpty()
        if (why == "real") upsReal = cur
        if (why != "real" && upsIdx + 1 < nums.size) {
            upsIdx++
            note("auto: UPS guess $cur: $why; trying ${nums[upsIdx]} (${upsIdx + 1} of ${nums.size})")
            progress(40, "UPS doesn't know guess ${upsIdx}. Trying guess ${upsIdx + 1} of ${nums.size}…")
            armTimeout()
            web.loadUrl(upsUrl(nums[upsIdx]))
            return
        }
        decided = true; note("auto: UPS gave no USPS number for $cur ($why)")
        progress(100, when (why) {
            "real" -> "UPS knows ${groupedUps(cur)}. It names no USPS number."
            "invalid" -> if (nums.size > 1) "UPS doesn't know any of the ${nums.size} guesses." else "UPS doesn't know this number."
            else -> "UPS shows no USPS number for this package."
        })
        setResult(RESULT_NONE, Intent().apply { upsReal?.let { putExtra(RESULT_UPS, it) } }); web.postDelayed({ finish() }, 3000)
    }

    private fun groupedUps(n: String) = if (n.length == 18) com.labelrescue.core.ups.UpsNumber(n, "").grouped else n

    /** ups.com named the package's USPS number (it was handed to USPS). */
    private fun onUpsUsps(n: String) {
        if (!auto || decided || fromUps != null || !isUsps(n)) return
        fromUps = n
        upsReal = nums.getOrNull(upsIdx)
        note("auto: UPS hands this package to USPS as $n; checking it on USPS")
        progress(60, "UPS hands it to USPS as ${com.labelrescue.core.usps.TrackingFormat.grouped(n)}. Checking it on USPS…")
        armTimeout()
        web.loadUrl("https://tools.usps.com/go/TrackConfirmAction?tLabels=$n")
    }

    private fun finishWith(n: String, why: String, bad: Boolean = false) {
        if (leaving) return
        leaving = true
        setResult(RESULT_OK, Intent().putExtra(RESULT_NUMBER, n).putExtra(RESULT_WHY, why).putExtra(RESULT_BAD_BARCODE, bad)
            .apply { upsReal?.let { putExtra(RESULT_UPS, it) } })
        if (auto) progress(100, "Found ${com.labelrescue.core.usps.TrackingFormat.grouped(n)}. Back to the label…")
        android.widget.Toast.makeText(this, "Found ${com.labelrescue.core.usps.TrackingFormat.grouped(n)}", android.widget.Toast.LENGTH_SHORT).show()
        web.postDelayed({ finish() }, 600)
    }

    /** Diagnostics: shown and logged in developer mode only. */
    private fun note(s: String) {
        if (!dev) return
        log = (log + "\n" + s).trim().lines().takeLast(6).joinToString("\n")
        status.text = log
        WebTestLog.add(this, s)
    }

    /** A message for the user, in both modes. */
    private fun say(s: String) {
        if (dev) { note(s); return }
        status.text = s
    }

    @Deprecated("Activity back")
    override fun onBackPressed() {
        // Back during a mid-scan check: stop checking for this scan (no next check pops up).
        if (midScan && !leaving) { leaving = true; setResult(RESULT_STOP_EARLY); finish(); return }
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        clipboard.removePrimaryClipChangedListener(clipListener)
        if (::web.isInitialized) web.destroy()
        if (!dev) {
            // User mode keeps nothing from the visit.
            CookieManager.getInstance().removeAllCookies(null)
            WebStorage.getInstance().deleteAllData()
            runCatching { java.io.File(cacheDir, "WebView").deleteRecursively() }
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_NUMBERS = "numbers"
        private const val EXTRA_PROBS = "probs"
        private const val EXTRA_ZIPS = "zips"
        private const val EXTRA_REAL = "real"
        private const val EXTRA_AUTO = "auto"
        private const val EXTRA_DEV = "dev"
        private const val EXTRA_SURE = "sure"
        private const val EXTRA_MID_SCAN = "midScan"
        const val RESULT_NUMBER = "number"
        const val RESULT_WHY = "why"
        /** The UPS 1Z guess ups.com knows (shows the package), when a UPS check found one. */
        const val RESULT_UPS = "ups"
        /** ups.com's tracking page for one 1Z number. */
        fun upsUrl(n: String) = "https://www.ups.com/track?loc=en_US&tracknum=$n"
        /** True when UPS named this USPS number but USPS doesn't know it: the print screen shows Bad Barcode. */
        const val RESULT_BAD_BARCODE = "badBarcode"
        /** Auto mode found nothing usable (USPS: no guess is real; UPS: no USPS number). */
        const val RESULT_NONE = RESULT_FIRST_USER
        /** Back pressed during a mid-scan check: no more mid-scan checks for this scan. */
        const val RESULT_STOP_EARLY = RESULT_FIRST_USER + 1

        fun allowed(host: String): Boolean =
            listOf("usps.com", "ups.com").any { host == it || host.endsWith(".$it") }

        fun isUsps(n: String) = Regex("9[2-5]\\d{18,32}|[A-Z]{2}\\d{9}[A-Z]{2}|\\d{20,34}").matches(n)

        /** The auto-mode setting (developer settings toggle; on by default). */
        fun autoOn(ctx: Context) = ctx.getSharedPreferences("track", Context.MODE_PRIVATE).getBoolean("auto", true)
        fun setAuto(ctx: Context, on: Boolean) = ctx.getSharedPreferences("track", Context.MODE_PRIVATE).edit().putBoolean("auto", on).apply()

        fun intent(
            ctx: Context, url: String, numbers: List<String>, probs: List<Double> = emptyList(), zips: List<String> = emptyList(),
            auto: Boolean = autoOn(ctx), dev: Boolean = true, real: String = "",
            sure: List<String> = emptyList(), midScan: Boolean = false,
        ): Intent = Intent(ctx, TrackActivity::class.java).putExtra(EXTRA_URL, url)
            .putStringArrayListExtra(EXTRA_SURE, ArrayList(sure)).putExtra(EXTRA_MID_SCAN, midScan)
            .putStringArrayListExtra(EXTRA_NUMBERS, ArrayList(numbers)).putExtra(EXTRA_PROBS, probs.toDoubleArray())
            .putStringArrayListExtra(EXTRA_ZIPS, ArrayList(zips)).putExtra(EXTRA_AUTO, auto).putExtra(EXTRA_DEV, dev).putExtra(EXTRA_REAL, real)

        /** Developer test: opens [url] (which searches [numbers]); [real] is the one real package when known. */
        fun open(ctx: Context, url: String, numbers: List<String>, real: String = "") {
            ctx.startActivity(intent(ctx, url, numbers, real = real))
        }

        /**
         * Like the app's own guesses on a damaged label: [count] - 1 numbers that differ from [real] in one
         * or two digits (never the first two) with the check digit recomputed, plus [real], shuffled.
         */
        fun guesses(real: String, count: Int = 10, rnd: kotlin.random.Random = kotlin.random.Random.Default): List<String> {
            val out = linkedSetOf(real)
            val digits = real.all { it.isDigit() } && real.length >= 20
            var tries = 0
            while (out.size < count && tries++ < 500) {
                val c = real.toCharArray()
                val last = if (digits) c.size - 1 else c.size
                repeat(1 + rnd.nextInt(2)) {
                    val i = 2 + rnd.nextInt(last - 2)
                    if (c[i].isDigit()) c[i] = ('0' + (c[i] - '0' + 1 + rnd.nextInt(9)) % 10)
                }
                if (digits) c[c.size - 1] = '0' + com.labelrescue.core.usps.CheckDigits.mod10(String(c, 0, c.size - 1))
                out += String(c)
            }
            return out.shuffled(rnd)
        }

        /** Reports a block page by its usual wording; "normal" otherwise. */
        private const val CHECK_JS = """(function(){var t=(document.title+' '+(document.body?document.body.innerText:'')).toLowerCase();
var hard=['access denied','captcha','pardon our interruption','are you a robot','request unsuccessful',"don't have permission",'403 forbidden'];
var signs=['unusual activity','not supported','reference #'];
var h=hard.filter(function(s){return t.indexOf(s)>=0;});if(h.length)return 'HARD BLOCK: '+h.join(', ');
var hit=signs.filter(function(s){return t.indexOf(s)>=0;});return hit.length?'BLOCK SIGNS: '+hit.join(', '):'normal';})()"""

        private const val TEXT_JS = "(document.body?document.body.innerText:'').replace(/\\s+/g,' ').slice(0,300)"

    }
}

/** The in-app browser test's diagnostic log (developer mode only): a file kept to its last 400 lines. */
object WebTestLog {
    private fun file(ctx: Context) = java.io.File(ctx.filesDir, "web_test_log.txt")
    private val stamp get() = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())

    @Synchronized fun add(ctx: Context, line: String) {
        runCatching {
            val f = file(ctx)
            val lines = (if (f.exists()) f.readLines() else emptyList()) + "$stamp $line"
            f.writeText(lines.takeLast(400).joinToString("\n") + "\n")
        }
    }

    fun text(ctx: Context): String = runCatching { file(ctx).readText() }.getOrDefault("")
    fun clear(ctx: Context) { file(ctx).delete() }
}

/** The website check's waiting animation: rings going out from a pulsing dot, with a turning arc. */
private class SiteRings(ctx: Context, private val col: Int) : android.view.View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE }
    private val t0 = System.currentTimeMillis()
    override fun onDraw(c: android.graphics.Canvas) {
        val t = System.currentTimeMillis() - t0
        val cx = width / 2f; val cy = height / 2f; val r = minOf(width, height) / 2f * 0.95f
        val d = resources.displayMetrics.density
        p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 3 * d; p.color = col
        for (i in 0 until 3) {
            val q = ((t / 1600f) + i / 3f) % 1f
            p.alpha = ((1 - q) * 230).toInt(); c.drawCircle(cx, cy, 10 * d + q * (r - 10 * d), p)
        }
        p.alpha = 255; p.strokeWidth = 5 * d
        val a = r * 0.55f
        c.drawArc(cx - a, cy - a, cx + a, cy + a, (t % 1200) / 1200f * 360f, 80f, false, p)
        p.style = android.graphics.Paint.Style.FILL
        c.drawCircle(cx, cy, (8 + 3 * kotlin.math.sin(t / 250.0).toFloat()) * d, p)
        postInvalidateOnAnimation()
    }
}

/** The picker's home-ZIP mark: every label goes to this ZIP. */
private const val HOME_ZIP_MARK = com.labelrescue.core.usps.AutoTake.HOME_ZIP
/** USPS status headlines, shortest useful wording (the earliest one in the card's text wins). */
private val STATUS_WORDS = listOf("Delivered", "Out for Delivery", "Available for Pickup", "Arrived at Post Office", "Arrived at", "Departed",
    "In Transit", "Moving Through Network", "Accepted", "USPS in possession", "Label Created", "Pre-Shipment", "Alert", "Delivery Attempt")

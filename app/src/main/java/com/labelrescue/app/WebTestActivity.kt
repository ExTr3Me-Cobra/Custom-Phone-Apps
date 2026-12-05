package com.labelrescue.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Developer-mode test (Dec 2026): does usps.com / ups.com load inside the app (a WebView) without a
 * captcha or "access denied", and can the app draw a guide (a highlight) on the page? Only top-level
 * pages on usps.com / ups.com are opened here; any other link goes to the normal browser. The bar at
 * the bottom shows what happened so the owner can report it. Nothing is clicked or typed for the user.
 */
class WebTestActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var status: TextView
    private var log = ""
    private var started = 0L
    private var subErrors = 0
    private var chosen = ""
    private var copyTappedAt = 0L
    private var leaving = false
    private val nums by lazy { intent.getStringArrayListExtra(EXTRA_NUMBERS).orEmpty() }
    private val real by lazy { intent.getStringExtra(EXTRA_REAL).orEmpty() }
    private val clipboard by lazy { getSystemService(android.content.ClipboardManager::class.java) }

    /** The page's Copy put a number on the clipboard: log it and go back to the app. */
    private val clipListener = android.content.ClipboardManager.OnPrimaryClipChangedListener {
        val text = runCatching { clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() }.getOrNull().orEmpty()
        val n = text.filter { it.isLetterOrDigit() }.uppercase()
        // Only a USPS number ends the visit (UPS's own copy icon puts the 1Z number there).
        val usps = Regex("9[2-5]\\d{18,32}|[A-Z]{2}\\d{9}[A-Z]{2}|\\d{20,34}").matches(n)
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
            textSize = 13f; setPadding(24, 16, 24, 16); gravity = Gravity.START
        }
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        // Only the test's own report line comes back (usps.com / ups.com pages; anything else opens outside).
        web.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface fun report(msg: String) { runOnUiThread { note(msg.take(400)) } }
            @android.webkit.JavascriptInterface fun chosen(n: String) { runOnUiThread { chosen = n
                note(if (real.isEmpty()) "guide picked $n" else if (n == real) "guide picked the REAL number (correct)" else "guide picked $n, but the real one is $real (WRONG)") } }
            @android.webkit.JavascriptInterface fun copyTapped(n: String) { runOnUiThread { note("Copy tapped for $n"); copyTappedAt = System.currentTimeMillis()
                web.postDelayed({ if (!isFinishing) { note("clipboard didn't change within 3 s of the tap"); } }, 3000) } }
        }, "LRTest")
        clipboard.addPrimaryClipChangedListener(clipListener)
        WebTestLog.add(this, "---- test ${android.net.Uri.parse(url).host} · ${nums.size} number(s): ${nums.joinToString(" ")}" + (if (real.isNotEmpty()) " · real $real" else ""))
        WebTestLog.add(this, "browser engine: " + (WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } ?: "unknown"))
        WebTestLog.add(this, "user agent: " + web.settings.userAgentString)
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, u: String, favicon: Bitmap?) {
                started = System.currentTimeMillis(); subErrors = 0
                WebTestLog.add(this@WebTestActivity, "page start: " + u.take(200))
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host.orEmpty()
                if (allowed(host)) return false
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                return true
            }

            override fun onPageFinished(view: WebView, u: String) {
                note("loaded ${view.title.orEmpty().take(60)}")
                val host = android.net.Uri.parse(u).host.orEmpty()
                WebTestLog.add(this@WebTestActivity, "page done in ${System.currentTimeMillis() - started} ms: title '${view.title.orEmpty().take(80)}', " +
                    "cookies for $host: ${CookieManager.getInstance().getCookie(u)?.split(';')?.size ?: 0}, failed sub-requests: $subErrors")
                view.evaluateJavascript(CHECK_JS) { r -> note("page check: " + r.trim('"')) }
                view.evaluateJavascript(TEXT_JS) { r -> WebTestLog.add(this@WebTestActivity, "page text start: " + r.trim('"').take(300)) }
                val guide = runCatching { assets.open("web_guide.js").bufferedReader().readText() }.getOrDefault("")
                // Step 2 of the UPS guide: the USPS page UPS linked to names its number in origTrackNum.
                val pageNums = android.net.Uri.parse(u).let { p ->
                    if (p.host.orEmpty().endsWith("usps.com")) p.getQueryParameter("origTrackNum")?.let { listOf(it) } else null } ?: nums
                val list = pageNums.joinToString(",") { "'" + it.filter(Char::isLetterOrDigit) + "'" }
                view.evaluateJavascript("window.LR_NUMS=[$list];\n$guide", null)
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) note("HTTP ${response.statusCode} ${response.reasonPhrase.orEmpty()}")
                else { subErrors++; if (subErrors <= 8) WebTestLog.add(this@WebTestActivity, "sub-request HTTP ${response.statusCode}: ${request.url.host}${request.url.path.orEmpty().take(60)}") }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) note("error: ${error.description}")
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        })
        note("opening ${android.net.Uri.parse(url).host}")
        web.loadUrl(url)
    }

    private fun note(s: String) {
        log = (log + "\n" + s).trim().lines().takeLast(6).joinToString("\n")
        status.text = log
        WebTestLog.add(this, s)
    }

    @Deprecated("Activity back")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        clipboard.removePrimaryClipChangedListener(clipListener)
        web.destroy()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_NUMBERS = "numbers"
        private const val EXTRA_REAL = "real"

        fun allowed(host: String): Boolean =
            listOf("usps.com", "ups.com").any { host == it || host.endsWith(".$it") }

        /** Opens [url] (which searches [numbers]); [real] is the one real package when the test knows it. */
        fun open(ctx: Context, url: String, numbers: List<String>, real: String = "") {
            ctx.startActivity(Intent(ctx, WebTestActivity::class.java).putExtra(EXTRA_URL, url)
                .putStringArrayListExtra(EXTRA_NUMBERS, ArrayList(numbers)).putExtra(EXTRA_REAL, real))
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
var signs=['access denied','captcha','pardon our interruption','unusual activity','are you a robot','request unsuccessful','not supported','reference #'];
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

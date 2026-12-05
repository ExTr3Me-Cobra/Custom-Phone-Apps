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
        WebTestLog.add(this, "---- test ${android.net.Uri.parse(url).host} · number ${intent.getStringExtra(EXTRA_NUMBER).orEmpty()}")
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
                view.evaluateJavascript(HIGHLIGHT_JS.replace("__NUM__", intent.getStringExtra(EXTRA_NUMBER).orEmpty())) { r ->
                    note("highlight: " + r.trim('"'))
                }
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
        log = (log + "\n" + s).trim().lines().takeLast(5).joinToString("\n")
        status.text = log
        WebTestLog.add(this, s)
    }

    @Deprecated("Activity back")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_NUMBER = "number"

        fun allowed(host: String): Boolean =
            listOf("usps.com", "ups.com").any { host == it || host.endsWith(".$it") }

        fun open(ctx: Context, url: String, number: String) {
            ctx.startActivity(Intent(ctx, WebTestActivity::class.java).putExtra(EXTRA_URL, url).putExtra(EXTRA_NUMBER, number))
        }

        /** Reports a block page by its usual wording; "normal" otherwise. */
        private const val CHECK_JS = """(function(){var t=(document.title+' '+(document.body?document.body.innerText:'')).toLowerCase();
var signs=['access denied','captcha','pardon our interruption','unusual activity','are you a robot','request unsuccessful','not supported','reference #'];
var hit=signs.filter(function(s){return t.indexOf(s)>=0;});return hit.length?'BLOCK SIGNS: '+hit.join(', '):'normal';})()"""

        private const val TEXT_JS = "(document.body?document.body.innerText:'').replace(/\\s+/g,' ').slice(0,300)"

        /** Test guide: a pulsing red outline on the smallest element showing the tracking number. */
        private const val HIGHLIGHT_JS = """(function(){var n='__NUM__';if(!n)return 'no number';
var best=null;document.querySelectorAll('body *').forEach(function(e){if(e.children.length<3&&(e.innerText||'').replace(/\s/g,'').indexOf(n)>=0){if(!best||e.innerText.length<best.innerText.length)best=e;}});
if(!best)return 'number not on page (yet)';
var st=document.createElement('style');st.textContent='@keyframes lrp{0%,100%{outline-color:#e71921}50%{outline-color:#ffd100}}.lr-hl{outline:4px solid #e71921;outline-offset:3px;animation:lrp 1s infinite;border-radius:4px}';
document.head.appendChild(st);best.classList.add('lr-hl');best.scrollIntoView({block:'center'});return 'shown';})()"""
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

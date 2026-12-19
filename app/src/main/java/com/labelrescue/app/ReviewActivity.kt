package com.labelrescue.app

import android.app.Activity
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar

/**
 * The owner's Digit Crop review page in the app's own browser (Developer Mode home screen), like the
 * USPS / UPS website lookup. Cookies are kept so the claude.ai sign-in lasts between visits.
 */
class ReviewActivity : Activity() {
    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.setSupportMultipleWindows(false)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)   // the page runs in a frame on another host
        web.webViewClient = WebViewClient()   // every link stays in this view
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, p: Int) {
                bar.progress = p
                bar.visibility = if (p >= 100) android.view.View.GONE else android.view.View.VISIBLE
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            // Google refuses its sign-in inside an app's own browser (white screen; owner, Dec 19): this button opens the
            // page in the phone's browser, where it works. The email-code sign-in works here.
            addView(android.widget.Button(this@ReviewActivity).apply {
                text = "White screen or Google sign-in refused? Open in the phone's browser"
                isAllCaps = false
                setOnClickListener {
                    val u = web.url?.takeIf { it.startsWith("https://claude.ai/") } ?: intent.getStringExtra(URL)
                    runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u))) }
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) web.loadUrl(intent.getStringExtra(URL) ?: return finish())
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); web.saveState(outState) }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onPause() { CookieManager.getInstance().flush(); super.onPause() }

    override fun onDestroy() { if (::web.isInitialized) web.destroy(); super.onDestroy() }

    companion object { const val URL = "url" }
}

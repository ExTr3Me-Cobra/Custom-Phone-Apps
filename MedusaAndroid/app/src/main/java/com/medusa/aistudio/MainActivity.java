package com.medusa.aistudio;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Insets;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * The app's one main screen: Medusa AI Studio from your PC, shown full screen.
 * It only ever talks to the PC this phone was paired with, and sends the pairing key with
 * every request. Everything else here makes it behave like a phone app: app lock, back
 * gesture, sharing from other apps, file picking, downloads and "Demi replied" notifications.
 */
public class MainActivity extends Activity {
    private static final int PICK_FILES = 41;
    private static final int ASK_NOTIFY = 42;
    private static final long RELOCK_AFTER_MS = 60_000;
    /** How long a loaded page may take to say it has drawn itself before the app says what is wrong. */
    private static final long DRAW_LIMIT_MS = 25_000;
    private static final long SHARE_LIMIT_BYTES = 20L * 1024 * 1024;

    private FrameLayout root;
    private WebView web;
    private View lockScreen;
    private View messageScreen;
    private TextView messageTitle;
    private TextView messageText;
    private Button messageButton;
    private Button messageSecond;

    private String host = "";
    private String token = "";
    private boolean resumed;
    private boolean unlocked;
    private boolean pageReady;
    private boolean askingUnlock;
    private boolean mainFrameFailed;
    private boolean waking;
    private boolean wakeTried;
    private long leftAt;
    private int pageFailures;            // parts of the page that did not load
    private String pageProblem = "";     // the first script error, if any
    private boolean engineRestarted;
    private String pendingShare;
    private ValueCallback<Uri[]> fileCallback;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable notDrawn = this::sayNotDrawn;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        host = Store.host(this);
        token = Store.token(this);
        if (host.isEmpty() || token.isEmpty()) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        getWindow().setDecorFitsSystemWindows(false);
        root = new FrameLayout(this);
        root.setBackgroundColor(getColor(R.color.bg));
        // Keep the chat clear of the status bar, the gesture bar and the keyboard.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            Insets keyboard = insets.getInsets(WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard.bottom));
            return WindowInsets.CONSUMED;
        });
        setContentView(root);

        buildWeb();
        buildMessageScreen();
        buildLockScreen();
        showMessage("Connecting to " + Store.pcName(this) + "...", "", null, null, null, null);
        readShare(getIntent());
        web.loadUrl("https://" + host + "/");
    }

    // ------------------------------------------------------------------ the Medusa page

    private void buildWeb() {
        web = new WebView(this);
        web.setBackgroundColor(getColor(R.color.bg));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSupportMultipleWindows(false);
        s.setUserAgentString(s.getUserAgentString() + " MedusaAndroid/" + BuildConfig.VERSION_NAME);

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web, false);
        cookies.setCookie("https://" + host, "ls_device=" + token
                + "; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=31536000");
        cookies.flush();

        web.addJavascriptInterface(new Bridge(), "MedusaApp");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if ("https".equals(url.getScheme()) && host.equalsIgnoreCase(url.getHost())) return false;
                // Anything that is not your PC opens in the phone's browser, never inside the app.
                if (request.isForMainFrame() && ("https".equals(url.getScheme()) || "http".equals(url.getScheme()))) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, url));
                    } catch (Exception ignored) {
                    }
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                // The built-in "Webpage not available" page also starts and finishes like a page.
                // It must not hide the message that explains the failure, so a failure is only
                // forgotten when the app itself loads the PC again (see reload()).
                pageReady = false;
                pageFailures = 0;
                pageProblem = "";
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                // Loaded is not the same as drawn. The message stays until Medusa's page says it is
                // ready (Bridge.pageReady); a page that never does used to leave a blank grey screen.
                if (mainFrameFailed || waking) return;
                wakeTried = false;
                ui.removeCallbacks(notDrawn);
                if (!pageReady) ui.postDelayed(notDrawn, DRAW_LIMIT_MS);
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();       // never continue past a certificate problem
                String url = error.getUrl();
                if (url == null || !host.equalsIgnoreCase(Uri.parse(url).getHost())) return;
                mainFrameFailed = true;
                ui.removeCallbacks(notDrawn);
                showMessage("The secure connection to your PC failed",
                        "In Medusa on the PC, turn Phone access off and on again, then try again. Also check that "
                                + "the date and time on this phone are right.\n\nReason: " + sslReason(error),
                        "Try again", v -> reload(), "App settings", v -> openSettings());
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // Android stopped the page's engine (often to free memory). The old view is dead: make a new one.
                if (view != web) return true;
                ui.removeCallbacks(notDrawn);
                root.removeView(web);
                web.destroy();
                pageReady = false;
                buildWeb();
                if (!engineRestarted) {
                    engineRestarted = true;
                    reload();
                } else {
                    mainFrameFailed = true;
                    showMessage("Medusa's page keeps stopping",
                            "Android closed it " + (detail.didCrash() ? "after a crash" : "to free memory")
                                    + ". Close other apps, update \"Android System WebView\" in the Play Store, then try again.",
                            "Try again", v -> { engineRestarted = false; reload(); }, "App settings", v -> openSettings());
                }
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (!request.isForMainFrame()) {
                    pageFailures++;
                    return;
                }
                mainFrameFailed = true;
                ui.removeCallbacks(notDrawn);
                if (wakePc()) return;
                showMessage("Can't reach your PC",
                        "Check these, then try again:\n\n• Your PC is on and Medusa AI Studio is open\n"
                                + "• Tailscale is connected on this phone\n• Tailscale is connected on the PC",
                        "Try again", v -> reload(), "App settings", v -> openSettings());
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
                if (!request.isForMainFrame()) {
                    String path = request.getUrl().getPath();
                    if (path != null && path.contains("/static/")) pageFailures++;
                    return;
                }
                int status = response.getStatusCode();
                if (status == 401) {
                    mainFrameFailed = true;
                    showMessage("This phone is no longer paired",
                            "It was removed in Medusa on the PC, or the pairing was reset. Pair it again to continue.",
                            "Pair again", v -> unpair(), null, null);
                } else if (status == 403) {
                    mainFrameFailed = true;
                    showMessage("Phone access is turned off",
                            "In Medusa on the PC, click the phone button at the bottom left and turn Phone access on.",
                            "Try again", v -> reload(), "App settings", v -> openSettings());
                } else if (status >= 500) {
                    mainFrameFailed = true;
                    if (wakePc()) return;
                    showMessage("Medusa is not answering",
                            "Your PC is reachable, but Medusa AI Studio is not running on it. Start it on the PC, then try again.",
                            "Try again", v -> reload(), null, null);
                }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR && pageProblem.isEmpty()
                        && m.message() != null && m.message().contains("Uncaught")) {
                    String file = m.sourceId() == null ? "" : Uri.parse(m.sourceId()).getLastPathSegment();
                    pageProblem = m.message().substring(0, Math.min(160, m.message().length()))
                            + (file == null || file.isEmpty() ? "" : " (" + file + ":" + m.lineNumber() + ")");
                }
                return false;
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent pick = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
                try {
                    startActivityForResult(Intent.createChooser(pick, "Attach"), PICK_FILES);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });
        // Files Demi makes (Word documents, scripts, ...) are saved to the phone's Downloads folder.
        web.setDownloadListener((url, userAgent, disposition, mime, length) -> {
            Uri u = Uri.parse(url);
            if (!"https".equals(u.getScheme()) || !host.equalsIgnoreCase(u.getHost())) {
                Toast.makeText(this, "That file can't be saved from here.", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                String name = URLUtil.guessFileName(url, disposition, mime);
                DownloadManager.Request req = new DownloadManager.Request(u)
                        .addRequestHeader("Cookie", "ls_device=" + token)
                        .setTitle(name)
                        .setMimeType(mime)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
                getSystemService(DownloadManager.class).enqueue(req);
                Toast.makeText(this, "Saving " + name + " to Downloads", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "Could not save the file.", Toast.LENGTH_SHORT).show();
            }
        });
        // Always underneath the message and lock screens, also when it is made again.
        root.addView(web, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /**
     * Medusa is not running on the PC: ask the PC's phone keeper to start it, then load it.
     * Tried once per failure; returns false when it has already been tried, so the ordinary
     * message is shown instead.
     */
    private boolean wakePc() {
        if (waking) return true;
        if (wakeTried) return false;
        wakeTried = true;
        waking = true;
        showMessage("Starting Medusa on your PC...", "This can take up to a minute.", null, null, null, null);
        final String h = host, t = token;
        new Thread(() -> {
            boolean up = false;
            final int answer = Pairing.wake(h, t);
            if (answer == 200) {
                for (int i = 0; i < 40 && !up; i++) {
                    try { Thread.sleep(3000); } catch (InterruptedException e) { break; }
                    up = Pairing.answering(h);
                }
            }
            final boolean ready = up;
            ui.post(() -> {
                waking = false;
                if (web == null) return;
                if (ready) {
                    reload();
                } else {
                    String why;
                    if (answer == 200) {
                        why = "Your PC started Medusa, but it did not answer within two minutes. Try again in a moment.";
                    } else if (answer == 403) {
                        why = "Your PC refused this phone. Open Medusa on the PC and check that Phone access is on "
                                + "and this phone is still listed.";
                    } else if (answer > 0) {
                        why = "Your PC is reachable, but the helper that starts Medusa is not running on it (answer "
                                + answer + "). Open Medusa on the PC once, with Phone access on. After that the "
                                + "phone can start it.";
                    } else {
                        why = "Check these, then try again:\n\n\u2022 Your PC is on, awake and signed in to Windows\n"
                                + "\u2022 Tailscale is connected on this phone and on the PC";
                    }
                    showMessage("Can't start Medusa on your PC", why,
                            "Try again", v -> { wakeTried = false; reload(); }, "App settings", v -> openSettings());
                }
            });
        }).start();
        return true;
    }

    private static String sslReason(SslError e) {
        switch (e.getPrimaryError()) {
            case SslError.SSL_EXPIRED: return "the PC's certificate has expired.";
            case SslError.SSL_NOTYETVALID: return "the PC's certificate is not valid yet.";
            case SslError.SSL_DATE_INVALID: return "the certificate's date is not valid.";
            case SslError.SSL_IDMISMATCH: return "the certificate is for another address.";
            case SslError.SSL_UNTRUSTED: return "the certificate is not trusted.";
            default: return "the certificate was not accepted.";
        }
    }

    /** The page arrived but never drew itself: say so, with what is known, instead of a blank screen. */
    private void sayNotDrawn() {
        if (web == null || pageReady || mainFrameFailed || waking) return;
        String why = "Your PC answered, but Medusa's page did not start on this phone.";
        if (pageFailures > 0) why += "\n\n" + pageFailures + " of its files did not arrive.";
        if (!pageProblem.isEmpty()) why += "\n\nError: " + pageProblem;
        android.content.pm.PackageInfo engine = WebView.getCurrentWebViewPackage();
        if (engine != null) why += "\n\nPage engine: " + engine.versionName;
        showMessage("Medusa did not finish opening", why,
                "Try again", v -> { web.clearCache(true); reload(); },
                "Show it anyway", v -> hideMessage());
    }

    private void reload() {
        mainFrameFailed = false;
        ui.removeCallbacks(notDrawn);
        showMessage("Connecting to " + Store.pcName(this) + "...", "", null, null, null, null);
        web.loadUrl("https://" + host + "/");
    }

    private void unpair() {
        CookieManager.getInstance().removeAllCookies(null);
        Store.forgetPairing(this);
        startActivity(new Intent(this, SetupActivity.class));
        finish();
    }

    private void openSettings() {
        startActivity(new Intent(this, AppSettingsActivity.class));
    }

    /** What the Medusa page may ask the app to do. Nothing here gives the page access to the phone. */
    private final class Bridge {
        @JavascriptInterface
        public void pageReady(String background) {
            ui.post(() -> {
                if (mainFrameFailed) return;
                pageReady = true;
                engineRestarted = false;
                ui.removeCallbacks(notDrawn);
                try {
                    int c = parseCssColor(background);
                    root.setBackgroundColor(c);
                } catch (Exception ignored) {
                }
                hideMessage();
                deliverShare();
                askForNotificationsOnce();
            });
        }

        @JavascriptInterface
        public void replyDone(String preview) {
            if (!resumed) Notifier.replyReady(MainActivity.this, preview);
        }

        @JavascriptInterface
        public void openSettings() {
            ui.post(MainActivity.this::openSettings);
        }
    }

    private static int parseCssColor(String css) {
        String[] parts = css.replaceAll("[^0-9,.]", "").split(",");
        return Color.rgb(Math.round(Float.parseFloat(parts[0])), Math.round(Float.parseFloat(parts[1])),
                Math.round(Float.parseFloat(parts[2])));
    }

    private void askForNotificationsOnce() {
        if (Store.askedNotifications(this) || Notifier.allowed(this)) return;
        Store.setAskedNotifications(this);
        requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, ASK_NOTIFY);
    }

    // ------------------------------------------------------------------ full-screen messages

    private void buildMessageScreen() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(getColor(R.color.bg));
        box.setClickable(true);
        int pad = dp(28);
        box.setPadding(pad, pad, pad, pad);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        box.addView(logo, new LinearLayout.LayoutParams(dp(96), dp(96)));

        messageTitle = new TextView(this);
        messageTitle.setTextColor(getColor(R.color.ink));
        messageTitle.setTextSize(20);
        messageTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(24);
        box.addView(messageTitle, lp);

        messageText = new TextView(this);
        messageText.setTextColor(getColor(R.color.ink_dim));
        messageText.setTextSize(15);
        messageText.setLineSpacing(dp(3), 1f);
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        box.addView(messageText, lp);

        messageButton = new Button(this, null, 0, R.style.Medusa_Button);
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(28);
        box.addView(messageButton, lp);

        messageSecond = new Button(this, null, 0, R.style.Medusa_Button_Quiet);
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        box.addView(messageSecond, lp);

        messageScreen = box;
        root.addView(box, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void showMessage(String title, String text, String button, View.OnClickListener action,
                             String second, View.OnClickListener secondAction) {
        messageTitle.setText(title);
        messageText.setText(text);
        messageText.setVisibility(text == null || text.isEmpty() ? View.GONE : View.VISIBLE);
        messageButton.setVisibility(button == null ? View.GONE : View.VISIBLE);
        messageButton.setText(button);
        messageButton.setOnClickListener(action);
        messageSecond.setVisibility(second == null ? View.GONE : View.VISIBLE);
        messageSecond.setText(second);
        messageSecond.setOnClickListener(secondAction);
        messageScreen.setVisibility(View.VISIBLE);
    }

    private void hideMessage() {
        messageScreen.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------------ app lock

    private void buildLockScreen() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(getColor(R.color.bg));
        box.setClickable(true);
        int pad = dp(28);
        box.setPadding(pad, pad, pad, pad);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        box.addView(logo, new LinearLayout.LayoutParams(dp(112), dp(112)));

        TextView title = new TextView(this);
        title.setText("Medusa is locked");
        title.setTextColor(getColor(R.color.ink));
        title.setTextSize(20);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(24);
        box.addView(title, lp);

        Button unlock = new Button(this, null, 0, R.style.Medusa_Button);
        unlock.setText("Unlock");
        unlock.setOnClickListener(v -> askUnlock());
        lp = new LinearLayout.LayoutParams(dp(220), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(28);
        box.addView(unlock, lp);

        lockScreen = box;
        lockScreen.setVisibility(View.GONE);
        root.addView(box, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private boolean canLock() {
        int ok = getSystemService(BiometricManager.class).canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG | BiometricManager.Authenticators.DEVICE_CREDENTIAL);
        return ok == BiometricManager.BIOMETRIC_SUCCESS;
    }

    private void lockIfNeeded() {
        if (!Store.lockEnabled(this) || !canLock()) {
            unlocked = true;
            lockScreen.setVisibility(View.GONE);
            return;
        }
        boolean awayTooLong = leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > RELOCK_AFTER_MS;
        if (unlocked && !awayTooLong) return;
        unlocked = false;
        lockScreen.setVisibility(View.VISIBLE);
        askUnlock();
    }

    private void askUnlock() {
        if (askingUnlock) return;
        askingUnlock = true;
        BiometricPrompt prompt = new BiometricPrompt.Builder(this)
                .setTitle("Unlock Medusa")
                .setSubtitle("Your chats with Demi stay private")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                .build();
        prompt.authenticate(new CancellationSignal(), getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
            @Override
            public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                askingUnlock = false;
                unlocked = true;
                leftAt = 0;
                lockScreen.setVisibility(View.GONE);
                deliverShare();
            }

            @Override
            public void onAuthenticationError(int code, CharSequence message) {
                askingUnlock = false;   // stays locked; the Unlock button asks again
            }
        });
    }

    // ------------------------------------------------------------------ sharing into Medusa

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readShare(intent);
    }

    private void readShare(Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return;
        final String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        final List<Uri> uris = new ArrayList<>();
        Uri one = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        if (one != null) uris.add(one);
        ClipData clip = intent.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null && !uris.contains(u)) uris.add(u);
            }
        }
        intent.setAction(Intent.ACTION_MAIN);   // do not share the same thing twice
        new Thread(() -> {
            try {
                JSONObject payload = new JSONObject();
                if (text != null && !text.isEmpty()) payload.put("text", text);
                JSONArray files = new JSONArray();
                long total = 0;
                boolean skipped = false;
                for (Uri u : uris) {
                    byte[] data = readAll(u, SHARE_LIMIT_BYTES - total);
                    if (data == null) {
                        skipped = true;
                        continue;
                    }
                    total += data.length;
                    String type = getContentResolver().getType(u);
                    files.put(new JSONObject().put("name", displayName(u)).put("type", type == null ? "" : type)
                            .put("b64", Base64.encodeToString(data, Base64.NO_WRAP)));
                }
                payload.put("files", files);
                final boolean tooBig = skipped;
                ui.post(() -> {
                    pendingShare = payload.toString();
                    if (tooBig) Toast.makeText(this, "Some files were too large to share (20 MB limit).", Toast.LENGTH_LONG).show();
                    deliverShare();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "Could not read what was shared.", Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void deliverShare() {
        if (pendingShare == null || !pageReady || !unlocked) return;
        String payload = pendingShare;
        pendingShare = null;
        web.evaluateJavascript("window.__lsShare && window.__lsShare(" + payload + ")", null);
    }

    private byte[] readAll(Uri uri, long limit) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] chunk = new byte[65536];
            int n;
            while ((n = in.read(chunk)) > 0) {
                if (out.size() + n > limit) return null;
                out.write(chunk, 0, n);
            }
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null ? "shared" : last;
    }

    // ------------------------------------------------------------------ phone behaviour

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FILES || fileCallback == null) return;
        List<Uri> picked = new ArrayList<>();
        if (result == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) picked.add(data.getClipData().getItemAt(i).getUri());
            } else if (data.getData() != null) {
                picked.add(data.getData());
            }
        }
        fileCallback.onReceiveValue(picked.isEmpty() ? null : picked.toArray(new Uri[0]));
        fileCallback = null;
    }

    /** Back closes whatever is open in Medusa (menu, window, panel); with nothing open, it leaves the app. */
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (web == null || !pageReady || !unlocked || messageScreen.getVisibility() == View.VISIBLE) {
            moveTaskToBack(true);
            return;
        }
        web.evaluateJavascript("(function(){try{return !!(window.__lsBack&&window.__lsBack())}catch(e){return false}})()",
                handled -> {
                    if (!"true".equals(handled)) moveTaskToBack(true);
                });
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (web == null) return;
        // If the phone was unpaired in the app's settings, go back to setup.
        if (!Store.paired(this)) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        lockIfNeeded();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        Notifier.clear(this);
        if (Space.inSpace(this)) {
            Space.finishSetup(this);
            Screens.start(this);
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        Screens.stop(this);
        super.onPause();
    }

    @Override
    protected void onStop() {
        leftAt = SystemClock.elapsedRealtime();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(notDrawn);
        if (web != null) {
            root.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

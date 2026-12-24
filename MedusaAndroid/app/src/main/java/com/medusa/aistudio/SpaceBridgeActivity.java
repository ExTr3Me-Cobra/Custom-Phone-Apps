package com.medusa.aistudio;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Carries Tailscale from the ordinary side of the phone into Medusa's private space.
 *
 * The same screen exists on both sides. On the ordinary side it answers the space's request by
 * handing over the install files of the Tailscale the owner got from the Play Store. Inside the
 * space it installs them, and Android asks the owner to confirm.
 */
public class SpaceBridgeActivity extends Activity {
    private static final String ACTION_RESULT = "com.medusa.aistudio.space.INSTALL_RESULT";

    private TextView about;
    private TextView status;
    private Button go;
    private String app = Space.TAILSCALE;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_space);
        Ui.fitSystemBars(this, findViewById(R.id.scroll));
        ((TextView) findViewById(R.id.title)).setText("Tailscale for Medusa's space");
        about = findViewById(R.id.about);
        status = findViewById(R.id.status);
        go = findViewById(R.id.go);
        go.setVisibility(View.GONE);
        findViewById(R.id.back).setOnClickListener(v -> finish());
        handle(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }

    private void handle(Intent intent) {
        String action = intent == null ? null : intent.getAction();
        boolean inSpace = Space.inSpace(this);
        String wanted = intent == null ? null : intent.getStringExtra(Space.EXTRA_APP);
        if (wanted != null && Space.mayBring(wanted)) app = wanted;
        ((TextView) findViewById(R.id.title)).setText(Space.appName(app) + " for Medusa's space");
        if (ACTION_RESULT.equals(action) && inSpace) {
            installResult(intent);
        } else if (Space.ACTION_REQUEST.equals(action) && !inSpace) {
            handOver();
        } else if (Space.ACTION_INSTALL.equals(action) && inSpace) {
            String expected = Space.takeExpectation(this);
            if (expected == null) {
                about.setText("Medusa was not expecting this. Nothing was installed.\n\n"
                        + "Apps are only brought in when you ask for them from Medusa inside its space.");
                return;
            }
            app = expected;   // what the owner asked for decides, not what the message claims
            install(intent);
        } else {
            finish();
        }
    }

    // ---- ordinary side ----
    private void handOver() {
        final String name = Space.appName(app);
        List<File> files = Space.appFiles(this, app);
        if (files.isEmpty()) {
            about.setText(name + " is not on this phone yet.\n\n"
                    + "Install it from the Play Store on this, the ordinary side of your phone. You do not "
                    + "need to open it here. Then go back to Medusa in its space and ask for it again.");
            go.setVisibility(View.VISIBLE);
            go.setText("Get " + name);
            go.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + app)));
                } catch (Exception e) {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://play.google.com/store/apps/details?id=" + app)));
                }
            });
            return;
        }
        Intent send = new Intent(Space.ACTION_INSTALL).putExtra(Space.EXTRA_APP, app);
        ClipData clip = ClipData.newRawUri("app", ApkProvider.uri(app, 0));
        for (int i = 1; i < files.size(); i++) clip.addItem(new ClipData.Item(ApkProvider.uri(app, i)));
        send.setClipData(clip);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (Space.sendAcross(this, send)) {
            finish();
        } else {
            about.setText("Could not reach Medusa's private space. Open Medusa there (the icon with a "
                    + "briefcase) and try again.");
        }
    }

    // ---- inside the space ----
    private void install(Intent intent) {
        ClipData clip = intent.getClipData();
        if (clip == null || clip.getItemCount() == 0) {
            about.setText("No install files arrived. Nothing was installed.");
            return;
        }
        about.setText("Copying " + Space.appName(app) + " into Medusa's space...");
        final String want = app;
        final List<Uri> uris = new ArrayList<>();
        for (int i = 0; i < clip.getItemCount() && i < 32; i++) {
            if (clip.getItemAt(i).getUri() != null) uris.add(clip.getItemAt(i).getUri());
        }
        new Thread(() -> {
            String problem = "";
            List<File> copies = new ArrayList<>();
            try {
                File dir = new File(getCacheDir(), "app-in");
                dir.mkdirs();
                for (int i = 0; i < uris.size(); i++) {
                    File f = new File(dir, i + ".apk");
                    try (InputStream in = getContentResolver().openInputStream(uris.get(i));
                         OutputStream out = new FileOutputStream(f)) {
                        copy(in, out);
                    }
                    copies.add(f);
                }
                // Only the app that was asked for may come in, whatever was sent.
                PackageInfo info = copies.isEmpty() ? null
                        : getPackageManager().getPackageArchiveInfo(copies.get(0).getAbsolutePath(), 0);
                if (info == null || !want.equals(info.packageName)) {
                    problem = "Those files are not " + Space.appName(want) + ". Nothing was installed.";
                } else {
                    PackageInstaller installer = getPackageManager().getPackageInstaller();
                    PackageInstaller.SessionParams params =
                            new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                    params.setAppPackageName(want);
                    int id = installer.createSession(params);
                    try (PackageInstaller.Session session = installer.openSession(id)) {
                        for (int i = 0; i < copies.size(); i++) {
                            File f = copies.get(i);
                            try (InputStream in = new FileInputStream(f);
                                 OutputStream out = session.openWrite("part" + i, 0, f.length())) {
                                copy(in, out);
                                session.fsync(out);
                            }
                        }
                        Intent back = new Intent(this, SpaceBridgeActivity.class).setAction(ACTION_RESULT).putExtra(Space.EXTRA_APP, want);
                        PendingIntent done = PendingIntent.getActivity(this, id, back,
                                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                        session.commit(done.getIntentSender());
                    }
                }
            } catch (Exception e) {
                problem = Space.appName(want) + " could not be copied in (" + e.getClass().getSimpleName() + ").";
            }
            for (File f : copies) f.delete();
            final String shown = problem;
            ui.post(() -> {
                if (shown.isEmpty()) about.setText("Android will now ask you to confirm installing " + Space.appName(want) + ".");
                else about.setText(shown);
            });
        }).start();
    }

    private void installResult(Intent intent) {
        int result = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (result == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            try {
                if (confirm != null) startActivity(confirm);
            } catch (Exception e) {
                about.setText("Android would not show its install question.");
            }
        } else if (result == PackageInstaller.STATUS_SUCCESS && Space.GBOARD.equals(app)) {
            Space.preferGboard(this);
            about.setText("Gboard is now in Medusa's space.\n\n"
                    + "If Medusa still shows the old keyboard, tap the button below, switch Gboard on, "
                    + "and choose it as the default keyboard.");
            go.setVisibility(View.VISIBLE);
            go.setText("Keyboard settings");
            go.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS));
                } catch (Exception e) {
                    about.setText("Open your phone's Settings, then General management, Keyboard, and choose Gboard under Work.");
                }
            });
        } else if (result == PackageInstaller.STATUS_SUCCESS) {
            about.setText("Tailscale is now in Medusa's space.\n\n"
                    + "Open it once, sign in with the same account as on your PC, and switch it on. "
                    + "Then come back to Medusa and scan the code.");
            go.setVisibility(View.VISIBLE);
            go.setText("Open Tailscale");
            go.setOnClickListener(v -> {
                Intent open = getPackageManager().getLaunchIntentForPackage(Space.TAILSCALE);
                if (open != null) startActivity(open);
                finish();
            });
        } else {
            String why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            about.setText(Space.appName(app) + " was not installed" + (why == null || why.isEmpty() ? "." : " (" + why + ")."));
        }
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        if (in == null) throw new java.io.IOException("no file");
        byte[] buffer = new byte[1 << 16];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
    }
}

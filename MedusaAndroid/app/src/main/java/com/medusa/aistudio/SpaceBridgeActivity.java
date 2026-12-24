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
        if (ACTION_RESULT.equals(action) && inSpace) {
            installResult(intent);
        } else if (Space.ACTION_REQUEST.equals(action) && !inSpace) {
            handOver();
        } else if (Space.ACTION_INSTALL.equals(action) && inSpace) {
            if (!Space.takeExpectation(this)) {
                about.setText("Medusa was not expecting this. Nothing was installed.\n\n"
                        + "To bring Tailscale in, open Medusa in its space and tap Bring Tailscale in.");
                return;
            }
            install(intent);
        } else {
            finish();
        }
    }

    // ---- ordinary side ----
    private void handOver() {
        List<File> files = Space.tailscaleFiles(this);
        if (files.isEmpty()) {
            about.setText("Tailscale is not on this phone yet.\n\n"
                    + "Install it from the Play Store on this, the ordinary side of your phone. You do not "
                    + "need to open it or sign in here. Then go back to Medusa in its space and tap "
                    + "Bring Tailscale in again.");
            go.setVisibility(View.VISIBLE);
            go.setText("Get Tailscale");
            go.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + Space.TAILSCALE)));
                } catch (Exception e) {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://play.google.com/store/apps/details?id=" + Space.TAILSCALE)));
                }
            });
            return;
        }
        Intent send = new Intent(Space.ACTION_INSTALL);
        ClipData clip = ClipData.newRawUri("tailscale", ApkProvider.uri(0));
        for (int i = 1; i < files.size(); i++) clip.addItem(new ClipData.Item(ApkProvider.uri(i)));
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
        about.setText("Copying Tailscale into Medusa's space...");
        final List<Uri> uris = new ArrayList<>();
        for (int i = 0; i < clip.getItemCount() && i < 32; i++) {
            if (clip.getItemAt(i).getUri() != null) uris.add(clip.getItemAt(i).getUri());
        }
        new Thread(() -> {
            String problem = "";
            List<File> copies = new ArrayList<>();
            try {
                File dir = new File(getCacheDir(), "tailscale-in");
                dir.mkdirs();
                for (int i = 0; i < uris.size(); i++) {
                    File f = new File(dir, i + ".apk");
                    try (InputStream in = getContentResolver().openInputStream(uris.get(i));
                         OutputStream out = new FileOutputStream(f)) {
                        copy(in, out);
                    }
                    copies.add(f);
                }
                // Only Tailscale may come in this way, whatever was sent.
                PackageInfo info = copies.isEmpty() ? null
                        : getPackageManager().getPackageArchiveInfo(copies.get(0).getAbsolutePath(), 0);
                if (info == null || !Space.TAILSCALE.equals(info.packageName)) {
                    problem = "Those files are not Tailscale. Nothing was installed.";
                } else {
                    PackageInstaller installer = getPackageManager().getPackageInstaller();
                    PackageInstaller.SessionParams params =
                            new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                    params.setAppPackageName(Space.TAILSCALE);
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
                        Intent back = new Intent(this, SpaceBridgeActivity.class).setAction(ACTION_RESULT);
                        PendingIntent done = PendingIntent.getActivity(this, id, back,
                                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                        session.commit(done.getIntentSender());
                    }
                }
            } catch (Exception e) {
                problem = "Tailscale could not be copied in (" + e.getClass().getSimpleName() + ").";
            }
            for (File f : copies) f.delete();
            final String shown = problem;
            ui.post(() -> {
                if (shown.isEmpty()) about.setText("Android will now ask you to confirm installing Tailscale.");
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
            about.setText("Tailscale was not installed" + (why == null || why.isEmpty() ? "." : " (" + why + ")."));
        }
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        if (in == null) throw new java.io.IOException("no file");
        byte[] buffer = new byte[1 << 16];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
    }
}

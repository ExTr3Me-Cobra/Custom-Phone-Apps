package com.medusa.aistudio;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import com.google.android.gms.common.moduleinstall.ModuleInstall;
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanner;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;

/** First run: pair this phone with Medusa on the PC, by scanning the code it shows or typing it. */
public class SetupActivity extends Activity {
    private static final String TAILSCALE = "com.tailscale.ipn";

    private TextView status;
    private Button scan;
    private Button connect;
    private EditText address;
    private EditText code;
    private boolean busy;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_setup);
        Ui.fitSystemBars(this, findViewById(R.id.scroll));
        status = findViewById(R.id.status);
        scan = findViewById(R.id.scan);
        connect = findViewById(R.id.connect);
        address = findViewById(R.id.address);
        code = findViewById(R.id.code);

        scan.setOnClickListener(v -> scanCode());
        findViewById(R.id.type_instead).setOnClickListener(v -> {
            findViewById(R.id.manual).setVisibility(View.VISIBLE);
            v.setVisibility(View.GONE);
            address.requestFocus();
        });
        connect.setOnClickListener(v -> pair(Pairing.cleanHost(address.getText().toString()),
                code.getText().toString().replaceAll("\\D", "")));
        findViewById(R.id.get_tailscale).setOnClickListener(v -> {
            if (Space.inSpace(this)) {
                if (hasTailscale()) {
                    // Open it to sign in and switch it on.
                    Intent open = getPackageManager().getLaunchIntentForPackage(TAILSCALE);
                    if (open != null) startActivity(open);
                } else {
                    // Ask Medusa's copy on the ordinary side of the phone to hand Tailscale over.
                    Space.expectTailscale(this);
                    if (!Space.sendAcross(this, new Intent(Space.ACTION_REQUEST))) {
                        status.setText("Could not reach the ordinary side of the phone. Close Medusa, open it again and retry.");
                    }
                }
                return;
            }
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + TAILSCALE)));
            } catch (Exception e) {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + TAILSCALE)));
            }
        });
        // Fetch the scanner ahead of time so the first scan opens straight away.
        try {
            ModuleInstall.getClient(this).installModules(ModuleInstallRequest.newBuilder()
                    .addApi(GmsBarcodeScanning.getClient(this)).build());
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean inSpace = Space.inSpace(this);
        if (inSpace) Space.finishSetup(this);   // also repairs a space made by an older build
        // Inside Medusa's private space the card stays: first to bring Tailscale in, then to open it.
        findViewById(R.id.tailscale_hint).setVisibility(inSpace || !hasTailscale() ? View.VISIBLE : View.GONE);
        if (inSpace) {
            ((TextView) findViewById(R.id.tailscale_text)).setText(hasTailscale()
                    ? "Tailscale is in Medusa's space. Open it once, sign in with the same account as on your PC, and switch it on. Then scan the code."
                    : "Tailscale is not in Medusa's space yet. It is the private link to your PC. Medusa copies it in from the ordinary side of your phone, and Android asks you to confirm.");
            ((Button) findViewById(R.id.get_tailscale)).setText(hasTailscale() ? "Open Tailscale" : "Bring Tailscale in");
        }
        Button space = findViewById(R.id.space);
        space.setVisibility(inSpace ? View.GONE : View.VISIBLE);
        space.setText(Space.otherSide(this) != null ? "Open Medusa in its private space" : "I use another VPN on this phone");
        space.setOnClickListener(v -> startActivity(new Intent(this, SpaceActivity.class)));
    }

    private boolean hasTailscale() {
        try {
            getPackageManager().getPackageInfo(TAILSCALE, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void scanCode() {
        if (busy) return;
        status.setText("");
        GmsBarcodeScannerOptions options = new GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build();
        GmsBarcodeScanner scanner = GmsBarcodeScanning.getClient(this, options);
        scanner.startScan()
                .addOnSuccessListener(barcode -> {
                    String[] link = Pairing.parseLink(barcode.getRawValue());
                    if (link == null) {
                        status.setText("That is not a Medusa pairing code. Scan the square shown in Medusa's Phone access window.");
                    } else {
                        pair(link[0], link[1]);
                    }
                })
                .addOnFailureListener(e -> status.setText(
                        "The scanner could not open. Tap “Type the code instead”."));
    }

    private void pair(String host, String digits) {
        if (busy) return;
        if (!Pairing.validHost(host)) {
            status.setText("Enter your PC's private address. It ends in .ts.net.");
            return;
        }
        if (digits.length() != 8) {
            status.setText("The code has 8 digits.");
            return;
        }
        setBusy(true);
        status.setTextColor(getColor(R.color.ink_dim));
        status.setText("Connecting to your PC...");
        final String phone = Build.MODEL == null || Build.MODEL.isEmpty() ? "Phone" : Build.MODEL;
        new Thread(() -> {
            Pairing.Result r = Pairing.pair(host, digits, phone);
            String problem = r.error;
            if (r.ok()) {
                try {
                    Store.savePairing(this, host, r.token, r.pc);
                } catch (Exception e) {
                    problem = "Paired, but the key could not be stored safely on this phone. Try again.";
                }
            }
            final String shown = problem;
            ui.post(() -> {
                setBusy(false);
                if (shown.isEmpty()) {
                    startActivity(new Intent(this, MainActivity.class));
                    finish();
                } else {
                    status.setTextColor(getColor(R.color.accent));
                    status.setText(shown);
                }
            });
        }).start();
    }

    private void setBusy(boolean on) {
        busy = on;
        scan.setEnabled(!on);
        connect.setEnabled(!on);
        scan.setAlpha(on ? 0.5f : 1f);
        connect.setAlpha(on ? 0.5f : 1f);
    }
}

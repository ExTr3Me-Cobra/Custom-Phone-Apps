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
        findViewById(R.id.tailscale_hint).setVisibility(hasTailscale() ? View.GONE : View.VISIBLE);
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

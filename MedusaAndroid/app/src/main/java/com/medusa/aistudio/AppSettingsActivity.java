package com.medusa.aistudio;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.hardware.biometrics.BiometricManager;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.widget.Switch;
import android.widget.TextView;

/** The phone app's own settings: app lock, reply notifications, and which PC it is connected to. */
public class AppSettingsActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_settings);
        Ui.fitSystemBars(this, findViewById(R.id.scroll));

        Switch lock = findViewById(R.id.lock);
        boolean canLock = getSystemService(BiometricManager.class).canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                == BiometricManager.BIOMETRIC_SUCCESS;
        lock.setEnabled(canLock);
        lock.setChecked(canLock && Store.lockEnabled(this));
        if (!canLock) {
            ((TextView) findViewById(R.id.lock_about)).setText(
                    "Set a screen lock (PIN, pattern or fingerprint) in your phone's settings to use this.");
        }
        lock.setOnCheckedChangeListener((v, on) -> Store.setLockEnabled(this, on));

        Switch notify = findViewById(R.id.notify);
        notify.setChecked(Store.notifyEnabled(this) && Notifier.allowed(this));
        notify.setOnCheckedChangeListener((v, on) -> {
            Store.setNotifyEnabled(this, on);
            if (on && !Notifier.allowed(this)) {
                requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
        });

        ((TextView) findViewById(R.id.pc)).setText(Store.pcName(this));
        ((TextView) findViewById(R.id.address)).setText(Store.host(this));
        ((TextView) findViewById(R.id.version)).setText("Medusa AI Studio for Android " + BuildConfig.VERSION_NAME);

        findViewById(R.id.unpair).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Disconnect this phone?")
                .setMessage("The app forgets your PC. To use it again you pair it with a new code. "
                        + "To also block this phone on the PC side, remove it in Medusa's Phone access window.")
                .setPositiveButton("Disconnect", (d, w) -> {
                    CookieManager.getInstance().removeAllCookies(null);
                    Store.forgetPairing(this);
                    finish();   // the main screen notices and opens setup
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        ((Switch) findViewById(R.id.notify)).setChecked(Store.notifyEnabled(this) && Notifier.allowed(this));
    }
}

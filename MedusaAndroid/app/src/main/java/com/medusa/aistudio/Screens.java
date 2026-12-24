package com.medusa.aistudio;

import android.Manifest;
import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ClipData;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.List;

/**
 * Screenshots taken while Medusa is open in its private space are filed inside the space, where
 * the phone's own gallery cannot see them. While Medusa is on screen this passes each new one to
 * Medusa's copy on the ordinary side, which saves it with the phone's other screenshots.
 */
final class Screens {
    private Screens() {}

    static final String ACTION = "com.medusa.aistudio.space.SCREENSHOTS";
    private static final String PREFS = "space";
    private static final int MOST = 20;
    private static ContentObserver watcher;
    private static final Handler ui = new Handler(Looper.getMainLooper());

    private static String permission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    /** Inside the space, Medusa is the manager and can give itself the right to read the space's pictures. */
    private static boolean canRead(Context c) {
        if (c.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED) return true;
        try {
            c.getSystemService(DevicePolicyManager.class).setPermissionGrantState(Space.admin(c),
                    c.getPackageName(), permission(), DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED);
        } catch (Exception ignored) {
        }
        return c.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED;
    }

    static void start(Activity a) {
        if (!Space.inSpace(a) || watcher != null) return;
        if (!canRead(a)) return;
        final Context app = a.getApplicationContext();
        watcher = new ContentObserver(ui) {
            @Override
            public void onChange(boolean self) {
                ui.removeCallbacksAndMessages(Screens.class);
                // A moment for the phone to finish writing the picture.
                ui.postDelayed(() -> send(app), Screens.class, 1500);
            }
        };
        try {
            app.getContentResolver().registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, watcher);
        } catch (Exception e) {
            watcher = null;
            return;
        }
        ui.postDelayed(() -> send(app), Screens.class, 800);   // any that were taken before
    }

    static void stop(Activity a) {
        ui.removeCallbacksAndMessages(Screens.class);
        if (watcher == null) return;
        try {
            a.getApplicationContext().getContentResolver().unregisterContentObserver(watcher);
        } catch (Exception ignored) {
        }
        watcher = null;
    }

    private static void send(Context c) {
        long last = c.getSharedPreferences(PREFS, 0).getLong("screens_sent", 0);
        List<Uri> found = new ArrayList<>();
        long newest = last;
        try (Cursor rows = c.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[] {MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_ADDED},
                MediaStore.Images.Media.DATE_ADDED + " > ? AND (" + MediaStore.Images.Media.RELATIVE_PATH
                        + " LIKE '%Screenshot%' OR " + MediaStore.Images.Media.DISPLAY_NAME + " LIKE 'Screenshot%')",
                new String[] {String.valueOf(last)}, MediaStore.Images.Media.DATE_ADDED + " ASC")) {
            while (rows != null && rows.moveToNext() && found.size() < MOST) {
                found.add(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, rows.getLong(0)));
                newest = Math.max(newest, rows.getLong(1));
            }
        } catch (Exception e) {
            return;
        }
        if (found.isEmpty()) return;
        Intent out = new Intent(ACTION);
        ClipData clip = ClipData.newRawUri("screenshots", found.get(0));
        for (int i = 1; i < found.size(); i++) clip.addItem(new ClipData.Item(found.get(i)));
        out.setClipData(clip);
        out.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Space.sendAcross(c, out)) {
            c.getSharedPreferences(PREFS, 0).edit().putLong("screens_sent", newest).apply();
        }
    }
}

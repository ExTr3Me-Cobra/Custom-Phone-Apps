package com.medusa.aistudio;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;

/**
 * On the ordinary side of the phone: saves the screenshots that Medusa's copy in the private space
 * passes over, next to the phone's other screenshots. It shows nothing and closes straight away.
 */
public class ScreensInActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Intent intent = getIntent();
        ClipData clip = intent == null ? null : intent.getClipData();
        if (Space.inSpace(this) || clip == null || !Screens.ACTION.equals(intent.getAction())) {
            finish();
            return;
        }
        new Thread(() -> {
            int savedCount = 0;
            for (int i = 0; i < clip.getItemCount() && i < 20; i++) {
                Uri from = clip.getItemAt(i).getUri();
                if (from == null) continue;
                try {
                    String type = getContentResolver().getType(from);
                    if (type == null || !type.startsWith("image/")) continue;   // pictures only
                    ContentValues row = new ContentValues();
                    row.put(MediaStore.Images.Media.DISPLAY_NAME,
                            "Screenshot_Medusa_" + System.currentTimeMillis() + "_" + i + (type.endsWith("png") ? ".png" : ".jpg"));
                    row.put(MediaStore.Images.Media.MIME_TYPE, type.endsWith("png") ? "image/png" : "image/jpeg");
                    row.put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/Screenshots");
                    row.put(MediaStore.Images.Media.IS_PENDING, 1);
                    Uri to = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row);
                    if (to == null) continue;
                    try (InputStream in = getContentResolver().openInputStream(from);
                         OutputStream out = getContentResolver().openOutputStream(to)) {
                        byte[] buffer = new byte[1 << 16];
                        int n;
                        while (in != null && out != null && (n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                    }
                    row.clear();
                    row.put(MediaStore.Images.Media.IS_PENDING, 0);
                    getContentResolver().update(to, row, null, null);
                    savedCount++;
                } catch (Exception ignored) {
                }
            }
            final int count = savedCount;
            runOnUiThread(() -> {
                if (count > 0) {
                    Toast.makeText(this, count == 1 ? "Screenshot saved to your gallery" : count + " screenshots saved to your gallery",
                            Toast.LENGTH_SHORT).show();
                }
                finish();
            });
        }).start();
    }
}

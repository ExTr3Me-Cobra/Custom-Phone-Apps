package com.medusa.aistudio;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

/** The "Demi replied" notification, shown when a reply finishes while the app is in the background. */
final class Notifier {
    private static final String CHANNEL = "replies";
    private static final int ID = 1;

    private Notifier() {}

    static boolean allowed(Context c) {
        return c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    static void replyReady(Context c, String preview) {
        if (!Store.notifyEnabled(c) || !allowed(c)) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, c.getString(R.string.channel_replies),
                NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription(c.getString(R.string.channel_replies_about));
        nm.createNotificationChannel(ch);
        Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(c, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        // With the app lock on, the notification does not show what Demi said.
        String text = Store.lockEnabled(c) || preview == null || preview.isEmpty() ? "Tap to read the reply." : preview;
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setColor(c.getColor(R.color.accent))
                .setContentTitle("Demi replied")
                .setContentText(text)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build();
        nm.notify(ID, n);
    }

    static void clear(Context c) {
        c.getSystemService(NotificationManager.class).cancel(ID);
    }
}

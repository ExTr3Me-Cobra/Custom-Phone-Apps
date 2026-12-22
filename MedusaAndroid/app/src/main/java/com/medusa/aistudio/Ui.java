package com.medusa.aistudio;

import android.app.Activity;
import android.graphics.Insets;
import android.view.View;
import android.view.WindowInsets;

/** Shared by the app's native screens: keeps content clear of the system bars and the keyboard. */
final class Ui {
    private Ui() {}

    static void fitSystemBars(Activity activity, View content) {
        activity.getWindow().setDecorFitsSystemWindows(false);
        final int left = content.getPaddingLeft(), top = content.getPaddingTop(),
                right = content.getPaddingRight(), bottom = content.getPaddingBottom();
        content.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            Insets keyboard = insets.getInsets(WindowInsets.Type.ime());
            v.setPadding(left + bars.left, top + bars.top, right + bars.right,
                    bottom + Math.max(bars.bottom, keyboard.bottom));
            return WindowInsets.CONSUMED;
        });
    }
}

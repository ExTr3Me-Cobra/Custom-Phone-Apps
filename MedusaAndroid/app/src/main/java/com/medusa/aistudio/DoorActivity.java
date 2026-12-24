package com.medusa.aistudio;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * What the home screen icon opens. It shows nothing and is not kept in the recent apps list:
 * on the ordinary side of a phone that has Medusa's private space it opens the copy inside the
 * space, and everywhere else it opens Medusa itself. So only one Medusa is ever listed as open.
 */
public class DoorActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (Space.inSpace(this) || !Space.openSpace(this)) {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        finish();
        overridePendingTransition(0, 0);
    }
}

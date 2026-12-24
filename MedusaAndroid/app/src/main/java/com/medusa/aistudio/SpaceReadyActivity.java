package com.medusa.aistudio;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Opened by Android inside the new private space once it exists: switch it on and open Medusa there. */
public class SpaceReadyActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Space.finishSetup(this);
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }
}

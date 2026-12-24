package com.medusa.aistudio;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

/** On the ordinary side of the phone: explains Medusa's private space and creates it. */
public class SpaceActivity extends Activity {
    private TextView about;
    private TextView status;
    private Button go;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_space);
        Ui.fitSystemBars(this, findViewById(R.id.scroll));
        ((TextView) findViewById(R.id.title)).setText("Use Medusa beside another VPN");
        about = findViewById(R.id.about);
        status = findViewById(R.id.status);
        go = findViewById(R.id.go);
        findViewById(R.id.back).setOnClickListener(v -> finish());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Space.otherSide(this) != null) {
            about.setText("Medusa has its own private space on this phone. Its copy there has a small "
                    + "briefcase on its icon. Use that one: it keeps Tailscale to itself, and your other "
                    + "VPN keeps covering the rest of the phone.\n\n"
                    + "To remove the space, open Medusa inside it, then Phone app settings.");
            go.setText("Open Medusa in its space");
            go.setOnClickListener(v -> {
                if (!Space.openOtherSide(this)) status.setText("Could not open it. Look for the Medusa icon with a briefcase.");
            });
        } else {
            about.setText("Android runs only one VPN at a time, so Tailscale, the private link to your PC, "
                    + "would switch your other VPN off.\n\n"
                    + "Medusa can make a private space for itself instead. Android calls it a work profile. "
                    + "It holds a second copy of Medusa and Tailscale, with a VPN slot of its own. "
                    + "Your other VPN stays on for everything else.\n\n"
                    + "Medusa manages that space and nothing outside it. It cannot see or change your "
                    + "own apps, photos or files. You can remove the space at any time.\n\n"
                    + "Android will show a few of its own screens. They talk about work and an "
                    + "organisation, because that is what this feature was made for. Here the only "
                    + "manager is this app.");
            go.setText("Create Medusa's private space");
            go.setOnClickListener(v -> create());
        }
    }

    private void create() {
        status.setText("");
        try {
            DevicePolicyManager dpm = getSystemService(DevicePolicyManager.class);
            if (!dpm.isProvisioningAllowed(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE)) {
                status.setText("This phone will not allow a new work profile right now. That happens when one "
                        + "already exists, or when the phone is managed by an employer.");
                return;
            }
            Intent i = new Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE);
            i.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME, Space.admin(this));
            i.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_SKIP_ENCRYPTION, true);
            startActivityForResult(i, 1);
        } catch (Exception e) {
            status.setText("This phone could not start setting up a work profile.");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != 1) return;
        status.setText(result == RESULT_OK
                ? "The space is being made. Medusa will open inside it in a moment."
                : "The space was not created.");
    }
}

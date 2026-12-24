package com.medusa.aistudio;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.CrossProfileApps;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.UserHandle;
import android.os.UserManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Medusa's private space.
 *
 * Android runs one VPN at a time, so Tailscale (the private link to the PC) pushes out any other
 * VPN on the phone. A work profile is a second, separate area of the phone with a VPN slot of its
 * own. Medusa makes one for itself: inside it live a second copy of Medusa and Tailscale, and
 * nothing else. The rest of the phone keeps its own VPN.
 *
 * Medusa is the manager of that space and of nothing outside it.
 */
final class Space {
    private Space() {}

    static final String TAILSCALE = "com.tailscale.ipn";
    static final String GBOARD = "com.google.android.inputmethod.latin";
    private static final String GBOARD_KEYBOARD = GBOARD + "/com.android.inputmethod.latin.LatinIME";
    /** The only apps Medusa will ever carry into its space. */
    static final String EXTRA_APP = "app";

    static boolean mayBring(String pkg) {
        return TAILSCALE.equals(pkg) || GBOARD.equals(pkg);
    }

    static String appName(String pkg) {
        return GBOARD.equals(pkg) ? "Gboard" : "Tailscale";
    }

    static boolean has(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Inside the space: ask for Gboard as the keyboard. Android may still want it switched on by hand. */
    static void preferGboard(Context c) {
        DevicePolicyManager dpm = c.getSystemService(DevicePolicyManager.class);
        try { dpm.setPermittedInputMethods(admin(c), null); } catch (Exception ignored) { }
        try {
            dpm.setSecureSetting(admin(c), android.provider.Settings.Secure.DEFAULT_INPUT_METHOD, GBOARD_KEYBOARD);
        } catch (Exception ignored) {
        }
    }
    /** Sent from the space to the ordinary side: "send me your copy of Tailscale". */
    static final String ACTION_REQUEST = "com.medusa.aistudio.space.REQUEST_TAILSCALE";
    /** Sent from the ordinary side into the space, carrying Tailscale's install files. */
    static final String ACTION_INSTALL = "com.medusa.aistudio.space.INSTALL_TAILSCALE";
    private static final String PREFS = "space";
    private static final long WAIT_MS = 3 * 60 * 1000;

    static ComponentName admin(Context c) {
        return new ComponentName(c, SpaceAdmin.class);
    }

    /** True for the copy of Medusa that runs inside the private space. */
    static boolean inSpace(Context c) {
        try {
            return c.getSystemService(DevicePolicyManager.class).isProfileOwnerApp(c.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    /** The other side of the phone where Medusa is also installed, or null. */
    static UserHandle otherSide(Context c) {
        try {
            List<UserHandle> all = c.getSystemService(CrossProfileApps.class).getTargetUserProfiles();
            return all.isEmpty() ? null : all.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    static final String ACTION_OPEN = "com.medusa.aistudio.space.OPEN";

    /** The home screen icon (an alias of the main screen, so that it can be hidden on its own). */
    static ComponentName launcher(Context c) {
        return new ComponentName(c.getPackageName(), "com.medusa.aistudio.Launcher");
    }

    /** On the ordinary side: open the copy inside the space. Works whether or not its icon is hidden. */
    static boolean openSpace(Context c) {
        if (otherSide(c) == null) return false;
        return sendAcross(c, new Intent(ACTION_OPEN)) || openOtherSide(c);
    }

    /** Inside the space: is its own (briefcase) icon hidden, leaving only the ordinary icon? */
    static boolean oneIcon(Context c) {
        try {
            return c.getPackageManager().getComponentEnabledSetting(launcher(c))
                    == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        } catch (Exception e) {
            return false;
        }
    }

    /** Inside the space: hide or show its own icon. Hiding needs the ordinary icon to be able to open it. */
    static boolean setOneIcon(Context c, boolean on) {
        if (on && !c.getSharedPreferences(PREFS, 0).getBoolean("links5", false)) return false;
        try {
            c.getPackageManager().setComponentEnabledSetting(launcher(c),
                    on ? android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                            : android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    android.content.pm.PackageManager.DONT_KILL_APP);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static boolean openOtherSide(Context c) {
        UserHandle other = otherSide(c);
        if (other == null) return false;
        try {
            c.getSystemService(CrossProfileApps.class)
                    .startMainActivity(launcher(c), other);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Run inside the space, by its manager. Safe to run more than once. */
    static void finishSetup(Context c) {
        DevicePolicyManager dpm = c.getSystemService(DevicePolicyManager.class);
        ComponentName admin = admin(c);
        if (!dpm.isProfileOwnerApp(c.getPackageName())) return;
        try { dpm.setProfileName(admin, "Medusa"); } catch (Exception ignored) { }
        try { dpm.setProfileEnabled(admin); } catch (Exception ignored) { }
        if (!c.getSharedPreferences(PREFS, 0).getBoolean("links2", false)) {
            try {
                // The only two messages allowed across the wall, both between Medusa's two copies.
                IntentFilter request = new IntentFilter(ACTION_REQUEST);
                request.addCategory(Intent.CATEGORY_DEFAULT);
                IntentFilter install = new IntentFilter(ACTION_INSTALL);
                install.addCategory(Intent.CATEGORY_DEFAULT);
                // Android names these flags by who may ANSWER: a request sent from the space is
                // answered on the ordinary side, so the ordinary side ("parent") is given access.
                dpm.clearCrossProfileIntentFilters(admin);
                dpm.addCrossProfileIntentFilter(admin, request, DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED);
                dpm.addCrossProfileIntentFilter(admin, install, DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT);
                c.getSharedPreferences(PREFS, 0).edit().putBoolean("links2", true).apply();
            } catch (Exception ignored) {
            }
        }
        // Sharing, both ways, when the owner chooses to: the Share menu and the file picker may
        // cross the wall, and so may copy and paste. Nothing moves unless the owner picks it.
        if (!c.getSharedPreferences(PREFS, 0).getBoolean("links4", false)) {
            try {
                int both = DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED
                        | DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT;
                for (String action : new String[] {Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE}) {
                    IntentFilter share = new IntentFilter(action);
                    share.addCategory(Intent.CATEGORY_DEFAULT);
                    share.addDataType("*/*");
                    dpm.addCrossProfileIntentFilter(admin, share, both);
                }
                // The + button in the chat: pick a file from the ordinary side of the phone.
                for (String action : new String[] {Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_PICK}) {
                    IntentFilter pick = new IntentFilter(action);
                    pick.addCategory(Intent.CATEGORY_DEFAULT);
                    pick.addCategory(Intent.CATEGORY_OPENABLE);
                    pick.addDataType("*/*");
                    dpm.addCrossProfileIntentFilter(admin, pick, DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED);
                }
                c.getSharedPreferences(PREFS, 0).edit().putBoolean("links4", true).apply();
            } catch (Exception ignored) {
            }
        }
        try { dpm.clearUserRestriction(admin, UserManager.DISALLOW_CROSS_PROFILE_COPY_PASTE); } catch (Exception ignored) { }
        try { dpm.clearUserRestriction(admin, UserManager.DISALLOW_SHARE_INTO_MANAGED_PROFILE); } catch (Exception ignored) { }

        // The ordinary Medusa icon may open this copy, so that this copy's own icon can be hidden.
        if (!c.getSharedPreferences(PREFS, 0).getBoolean("links5", false)) {
            try {
                IntentFilter open = new IntentFilter(ACTION_OPEN);
                open.addCategory(Intent.CATEGORY_DEFAULT);
                dpm.addCrossProfileIntentFilter(admin, open, DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT);
                c.getSharedPreferences(PREFS, 0).edit().putBoolean("links5", true).apply();
            } catch (Exception ignored) {
            }
        }
        // Screenshots taken in the space are passed to the ordinary side (see Screens).
        if (!c.getSharedPreferences(PREFS, 0).getBoolean("links3", false)) {
            try {
                IntentFilter shots = new IntentFilter(Screens.ACTION);
                shots.addCategory(Intent.CATEGORY_DEFAULT);
                dpm.addCrossProfileIntentFilter(admin, shots, DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED);
                c.getSharedPreferences(PREFS, 0).edit().putBoolean("links3", true).apply();
            } catch (Exception ignored) {
            }
        }
        // A new space has no web browser, and Tailscale signs in through one: its Log in button
        // did nothing. Switch on the phone's own browser inside the space. If the phone has none
        // to switch on, let web links from the space open in the browser on the ordinary side.
        if (!c.getSharedPreferences(PREFS, 0).getBoolean("browser", false)) {
            Intent web = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://login.tailscale.com/"));
            int switchedOn = 0;
            try { switchedOn = dpm.enableSystemApp(admin, web); } catch (Exception ignored) { }
            boolean canOpen = false;
            try { canOpen = !c.getPackageManager().queryIntentActivities(web, 0).isEmpty(); } catch (Exception ignored) { }
            if (switchedOn <= 0 && !canOpen) {
                try {
                    IntentFilter links = new IntentFilter(Intent.ACTION_VIEW);
                    links.addCategory(Intent.CATEGORY_DEFAULT);
                    links.addCategory(Intent.CATEGORY_BROWSABLE);
                    links.addDataScheme("https");
                    links.addDataScheme("http");
                    dpm.addCrossProfileIntentFilter(admin, links, DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED);
                } catch (Exception ignored) {
                }
            }
            c.getSharedPreferences(PREFS, 0).edit().putBoolean("browser", true).apply();
        }
        // Work profiles refuse app installs from anywhere but the Play Store until their manager
        // allows it. Tailscale is copied in from the ordinary side, so allow it; Android still
        // asks the owner to confirm the install.
        try { dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES); } catch (Exception ignored) { }
    }

    /** Removes the private space and everything in it. Run inside the space. */
    static void remove(Context c) {
        c.getSystemService(DevicePolicyManager.class).wipeData(0);
    }

    static boolean hasTailscale(Context c) {
        return has(c, TAILSCALE);
    }

    /** An allowed app's install files on this side of the phone: the main file first. */
    static List<File> appFiles(Context c, String pkg) {
        List<File> files = new ArrayList<>();
        if (!mayBring(pkg)) return files;
        try {
            ApplicationInfo app = c.getPackageManager().getApplicationInfo(pkg, 0);
            files.add(new File(app.sourceDir));
            if (app.splitSourceDirs != null) {
                for (String s : app.splitSourceDirs) files.add(new File(s));
            }
        } catch (Exception ignored) {
        }
        return files;
    }

    /**
     * Sends a message to Medusa's copy on the other side of the wall. Android hands such messages
     * over through its own forwarder, which is the entry in the list that belongs to "android".
     */
    static boolean sendAcross(Context c, Intent intent) {
        try {
            for (ResolveInfo r : c.getPackageManager().queryIntentActivities(intent, 0)) {
                if (r.activityInfo != null && "android".equals(r.activityInfo.packageName)) {
                    intent.setComponent(new ComponentName(r.activityInfo.packageName, r.activityInfo.name));
                    c.startActivity(intent);
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** The space only accepts install files for a few minutes after its owner asked for them. */
    static void expect(Context c, String pkg) {
        c.getSharedPreferences(PREFS, 0).edit().putLong("expect", System.currentTimeMillis() + WAIT_MS)
                .putString("expect_app", pkg).apply();
    }

    /** The app the owner just asked for, or null when nothing was asked for in the last few minutes. */
    static String takeExpectation(Context c) {
        long until = c.getSharedPreferences(PREFS, 0).getLong("expect", 0);
        String pkg = c.getSharedPreferences(PREFS, 0).getString("expect_app", TAILSCALE);
        c.getSharedPreferences(PREFS, 0).edit().remove("expect").remove("expect_app").apply();
        return System.currentTimeMillis() < until && mayBring(pkg) ? pkg : null;
    }

    /** Inside the space: ask Medusa's copy on the ordinary side to hand an app over. */
    static boolean bring(Context c, String pkg) {
        expect(c, pkg);
        return sendAcross(c, new Intent(ACTION_REQUEST).putExtra(EXTRA_APP, pkg));
    }
}

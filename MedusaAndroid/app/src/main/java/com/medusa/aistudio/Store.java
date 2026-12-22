package com.medusa.aistudio;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * What the app remembers: which PC it is paired with, the pairing key, and two switches.
 * The pairing key is encrypted with a key that lives in the phone's secure hardware
 * (Android Keystore), so it cannot be copied off the phone.
 */
final class Store {
    private static final String PREFS = "medusa";
    private static final String KEY_ALIAS = "medusa_pairing_key";

    private Store() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean paired(Context c) {
        return !host(c).isEmpty() && prefs(c).contains("token");
    }

    static String host(Context c) {
        return prefs(c).getString("host", "");
    }

    static String pcName(Context c) {
        return prefs(c).getString("pc", "your PC");
    }

    static void savePairing(Context c, String host, String token, String pcName) throws Exception {
        prefs(c).edit().putString("host", host).putString("token", encrypt(token))
                .putString("pc", pcName == null || pcName.isEmpty() ? "your PC" : pcName).apply();
    }

    /** The pairing key, or "" if it cannot be read (then the phone has to be paired again). */
    static String token(Context c) {
        String stored = prefs(c).getString("token", "");
        if (stored.isEmpty()) return "";
        try {
            return decrypt(stored);
        } catch (Exception e) {
            return "";
        }
    }

    static void forgetPairing(Context c) {
        prefs(c).edit().remove("host").remove("token").remove("pc").apply();
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            ks.deleteEntry(KEY_ALIAS);
        } catch (Exception ignored) {
        }
    }

    static boolean lockEnabled(Context c) {
        return prefs(c).getBoolean("lock", true);
    }

    static void setLockEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("lock", on).apply();
    }

    static boolean notifyEnabled(Context c) {
        return prefs(c).getBoolean("notify", true);
    }

    static void setNotifyEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("notify", on).apply();
    }

    static boolean askedNotifications(Context c) {
        return prefs(c).getBoolean("asked_notify", false);
    }

    static void setAskedNotifications(Context c) {
        prefs(c).edit().putBoolean("asked_notify", true).apply();
    }

    // ------------------------------------------------------------------ encryption

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry(KEY_ALIAS, null)).getSecretKey();
        }
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return gen.generateKey();
    }

    private static String encrypt(String plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = cipher.getIV();
        byte[] body = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] all = new byte[1 + iv.length + body.length];
        all[0] = (byte) iv.length;
        System.arraycopy(iv, 0, all, 1, iv.length);
        System.arraycopy(body, 0, all, 1 + iv.length, body.length);
        return Base64.encodeToString(all, Base64.NO_WRAP);
    }

    private static String decrypt(String stored) throws Exception {
        byte[] all = Base64.decode(stored, Base64.NO_WRAP);
        int ivLen = all[0];
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 1, ivLen));
        return new String(cipher.doFinal(all, 1 + ivLen, all.length - 1 - ivLen), StandardCharsets.UTF_8);
    }
}

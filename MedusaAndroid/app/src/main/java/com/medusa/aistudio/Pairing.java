package com.medusa.aistudio;

import android.net.Uri;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;

/** Pairs this phone with Medusa on the PC: swaps the one-time code for a pairing key. */
final class Pairing {
    /** Only private Tailscale addresses are accepted, so a bad code cannot point the app elsewhere. */
    private static final Pattern HOST = Pattern.compile("^[a-z0-9-]{1,63}(\\.[a-z0-9-]{1,63})*\\.ts\\.net$");

    static final class Result {
        String token = "";
        String pc = "";
        String error = "";

        boolean ok() {
            return error.isEmpty() && !token.isEmpty();
        }
    }

    private Pairing() {}

    static String cleanHost(String raw) {
        String h = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        h = h.replaceFirst("^https?://", "");
        int slash = h.indexOf('/');
        if (slash >= 0) h = h.substring(0, slash);
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h;
    }

    static boolean validHost(String host) {
        return host.length() <= 253 && HOST.matcher(host).matches();
    }

    /** Reads a scanned pairing code: medusa://pair?h=ADDRESS&c=CODE. Returns {host, code} or null. */
    static String[] parseLink(String scanned) {
        if (scanned == null) return null;
        try {
            Uri u = Uri.parse(scanned.trim());
            if (!"medusa".equals(u.getScheme()) || !"pair".equals(u.getHost())) return null;
            String host = cleanHost(u.getQueryParameter("h"));
            String code = u.getQueryParameter("c");
            code = code == null ? "" : code.replaceAll("\\D", "");
            if (!validHost(host) || code.length() != 8) return null;
            return new String[] {host, code};
        } catch (Exception e) {
            return null;
        }
    }

    /** Runs on a background thread. */
    static Result pair(String host, String code, String phoneName) {
        Result r = new Result();
        if (!validHost(host)) {
            r.error = "That does not look like your PC's private address. It ends in .ts.net.";
            return r;
        }
        HttpsURLConnection con = null;
        try {
            con = (HttpsURLConnection) new URL("https://" + host + "/lo/phone/pair").openConnection();
            con.setConnectTimeout(10000);
            con.setReadTimeout(15000);
            con.setInstanceFollowRedirects(false);
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json");
            byte[] body = new JSONObject().put("code", code).put("name", phoneName).toString()
                    .getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = con.getOutputStream()) {
                out.write(body);
            }
            int status = con.getResponseCode();
            JSONObject json = readJson(status < 400 ? con.getInputStream() : con.getErrorStream());
            if (status == 200) {
                r.token = json.optString("token");
                r.pc = json.optString("pc");
                if (r.token.isEmpty()) r.error = "Your PC answered, but pairing did not finish. Try a new code.";
            } else {
                String detail = json.optString("detail");
                r.error = detail.isEmpty() ? "Your PC refused the code (error " + status + ")." : detail;
            }
        } catch (SSLException e) {
            r.error = "The secure connection to your PC failed. In Medusa on the PC, turn Phone access off and on again.";
        } catch (Exception e) {
            r.error = "Can't reach your PC. Check that Tailscale is connected on this phone and that Medusa is open on the PC.";
        } finally {
            if (con != null) con.disconnect();
        }
        return r;
    }

    /** Asks the PC's phone keeper to start Medusa. Returns its answer (200 = accepted), or 0 when the PC cannot be reached. Background thread. */
    static int wake(String host, String token) {
        if (!validHost(host) || token == null || token.isEmpty()) return 0;
        HttpsURLConnection con = null;
        try {
            con = (HttpsURLConnection) new URL("https://" + host + "/lo/wake").openConnection();
            con.setConnectTimeout(10000);
            con.setReadTimeout(15000);
            con.setInstanceFollowRedirects(false);
            con.setRequestMethod("POST");
            con.setRequestProperty("x-medusa-device", token);
            con.setDoOutput(true);
            try (OutputStream out = con.getOutputStream()) {
                out.write("{}".getBytes(StandardCharsets.UTF_8));
            }
            return con.getResponseCode();
        } catch (Exception e) {
            return 0;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    /** True once Medusa itself answers on the PC. Background thread. */
    static boolean answering(String host) {
        HttpsURLConnection con = null;
        try {
            con = (HttpsURLConnection) new URL("https://" + host + "/lo/phone/hello").openConnection();
            con.setConnectTimeout(5000);
            con.setReadTimeout(5000);
            con.setInstanceFollowRedirects(false);
            return con.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static JSONObject readJson(InputStream in) {
        if (in == null) return new JSONObject();
        try (InputStream s = in) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = s.read(chunk)) > 0 && buf.size() < 65536) buf.write(chunk, 0, n);
            return new JSONObject(buf.toString("UTF-8"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }
}

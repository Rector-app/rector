package io.github.rector_app.patcher;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import io.github.rector_app.engine.Bundle;
import io.github.rector_app.engine.Json;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Map;

/**
 * Daily update check against the public GitHub repo; nothing else is ever contacted.
 *
 * latest.json (a release asset) has two lines:
 *   1. compact JSON: {"bundle":{"version":N,"name":"1.0","url":"…","sha256":"…","notes":"…"},
 *                     "patcher":{"version":N,"name":"1.0","url":"…","sha256":"…"}}
 *      version = major * 1000000 + minor * 1000 + test of name (1.0/1.1 were 1000/1001); the patcher's is compared with its own versionCode.
 *      Written and signed by tools/release.sh.
 *   2. base64 DER SHA256withECDSA signature of line 1's UTF-8 bytes, made with the key in
 *      ~/.config/rector/update-signing.pk8.pem (only on the maker's computer).
 * A bad signature, a 404 or no network are ignored. A newer bundle is downloaded, checked against its
 * sha256 and only then kept in filesDir/bundles/; the user gets a notification and updates from the app.
 */
public final class UpdateCheck extends JobService {
    /** The public repo: the one place its address lives (tools/release.sh reads it from here). */
    static final String REPO = "https://github.com/rector-app/rector";
    static final String URL_LATEST = REPO + "/releases/latest/download/latest.json";
    private static final String PUBLIC_KEY =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEOS680YW8SEYbhb2f7PV0kLWaWKMLYEqv3tOqudz6TIo4pjdG8AGtqSCbN9gJmygIqR77uo3WNWPpTMqJ2lzJgQ==";
    private static final int JOB = 1;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("updates", MODE_PRIVATE); }

    /** A test version (1.2.3). It never looks by itself, only with "Nu controleren": the maker's own testing would otherwise
     *  count in the number of users, which is estimated from how often latest.json is downloaded. */
    static boolean testVersion(Context c) { return PatchService.versionCode(c) % 1000 != 0; }

    /** Look for updates without being asked? */
    static boolean auto(Context c) { return !testVersion(c) && prefs(c).getBoolean("auto", true); }

    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (!auto(c)) { js.cancel(JOB); return; }
        if (js.getPendingJob(JOB) != null) return;
        js.schedule(new JobInfo.Builder(JOB, new ComponentName(c, UpdateCheck.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(24 * 60 * 60 * 1000L)
                .setPersisted(true)
                .build());
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        if (!auto(this)) { schedule(this); return false; }       // (planned by an earlier version)
        new Thread(() -> {
            try { check(this); } catch (Exception ignored) { }
            jobFinished(params, false);
        }, "update-check").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) { return false; }

    /** @return true if something newer than what's on the phone is available. Throws when offline. */
    static boolean check(Context c) throws Exception {
        byte[] raw = get(URL_LATEST, 64 * 1024);
        if (raw == null) return false;                           // no release yet
        String text = new String(raw, StandardCharsets.UTF_8).trim();
        int nl = text.indexOf('\n');
        if (nl < 0) return false;
        String payload = text.substring(0, nl).trim(), sig = text.substring(nl + 1).trim();
        if (!verify(payload.getBytes(StandardCharsets.UTF_8), Base64.decode(sig, Base64.DEFAULT))) return false;
        Map<String, Object> j = Json.object(payload);
        SharedPreferences.Editor e = prefs(c).edit();
        boolean newer = false;
        @SuppressWarnings("unchecked") Map<String, Object> p = (Map<String, Object>) j.get("patcher");
        if (p != null) {
            int v = ((Number) p.get("version")).intValue();
            e.putInt("patcherVersion", v).putString("patcherUrl", (String) p.get("url"));
            newer |= v > PatchService.versionCode(c);
        }
        @SuppressWarnings("unchecked") Map<String, Object> b = (Map<String, Object>) j.get("bundle");
        if (b != null) {
            int v = ((Number) b.get("version")).intValue();
            e.putString("notes", (String) b.get("notes"));
            if (v > Bundles.bestVersion(c)) {
                File f = Bundles.downloaded(c, v);
                byte[] zip = get((String) b.get("url"), 32 * 1024 * 1024);
                if (zip != null && hex(MessageDigest.getInstance("SHA-256").digest(zip)).equalsIgnoreCase((String) b.get("sha256"))) {
                    Bundle.open(new java.io.ByteArrayInputStream(zip));   // must parse
                    f.getParentFile().mkdirs();
                    File tmp = new File(f.getPath() + ".tmp");
                    try (OutputStream o = new FileOutputStream(tmp)) { o.write(zip); }
                    if (tmp.renameTo(f)) newer = true;
                }
            }
        }
        e.apply();
        tell(c);
        // (also one that was downloaded earlier and isn't installed yet)
        int have = Apps.rectorBundle(c);
        return newer || have >= 0 && Bundles.bestVersion(c) > have;
    }

    private static final long REMIND = 7 * 24 * 3600_000L;

    /**
     * Say what's new: to Rector (it shows "Update naar 1.3" in its menu, without ever contacting GitHub
     * itself), and in a notification: once for a new Rector or patcher, and again after a week if it
     * isn't installed by then (three times at most).
     */
    static void tell(Context c) {
        int have = Apps.rectorBundle(c), best = Bundles.bestVersion(c);
        long pv = prefs(c).getInt("patcherVersion", 0);
        boolean patcher = pv > PatchService.versionCode(c);
        if (have >= 0) {
            c.sendBroadcast(new android.content.Intent("io.github.rector_app.UPDATE_STATUS")
                    .setComponent(new ComponentName(Apps.RECTOR, "nl.magistermod.UpdateReceiver"))
                    .putExtra("bundle", best).putExtra("name", Bundle.name(best)).putExtra("patcher", patcher));
        }
        if (MainActivity.visible) return;                        // the screen shows it
        if (have >= 0 && best > have) {
            if (due(c, "rector", best)) PatchService.notify(c, c.getString(R.string.n_update), c.getString(R.string.n_update_body, Bundle.name(best)));
        } else if (patcher && due(c, "patcher", pv)) {
            PatchService.notify(c, c.getString(R.string.n_patcher), c.getString(R.string.n_patcher_body));
        }
    }

    private static boolean due(Context c, String what, long version) {
        SharedPreferences p = prefs(c);
        boolean same = p.getLong("told_" + what, 0) == version;
        int times = same ? p.getInt("times_" + what, 0) : 0;
        long now = System.currentTimeMillis();
        if (times >= 3 || same && now - p.getLong("toldAt_" + what, 0) < REMIND) return false;
        p.edit().putLong("told_" + what, version).putInt("times_" + what, times + 1).putLong("toldAt_" + what, now).apply();
        return true;
    }

    static boolean verify(byte[] data, byte[] sig) {
        try {
            PublicKey k = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.decode(PUBLIC_KEY, Base64.DEFAULT)));
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(k);
            s.update(data);
            return s.verify(sig);
        } catch (Exception e) {
            return false;
        }
    }

    /** GET with redirects (GitHub sends release assets to another host). null on 404. */
    private static byte[] get(String url, int max) throws Exception {
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(15000);
            h.setReadTimeout(15000);
            h.setInstanceFollowRedirects(false);
            h.setRequestProperty("User-Agent", "RectorPatcher");
            int code = h.getResponseCode();
            if (code >= 300 && code < 400 && h.getHeaderField("Location") != null) {
                url = new URL(new URL(url), h.getHeaderField("Location")).toString();
                h.disconnect();
                if (!url.startsWith("https://")) return null;
                continue;
            }
            if (code == 404) return null;
            if (code != 200) throw new java.io.IOException("HTTP " + code);
            try (InputStream in = h.getInputStream()) {
                byte[] b = PatchService.readAll(in);
                if (b.length > max) throw new java.io.IOException("too large");
                return b;
            } finally {
                h.disconnect();
            }
        }
        return null;
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }
}

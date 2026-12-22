package nl.magistermod;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Process;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The app's Magister session, for the background checks.
 *
 * The app keeps its accounts in files/M6Cache<device id>.json, with the access and
 * refresh token AES-encrypted (key derived from the account id, see C# Crypt). An
 * access token that is still valid is simply used. An expired one is refreshed here,
 * like the app does, and the new tokens are written back into that file.
 *
 * Refresh tokens can be used only once, so the app must never keep using an old one
 * from memory after we refreshed: the app's process may not be running while we
 * refresh (an idle one is stopped first, as Android would; when you're using the app
 * we skip the refresh), and an app start waits for a running refresh to finish
 * (Prewarm.onCreate -> waitForRefresh) before .NET reads the file.
 */
final class Accounts {
    private static final String TAG = "Rector";
    private static final String AUTHORITY = "https://accounts.magister.net";
    private static final String CLIENT = "magister-lo-app";
    private static final String SCOPES = "email offline_access openid profile magister.zen calendar.to-do.user "
        + "attendance.overview attendance.administration calendar.user lockers.administration learningmaterials.user";

    static final class Session {
        final String host, token;
        /** Whose data: yours, or (a parent's account) the child's. */
        final int personId;
        /** The app's id of the account, and the person's id on the attendance service. */
        final String account, externeId;

        Session(JSONObject acc, String token) {
            this.host = acc.optString("SchoolHost").replaceFirst("^https?://", "").replaceAll("/+$", "");
            this.token = token;
            this.account = acc.optString("Id");
            // as the app's HuidigKindPersoonId / HoofdMenuViewModel: a parent's account holds the child in Kind
            JSONObject kind = acc.optJSONObject("Kind");
            boolean child = kind != null && kind.optInt("PersoonId") > 0;
            this.personId = child ? kind.optInt("PersoonId") : acc.optInt("PersonId");
            String x = child ? kind.optString("ExterneId", "") : acc.optString("ExternePersoonId", "");
            this.externeId = x.startsWith("00000000-") ? "" : x;
        }

        /** GET as text. "Too many requests" is tried again twice, after the wait the server asks for. */
        private String text(String path, boolean auth) throws Exception {
            for (int tries = 0; ; tries++) {
                HttpURLConnection c = open(path);
                if (auth) c.setRequestProperty("Authorization", "Bearer " + token);
                int code = c.getResponseCode();
                if (code == 429 && tries < 2) {
                    long wait = 2000L << tries;
                    try { wait = Math.max(500, Math.min(10_000, Long.parseLong(c.getHeaderField("Retry-After").trim()) * 1000)); } catch (Throwable ignored) { }
                    c.disconnect();
                    SystemClock.sleep(wait);
                    continue;
                }
                if (code / 100 != 2) { Log.i(TAG, "HTTP " + code + " for " + path); throw new HttpError(code, null); }
                String body = readAll(c.getInputStream());
                // the user switched accounts meanwhile: this answer must not end up in the other one's pages or files
                String now = active;
                if (now != null && !now.equalsIgnoreCase(account)) throw new Exception("account switched");
                return body;
            }
        }

        JSONObject get(String path) throws Exception {
            return new JSONObject(text("/api" + path, false));
        }

        /** GET on Magister's attendance service (Afwezigheid's Meldingen, Maatregelen): the app's token goes there too. */
        String attendance(String path) throws Exception {
            return text("https://attendance.magister.net/api/v2" + path, true);
        }

        /** GET an absolute path on the school's host ("/api/…", as in the API's links). */
        JSONObject getPath(String path) throws Exception {
            if (path.startsWith("/api/")) return get(path.substring(4));
            return new JSONObject(text(path, false));
        }

        /** PUT / PATCH / DELETE with an optional JSON body; returns the status code. */
        int send(String method, String path, String json) throws Exception {
            HttpURLConnection c = open(path);
            try {
                c.setRequestMethod(method);                 // Android's HttpURLConnection (OkHttp) knows PATCH
            } catch (java.net.ProtocolException e) {
                java.lang.reflect.Field f = HttpURLConnection.class.getDeclaredField("method");
                f.setAccessible(true);
                f.set(c, method);
            }
            if (json != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream o = c.getOutputStream()) { o.write(json.getBytes(StandardCharsets.UTF_8)); }
            }
            int code = c.getResponseCode();
            try {
                String body = readAll(code / 100 == 2 ? c.getInputStream() : c.getErrorStream());
                if (code / 100 != 2) Log.i(TAG, method + " " + path + ": HTTP " + code + " " + body.substring(0, Math.min(300, body.length())));
            } catch (Throwable ignored) { }
            return code;
        }

        /**
         * POST / PUT / DELETE with an optional JSON body; the answer as JSON (empty when the
         * server sends none). Throws on anything but 2xx, with the server's message if any.
         */
        JSONObject call(String method, String path, String json) throws Exception {
            HttpURLConnection c = open(path);
            c.setRequestMethod(method);
            if (json != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream o = c.getOutputStream()) { o.write(json.getBytes(StandardCharsets.UTF_8)); }
            }
            int code = c.getResponseCode();
            String body = "";
            try { InputStream in = code / 100 == 2 ? c.getInputStream() : c.getErrorStream(); if (in != null) body = readAll(in); }
            catch (Throwable ignored) { }
            if (code / 100 != 2) {
                Log.i(TAG, method + " " + path + ": HTTP " + code + " " + body.substring(0, Math.min(400, body.length())));
                String msg = null;
                try {
                    JSONObject e = new JSONObject(body);
                    msg = e.optString("omschrijving", e.optString("Message", e.optString("message", null)));
                    JSONArray m = e.optJSONArray("meldingen");
                    if (m != null && m.length() > 0 && m.optJSONObject(0) != null) msg = m.optJSONObject(0).optString("omschrijving", msg);
                } catch (Throwable ignored) { }
                throw new HttpError(code, msg);
            }
            body = body.trim();
            return body.startsWith("{") ? new JSONObject(body) : new JSONObject();
        }

        /** Upload to a storage address (as handed out by the server): PUT, without our login token. */
        static void putBlob(String url, InputStream in, long length, String type, java.util.function.LongConsumer progress) throws Exception {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            if (length >= 0) c.setFixedLengthStreamingMode(length); else c.setChunkedStreamingMode(64 * 1024);
            c.setRequestProperty("Content-Type", type == null ? "application/octet-stream" : type);
            c.setRequestProperty("x-ms-blob-type", "BlockBlob");
            if (type != null) c.setRequestProperty("x-ms-blob-content-type", type);
            try (OutputStream o = c.getOutputStream()) {
                byte[] buf = new byte[64 * 1024];
                long done = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    o.write(buf, 0, n);
                    done += n;
                    if (progress != null) progress.accept(done);
                }
            }
            int code = c.getResponseCode();
            if (code / 100 != 2) throw new HttpError(code, null);
        }

        /**
         * Download a file to {@code target}. A redirect (to the file storage) is followed
         * without the login token, which belongs only to the school's host.
         */
        void download(String path, File target, java.util.function.LongConsumer progress) throws Exception {
            HttpURLConnection c = open(path);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "*/*");
            int code = c.getResponseCode();
            for (int hops = 0; code / 100 == 3 && hops < 5; hops++) {
                String loc = c.getHeaderField("Location");
                if (loc == null) break;
                URL next = new URL(c.getURL(), loc);
                c = (HttpURLConnection) next.openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setInstanceFollowRedirects(false);
                if (next.getHost().equalsIgnoreCase(host)) c.setRequestProperty("Authorization", "Bearer " + token);
                code = c.getResponseCode();
            }
            if (code / 100 != 2) throw new HttpError(code, null);
            File tmp = new File(target.getParentFile(), target.getName() + ".part");
            target.getParentFile().mkdirs();
            try (InputStream in = c.getInputStream(); java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                long done = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    done += n;
                    if (progress != null) progress.accept(done);
                }
            }
            if (!tmp.renameTo(target)) throw new Exception("rename " + target);
        }

        /** Where a link leads (its redirect target), without following it; null if it doesn't redirect. */
        String redirect(String path) throws Exception {
            HttpURLConnection c = open(path);
            c.setInstanceFollowRedirects(false);
            int code = c.getResponseCode();
            return code / 100 == 3 ? new URL(c.getURL(), c.getHeaderField("Location")).toString() : null;
        }

        /** GET as bytes (a photo), at most max. */
        byte[] bytes(String path, int max) throws Exception {
            HttpURLConnection c = open(path);
            c.setRequestProperty("Accept", "*/*");
            int code = c.getResponseCode();
            if (code / 100 != 2) throw new HttpError(code, null);
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0; ) { o.write(buf, 0, n); if (o.size() > max) throw new Exception("too large"); }
            }
            return o.toByteArray();
        }

        private HttpURLConnection open(String path) throws Exception {
            URL u = path.startsWith("http") ? new URL(path) : new URL("https://" + host + path);
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            if (u.getHost().equalsIgnoreCase(host)) c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Accept", "application/json");
            return c;
        }
    }

    /** A request the server refused: its status code and (if it said) why. */
    static final class HttpError extends Exception {
        final int code;
        final String reason;
        HttpError(int code, String reason) { super("HTTP " + code + (reason != null ? ": " + reason : "")); this.code = code; this.reason = reason; }
    }

    /** No usable login right now; why: LOGIN (log in again), OFFLINE, BUSY (the app is busy with it) or SERVER. */
    static final class NoSession extends Exception {
        static final int BUSY = 0, LOGIN = 1, OFFLINE = 2, SERVER = 3;
        final int why;
        NoSession(int why) { super("no session"); this.why = why; }
    }

    private static volatile int why = NoSession.BUSY;

    private static int whyOf(Throwable t) {
        if (t instanceof HttpError) { int c = ((HttpError) t).code; return c == 400 || c == 401 ? NoSession.LOGIN : NoSession.SERVER; }
        return t instanceof java.net.SocketTimeoutException ? NoSession.SERVER : t instanceof java.io.IOException ? NoSession.OFFLINE : NoSession.BUSY;
    }

    /** fresh(), or an exception that says why there is none. */
    static Session require(Context c) throws NoSession {
        why = NoSession.BUSY;
        Session s = fresh(c);
        if (s == null) throw new NoSession(why);
        return s;
    }

    /** What went wrong, for on the screen. */
    static String problem(Throwable t) {
        if (t instanceof NoSession) switch (((NoSession) t).why) {
            case NoSession.LOGIN: return "Je inlog is verlopen";
            case NoSession.OFFLINE: return "Geen verbinding";
            case NoSession.SERVER: return "Magister reageert niet";
            default: return "Inloggen duurt langer dan normaal";
        }
        if (t instanceof HttpError) {
            int c = ((HttpError) t).code;
            return c == 429 ? "Magister is even te druk" : c == 401 ? "Je inlog is verlopen" : c == 403 ? "Magister geeft hier geen toegang toe"
                : c >= 500 ? "Magister heeft een storing" : "Magister gaf een fout (" + c + ")";
        }
        if (t instanceof java.net.SocketTimeoutException) return "Magister reageert niet";
        if (t instanceof java.io.IOException) return "Geen verbinding";
        return "Laden lukte niet";
    }

    // ---------------------------------------------------------------- which account

    /** The app's id of the chosen account as last seen by follow(); null: not known (yet). */
    private static volatile String active;

    /** The account chosen in the app (its setting UserAccountId): "" if none, null if it can't be read. */
    @SuppressWarnings("deprecation")
    static String chosenId(Context c) {
        try {
            // MULTI_PROCESS: the background process reads the file again when the app changed it
            String id = c.getSharedPreferences(c.getPackageName() + "_preferences", Context.MODE_MULTI_PROCESS).getString("UserAccountId", null);
            return id == null ? null : id.startsWith("00000000-0000-0000") ? "" : id;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Notice another account being chosen (after every layout pass, at app start and in the
     * background check): what we kept of the one before goes away, so pages, widgets and
     * notifications never mix accounts. True if it changed.
     */
    static boolean follow(Context c) {
        String id = chosenId(c);
        if (id == null || id.isEmpty() || id.equalsIgnoreCase(active)) return false;
        boolean changed = false;
        try {
            String before = Store.read(c, "account.json").optString("id", "");
            if (before.isEmpty()) {
                // first time: versions before this always used the first account
                File f = accountsFile(c);
                JSONObject first = f == null ? null : firstAccount(new JSONObject(readAll(new FileInputStream(f))));
                changed = first != null && !id.equalsIgnoreCase(first.optString("Id"));
            } else changed = !before.equalsIgnoreCase(id);
            if (changed) { Store.clearAccount(c); Log.i(TAG, "another account: cleared what was kept"); }
            if (!before.equalsIgnoreCase(id)) Store.write(c, "account.json", new JSONObject().put("id", id));
        } catch (Throwable t) {
            Log.w(TAG, "account: " + t);
        }
        active = id;
        return changed;
    }

    /** The chosen account if it's logged in, else null. (Without a readable setting: the first logged-in one.) */
    private static JSONObject chosen(Context c, JSONObject root) {
        String id = chosenId(c);
        if (id == null) return firstAccount(root);
        JSONArray accs = root.optJSONArray("UserAccounts");
        for (int i = 0; accs != null && i < accs.length(); i++) {
            JSONObject a = accs.optJSONObject(i);
            if (a != null && id.equalsIgnoreCase(a.optString("Id"))) return a.isNull("NFYER") || a.isNull("NFYEA") ? null : a;
        }
        return null;
    }

    /** The logged-in account's own fields from the app's accounts file (UuId, PersonId, …), or null. */
    static JSONObject account(Context c) {
        try {
            File f = accountsFile(c);
            if (f == null) return null;
            return chosen(c, new JSONObject(readAll(new FileInputStream(f))));
        } catch (Throwable t) {
            Log.w(TAG, "account: " + t);
        }
        return null;
    }

    private static File lockFile(Context c) { return new File(Store.dir(c), "token.lock"); }

    /*
     * The token lock, held for a refresh: across processes (a file lock) and between this
     * process's threads (a file lock can't be taken twice in one process: that throws).
     * Never waits forever: a refresh hanging on a bad network used to keep every page (and
     * the app's start, waitForRefresh) waiting for it.
     */
    private static final java.util.concurrent.locks.ReentrantLock LOCAL = new java.util.concurrent.locks.ReentrantLock();

    static final class Held implements AutoCloseable {
        private final RandomAccessFile raf;
        private final FileLock lock;
        Held(RandomAccessFile raf, FileLock lock) { this.raf = raf; this.lock = lock; }
        @Override public void close() {
            try { lock.release(); } catch (Throwable ignored) { }
            try { raf.close(); } catch (Throwable ignored) { }
            LOCAL.unlock();
        }
    }

    /** The token lock, or null if it couldn't be had within ms. */
    private static Held hold(Context c, long ms) {
        long until = SystemClock.uptimeMillis() + ms;
        try {
            if (!LOCAL.tryLock(ms, java.util.concurrent.TimeUnit.MILLISECONDS)) return null;
        } catch (InterruptedException e) {
            return null;
        }
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(lockFile(c), "rw");
            FileChannel ch = raf.getChannel();
            while (true) {
                FileLock l = null;
                try { l = ch.tryLock(); } catch (java.nio.channels.OverlappingFileLockException ignored) { }
                if (l != null) return new Held(raf, l);
                if (SystemClock.uptimeMillis() > until) break;
                SystemClock.sleep(100);
            }
        } catch (Throwable t) {
            Log.w(TAG, "token lock: " + t);
        }
        try { if (raf != null) raf.close(); } catch (Throwable ignored) { }
        LOCAL.unlock();
        return null;
    }

    /** App start (main process, before .NET): wait while the background process refreshes. */
    static void waitForRefresh(Context c) {
        try (RandomAccessFile raf = new RandomAccessFile(lockFile(c), "rw"); FileChannel ch = raf.getChannel()) {
            long until = SystemClock.uptimeMillis() + 6000;
            while (SystemClock.uptimeMillis() < until) {
                FileLock l = ch.tryLock();
                if (l != null) { l.release(); return; }
                SystemClock.sleep(50);
            }
            Log.w(TAG, "token refresh still busy; starting anyway");
        } catch (Throwable t) {
            Log.w(TAG, "waitForRefresh", t);
        }
    }

    /**
     * The session as the app has it right now, never refreshing: for use in the app's own
     * process (obtain() could stop that process). Null when the access token has expired;
     * the app refreshes it itself on its next request.
     */
    static Session current(Context c) {
        try {
            File f = accountsFile(c);
            if (f == null) return null;
            JSONObject a = chosen(c, new JSONObject(readAll(new FileInputStream(f))));
            if (a == null) return null;
            if (expiry(c, a) - System.currentTimeMillis() < 30_000) {
                // we may have refreshed for the app (fresh()) before it saved the new tokens
                JSONObject rec = record(c, decrypt(a.getString("NFYER"), a.getString("Id")), a.getString("Id"));
                if (rec != null && rec.optLong("exp") - System.currentTimeMillis() > 30_000) return new Session(a, rec.getString("at"));
                return null;
            }
            return new Session(a, decrypt(a.getString("NFYEA"), a.getString("Id")));
        } catch (Throwable t) {
            Log.w(TAG, "current session: " + t);
        }
        return null;
    }

    /**
     * For our pages in the app's own process: a valid session, refreshing the tokens when
     * they've expired (network: not on the main thread).
     *
     * The app keeps its refresh token in memory, and a refresh token works only once. So
     * when we refresh, we hand the answer to the app the way it hands answers to itself: its
     * TokenState preference ({RefreshToken, Response}). When it next refreshes with that same
     * old token, TokenRefresher.Refresh returns the stored Response instead of asking the
     * server, and the app carries on with the new tokens. We also keep the new tokens
     * ourselves (record()), since the app may write its old ones back into its file before
     * it has used them; then nobody (also not the background checks) uses the old ones again.
     */
    static Session fresh(Context c) {
        Session s = current(c);
        if (s != null) return s;
        if (Bg.process().contains(":")) return null;          // not in the app's own process
        try (Held ignored = hold(c, 12_000)) {
            if (ignored == null) { Log.w(TAG, "session: token lock busy, giving up for now"); return null; }
            File f = accountsFile(c);
            if (f == null) return null;
            JSONObject acc = chosen(c, new JSONObject(readAll(new FileInputStream(f))));
            if (acc == null) { why = NoSession.LOGIN; return null; }
            String id = acc.getString("Id");
            String at = decrypt(acc.getString("NFYEA"), id), rt = decrypt(acc.getString("NFYER"), id);
            if (expiry(c, acc) - System.currentTimeMillis() > 30_000) return new Session(acc, at);

            // refreshed by us before, and the app hasn't taken it over yet
            JSONObject rec = record(c, rt, id);
            if (rec != null) {
                if (rec.optLong("exp") - System.currentTimeMillis() > 30_000) return new Session(acc, rec.getString("at"));
                Log.i(TAG, "session: our refreshed token expired too, waiting for the app");
                return null;                      // a second refresh would leave the app two tokens behind
            }
            if (parseDate(acc.optString("IAMRefreshTokenExpiryDate", "")) < System.currentTimeMillis()) { why = NoSession.LOGIN; return null; }

            android.content.SharedPreferences sp = c.getSharedPreferences(c.getPackageName() + "_preferences", Context.MODE_PRIVATE);
            JSONObject state = new JSONObject(sp.getString("TokenState", "{}"));
            if (rt.equals(state.optString("RefreshToken")) && state.isNull("Response")
                && state.optString("ExceptionMessage", "").isEmpty() && !state.optBoolean("IsInvalidToken")) {
                // the app is refreshing right now: wait for it to save the new tokens
                for (int i = 0; i < 40; i++) {
                    SystemClock.sleep(200);
                    Session now = current(c);
                    if (now != null) return now;
                }
                return null;
            }
            if (state.optBoolean("IsInvalidToken") && rt.equals(state.optString("RefreshToken"))) { why = NoSession.LOGIN; return null; }

            // ours to do: say so first (as the app does), then refresh
            sp.edit().putString("TokenState", new JSONObject().put("RefreshToken", rt).put("IsPersisted", false)
                .put("IsLogged", false).put("IsInvalidToken", false).toString()).commit();
            JSONObject tok;
            try {
                tok = refresh(rt, at);
            } catch (Throwable t) {
                sp.edit().putString("TokenState", new JSONObject().put("RefreshToken", rt).put("ExceptionMessage", String.valueOf(t.getMessage()))
                    .put("IsPersisted", false).put("IsLogged", false).put("IsInvalidToken", false).toString()).commit();
                throw t;
            }
            JSONObject resp = new JSONObject();
            for (java.util.Iterator<String> it = tok.keys(); it.hasNext(); ) {
                String k = it.next();
                resp.put(k, String.valueOf(tok.get(k)));
            }
            String nat = tok.getString("access_token"), nrt = tok.optString("refresh_token", rt);
            int expiresIn = tok.optInt("expires_in", 3600);
            resp.put("refresh_token", nrt);
            sp.edit().putString("TokenState", new JSONObject().put("RefreshToken", rt).put("Response", resp)
                .put("IsPersisted", false).put("IsLogged", false).put("IsInvalidToken", false).toString()).commit();
            long exp = System.currentTimeMillis() + expiresIn * 1000L;
            Store.write(c, TOKENS, new JSONObject().put("from", hash(rt)).put("id", id).put("at", encrypt(nat, id)).put("rt", encrypt(nrt, id)).put("exp", exp).put("for", hash(nat)));
            Log.i(TAG, "session: tokens refreshed for the app");
            return new Session(acc, nat);
        } catch (Throwable t) {
            why = whyOf(t);
            Log.w(TAG, "session: " + t);
            return null;
        }
    }

    /** Our own record of a refresh (files/mmplus/tokens.json): used while the accounts file still has the old token. */
    static final String TOKENS = "tokens.json";

    private static JSONObject record(Context c, String fileRefreshToken, String accountId) {
        try {
            JSONObject r = Store.read(c, TOKENS);
            if (!hash(fileRefreshToken).equals(r.optString("from"))) return null;
            // a parent's accounts (one per child) share their tokens: the record may be another one's
            String id = r.optString("id", accountId);
            return new JSONObject().put("at", decrypt(r.getString("at"), id)).put("rt", decrypt(r.getString("rt"), id))
                .put("exp", r.optLong("exp"));
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * When the access token in the accounts file really expires. The app counts from the moment it takes
     * over a token that we refreshed (fresh()), which can be a good while later.
     */
    private static long expiry(Context c, JSONObject a) {
        long exp = parseDate(a.optString("IAMAccessTokenExpiryDate"));
        try {
            JSONObject r = Store.read(c, TOKENS);
            if (r.has("for") && r.optString("for").equals(hash(decrypt(a.getString("NFYEA"), a.getString("Id"))))) exp = Math.min(exp, r.optLong("exp", exp));
        } catch (Throwable ignored) { }
        return exp;
    }

    private static String hash(String s) throws Exception {
        byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(d, Base64.NO_WRAP);
    }

    private static JSONObject firstAccount(JSONObject root) {
        JSONArray accs = root.optJSONArray("UserAccounts");
        for (int i = 0; accs != null && i < accs.length(); i++) {
            JSONObject a = accs.optJSONObject(i);
            if (a != null && !a.isNull("NFYER") && !a.isNull("NFYEA")) return a;
        }
        return null;
    }

    /** A valid session, refreshing the tokens if needed; null if not possible now. */
    static Session obtain(Context c) {
        try (Held ignored = hold(c, 30_000)) {
            if (ignored == null) { Log.w(TAG, "check: token lock busy"); return null; }
            File f = accountsFile(c);
            if (f == null) { Log.i(TAG, "check: no accounts file"); return null; }
            JSONObject root = new JSONObject(readAll(new FileInputStream(f)));
            JSONArray accs = root.optJSONArray("UserAccounts");
            JSONObject acc = chosen(c, root);
            if (acc == null) { Log.i(TAG, "check: not logged in"); return null; }
            String at = decrypt(acc.getString("NFYEA"), acc.getString("Id"));
            String rt = decrypt(acc.getString("NFYER"), acc.getString("Id"));
            long exp = expiry(c, acc);
            JSONObject rec = record(c, rt, acc.getString("Id"));
            final String fileRt = rt;
            if (rec != null) {                    // refreshed in the app (fresh()): the old token is spent
                at = rec.getString("at");
                rt = rec.getString("rt");
                exp = rec.optLong("exp");
            }
            if (exp - System.currentTimeMillis() > 120_000) return new Session(acc, at);

            if (parseDate(acc.optString("IAMRefreshTokenExpiryDate", "")) < System.currentTimeMillis()) {
                Log.i(TAG, "check: refresh token expired");
                return null;
            }
            if (!stopIdleApp(c)) { Log.i(TAG, "check: app in use, no refresh"); return null; }

            JSONObject tok = refresh(rt, at);
            String nat = tok.getString("access_token"), nrt = tok.optString("refresh_token", rt);
            int expiresIn = tok.optInt("expires_in", 3600);
            String expiry = Instant.ofEpochMilli(System.currentTimeMillis() + expiresIn * 1000L).toString();
            // as the app does (UpdateIAMPropertiesFromRefresh): else checks stop after 30 days without opening it
            String rtExpiry = tok.has("refresh_token") ? Instant.now().plus(30, java.time.temporal.ChronoUnit.DAYS).toString() : null;
            // every account of this login (the app keeps them in step: SaveTokensToVerwanteAccounts)
            for (int i = 0; i < accs.length(); i++) {
                JSONObject a = accs.optJSONObject(i);
                if (a == null || a.isNull("NFYER")) continue;
                String id = a.getString("Id");
                String art;
                try { art = decrypt(a.getString("NFYER"), id); } catch (Throwable t) { continue; }
                if (!art.equals(fileRt)) continue;
                a.put("NFYEA", encrypt(nat, id));
                a.put("NFYER", encrypt(nrt, id));
                a.put("IAMTokenExpiresIn", expiresIn);
                a.put("IAMAccessTokenExpiryDate", expiry);
                if (rtExpiry != null) a.put("IAMRefreshTokenExpiryDate", rtExpiry);
            }
            Store.writeFile(f, root.toString());
            Log.i(TAG, "check: tokens refreshed");
            return new Session(acc, nat);
        } catch (Throwable t) {
            Log.w(TAG, "check: session: " + t, t);
            return null;
        }
    }

    /** When you last left the app, and whether something was being written: {t, writing}. */
    static final String LEFT = "left.json";

    /** Stop the app's main process if it runs but isn't visible; false if it is in use. */
    private static boolean stopIdleApp(Context c) {
        ActivityManager am = c.getSystemService(ActivityManager.class);
        if (am == null || am.getRunningAppProcesses() == null) return true;
        for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses()) {
            if (!c.getPackageName().equals(p.processName)) continue;
            if (p.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) return false;
            // just left, or left with something half-written (Sidebar.onActivityStopped): stopping it would lose that
            JSONObject left = Store.read(c, LEFT);
            long ago = System.currentTimeMillis() - left.optLong("t");
            if (ago >= 0 && ago < (left.optBoolean("writing") ? 3 * 3_600_000L : 10 * 60_000L)) return false;
            Log.i(TAG, "check: stopping idle app process " + p.pid + " for the token refresh");
            Process.killProcess(p.pid);
            for (int i = 0; i < 40 && new File("/proc/" + p.pid).exists(); i++) SystemClock.sleep(50);
        }
        return true;
    }

    private static volatile String tokenEndpoint;

    private static JSONObject refresh(String refreshToken, String accessToken) throws Exception {
        String endpoint = tokenEndpoint;
        if (endpoint == null) {
            HttpURLConnection d = (HttpURLConnection) new URL(AUTHORITY + "/.well-known/openid-configuration").openConnection();
            d.setConnectTimeout(15000);                     // (this had no timeout: on a bad network it could hang for ever)
            d.setReadTimeout(20000);
            endpoint = tokenEndpoint = new JSONObject(readAll(d.getInputStream())).getString("token_endpoint");
        }
        String client = CLIENT;
        try {
            String[] parts = accessToken.split("\\.");
            JSONObject claims = new JSONObject(new String(Base64.decode(parts[1], Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING), StandardCharsets.UTF_8));
            client = claims.optString("client_id", CLIENT);
        } catch (Throwable ignored) { }
        String body = "refresh_token=" + enc(refreshToken) + "&client_id=" + enc(client)
            + "&grant_type=refresh_token&scope=" + enc(SCOPES);
        HttpURLConnection h = (HttpURLConnection) new URL(endpoint).openConnection();
        h.setConnectTimeout(15000);
        h.setReadTimeout(20000);
        h.setDoOutput(true);
        h.setRequestMethod("POST");
        h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try (OutputStream o = h.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
        int code = h.getResponseCode();
        if (code / 100 != 2) {
            String err = h.getErrorStream() != null ? readAll(h.getErrorStream()) : "";
            Log.i(TAG, "token refresh HTTP " + code + " " + err);
            throw new HttpError(code, null);
        }
        return new JSONObject(readAll(h.getInputStream()));
    }

    // ---------------------------------------------------------------- the accounts file

    static File accountsFile(Context c) {
        File best = null;
        File[] dirs = { c.getFilesDir(), c.getFilesDir().getParentFile(), new File(c.getFilesDir(), ".config") };
        for (File d : dirs) {
            File[] fs = d == null ? null : d.listFiles();
            if (fs == null) continue;
            for (File f : fs) {
                String n = f.getName();
                if (!f.isFile() || !n.startsWith("M6Cache") || !n.endsWith(".json")) continue;
                try {
                    String s = readAll(new FileInputStream(f));
                    if (!s.contains("\"UserAccounts\"") || !s.contains("NFYER")) continue;
                } catch (Throwable t) { continue; }
                if (best == null || f.lastModified() > best.lastModified()) best = f;
            }
        }
        return best;
    }

    /** C# Crypt.CreateDeviceSalt: 16 bytes from the UTF-16 bytes of the id's hex digits. */
    private static SecretKeySpec key(String guid) {
        byte[] b = guid.replace("{", "").replace("-", "").getBytes(StandardCharsets.UTF_16LE);
        return new SecretKeySpec(Arrays.copyOfRange(b, 3, 19), "AES");
    }

    static String decrypt(String b64, String guid) throws Exception {
        byte[] all = Base64.decode(b64, Base64.DEFAULT);
        Cipher ci = Cipher.getInstance("AES/CBC/PKCS5Padding");
        ci.init(Cipher.DECRYPT_MODE, key(guid), new IvParameterSpec(all, 0, 16));
        return new String(ci.doFinal(all, 16, all.length - 16), StandardCharsets.UTF_8);
    }

    static String encrypt(String text, String guid) throws Exception {
        Cipher ci = Cipher.getInstance("AES/CBC/PKCS5Padding");
        ci.init(Cipher.ENCRYPT_MODE, key(guid));
        byte[] iv = ci.getIV(), ct = ci.doFinal(text.getBytes(StandardCharsets.UTF_8));
        byte[] all = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, all, 0, iv.length);
        System.arraycopy(ct, 0, all, iv.length, ct.length);
        return Base64.encodeToString(all, Base64.NO_WRAP);
    }

    /** Newtonsoft DateTime ("…Z", or without zone for UTC values); 0 if unreadable. */
    static long parseDate(String s) {
        if (s == null || s.isEmpty()) return 0;
        try { return Instant.parse(s).toEpochMilli(); } catch (Throwable ignored) { }
        try { return java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli(); } catch (Throwable ignored) { }
        try { return LocalDateTime.parse(s).toInstant(ZoneOffset.UTC).toEpochMilli(); } catch (Throwable ignored) { }
        return s.startsWith("9999") ? Long.MAX_VALUE : 0;
    }

    private static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }

    static String readAll(InputStream in) throws Exception {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            for (int n; (n = r.read(buf)) > 0; ) sb.append(buf, 0, n);
            return sb.toString();
        }
    }

    private Accounts() { }
}

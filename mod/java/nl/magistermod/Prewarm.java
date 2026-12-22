package nl.magistermod;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * Starts a hidden WebView with the agenda page as early as possible: content
 * providers are created before Application.onCreate, i.e. before Magister's ~2 s of
 * .NET startup. While that runs, Chromium boots, the page's service worker starts
 * and connections to app./calendar.magister.net are opened, so the real agenda page
 * (created after the first screen) finds them ready.
 *
 * The hidden page never gets a token (no native bridge), so the calendar sends no
 * API requests; the service worker asks the requesting page for tokens, so it can't
 * affect the real page either. It is destroyed as soon as the real page starts.
 */
public final class Prewarm extends ContentProvider {
    static final String PREFS = "magisterplus";
    static final String KEY_URL = "prewarmUrl", KEY_UA = "prewarmUa";
    private static final long MAX_LIFETIME_MS = 20000;
    private static WebView warm;

    @Override
    public boolean onCreate() {
        try {
            Context ctx = getContext();
            // a background token refresh must finish before .NET reads the accounts file
            Accounts.waitForRefresh(ctx);
            Sidebar.init(ctx);
            Checker.ensure(ctx);
            new Thread(() -> {
                try { Inject.prepare(ctx); Abbr.jsMap(ctx); } catch (Throwable t) { Log.w("Rector", "prepare", t); }
            }, "mm-prepare").start();
            SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String url = p.getString(KEY_URL, null);
            if (url == null) return true;
            long t0 = System.nanoTime();
            WebView w = new WebView(ctx.getApplicationContext());
            WebSettings s = w.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            String ua = p.getString(KEY_UA, null);
            if (ua != null) s.setUserAgentString(ua);
            w.setWebViewClient(new WebViewClient());
            w.loadUrl(url);
            warm = w;
            new Handler(Looper.getMainLooper()).postDelayed(Prewarm::release, MAX_LIFETIME_MS);
            Log.i("Rector", "prewarm started in " + (System.nanoTime() - t0) / 1000000 + " ms");
        } catch (Throwable t) {
            Log.w("Rector", "prewarm failed", t);
        }
        return true;
    }

    /** Called when the real agenda page starts (main thread). */
    static void release() {
        WebView w = warm;
        if (w == null) return;
        warm = null;
        try {
            w.stopLoading();
            w.destroy();
            Log.i("Rector", "prewarm released");
        } catch (Throwable ignored) { }
    }

    /** Remember the agenda page so the next launch can prewarm it. */
    static void remember(WebView view, String url) {
        try {
            if (!url.contains("module=")) return;
            Context ctx = view.getContext();
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_URL, url)
                .putString(KEY_UA, view.getSettings().getUserAgentString())
                .apply();
        } catch (Throwable ignored) { }
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}

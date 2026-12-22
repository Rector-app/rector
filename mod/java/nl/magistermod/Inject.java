package nl.magistermod;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * Hooked into HybridWebViewClient (smali): injects Rector scripts into the
 * web modules (app.magister.net/web-in-app/...).
 *  - onPageStarted: early.js (token bridge functions, so loading never waits for
 *    onPageFinished) and the calendar script, as early as possible
 *  - onPageFinished: both again as a fallback (they are idempotent)
 *  - shouldOverrideUrlLoading: links into the app itself (…magister.net/redirect.html,
 *    e.g. the arrow of a lesson's task) go straight to our own activity
 */
public final class Inject {
    private static String earlyJs, calendarJs, pagesJs, recolourJs;
    private static boolean debuggingEnabled;

    public static void onPageStarted(WebView view, String url) {
        if (appContext == null && view != null) appContext = view.getContext().getApplicationContext();
        if (!debuggingEnabled) {
            // the APK isn't debuggable (that slows startup a lot); keep WebView devtools anyway
            if (BuildFlags.DEVTOOLS) try { WebView.setWebContentsDebuggingEnabled(true); } catch (Throwable ignored) { }
            debuggingEnabled = true;
        }
        if (url != null && url.contains("/web-in-app/")) {
            Prewarm.release();            // the real page is here; stop the hidden one
            Prewarm.remember(view, url);  // and warm this page up on the next launch
            BackHandler.track(view);      // back closes the page's popups first
        }
        zoom(view);
        inject(view, url);
    }

    private static final int ZOOM_TAG = 0x7f0d1e02;

    /**
     * The web pages with a large display size: the page drawn smaller (a page scale, as a
     * browser zooms out), so the agenda gets the columns it has at the standard size; text
     * zoom from the font size, damped like our pages (Scale).
     */
    static void zoom(WebView view) {
        if (view == null) return;
        try {
            // Android's own zoom is the font size (115% -> 115)
            int z = Math.round(view.getResources().getConfiguration().fontScale * 100);
            int to = Scale.textZoom(view.getContext(), z);
            float s = Scale.webScale(view.getContext());
            if (view.getSettings().getTextZoom() != to) {
                view.getSettings().setTextZoom(to);
                android.util.Log.i("Rector", "text zoom " + z + " -> " + to + ", page scale " + s);
            }
            boolean scaled = s < 0.99f;
            if (scaled || view.getTag(ZOOM_TAG) != null) {
                view.getSettings().setUseWideViewPort(scaled);
                view.evaluateJavascript(viewportJs(scaled ? s : 1f), null);
                view.setTag(ZOOM_TAG, scaled ? Boolean.TRUE : null);
            }
        } catch (Throwable ignored) { }
    }

    private static String lastConfig;
    private static int lastNight = -1;

    /** After a layout pass: the display or font size changed while the app runs -> the web pages again. */
    static void configChanged(android.content.Context c) {
        android.content.res.Configuration cf = c.getResources().getConfiguration();
        int night = cf.uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        if (night != lastNight) {                   // "Echt zwart" is only for dark mode
            if (lastNight >= 0) pushTheme(c);
            lastNight = night;
        }
        String k = c.getResources().getDisplayMetrics().density + "/" + cf.fontScale;
        if (k.equals(lastConfig)) return;
        boolean first = lastConfig == null;
        lastConfig = k;
        if (!first) BackHandler.eachWebView(Inject::zoom);
    }

    /** Sets the page's viewport to this scale (now, or as soon as its meta tag is there). */
    private static String viewportJs(float s) {
        String v = String.format(java.util.Locale.ROOT, "%.4f", s);
        return "(()=>{const c='width=device-width, initial-scale=" + v + ", minimum-scale=" + v + ", maximum-scale=" + v + ", user-scalable=no';"
            + "const fix=()=>{const m=document.querySelector('meta[name=viewport]');if(!m)return false;if(m.content!==c)m.content=c;return true;};"
            + "if(!fix()){const o=new MutationObserver(()=>{if(fix())o.disconnect();});o.observe(document,{childList:true,subtree:true});}})();";
    }

    public static void onPageFinished(WebView view, String url) {
        zoom(view);
        // everything again only if it isn't there yet
        view.evaluateJavascript("!!(window.__mmEarly&&window.__mmCalendarSwipe&&window.__mmRecolor)", there -> {
            if (!"true".equals(there)) inject(view, url);
            else try { view.evaluateJavascript(themeJs(view.getContext()), null); } catch (Throwable ignored) { }
        });
    }

    /**
     * The web modules open app pages through https://<school>.magister.net/redirect.html
     * (location=huiswerk&idagendaitem=…). The app passes that URL to Android, counting on
     * its verified app link to come back to itself; for this copy the link can't be
     * verified, so it went to the official app or the browser. Hand it to MainActivity
     * (singleTask: onNewIntent -> App.HandleAppLinks) instead.
     */
    public static boolean shouldOverride(WebView view, WebResourceRequest req) {
        try {
            if (view == null || req == null || !req.isForMainFrame()) return false;
            Uri u = req.getUrl();
            String host = u == null ? null : u.getHost();
            if (host == null || !"https".equals(u.getScheme()) || !host.endsWith("magister.net")) return false;
            if (!"/redirect.html".equalsIgnoreCase(u.getPath())) return false;
            Context c = view.getContext();
            Activity a = BackHandler.activityOf(c);
            Intent i = new Intent(Intent.ACTION_VIEW, u);
            if (a != null) {
                i.setClass(a, a.getClass());
                a.startActivity(i);
            } else {
                i.setPackage(c.getPackageName()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
            }
            android.util.Log.i("Rector", "app link -> own activity: " + u);
            return true;
        } catch (Throwable t) {
            android.util.Log.w("Rector", "app link failed", t);
            return false;
        }
    }

    /**
     * Messages from our page scripts through the app's own JS bridge (smali hook in
     * HybridWebViewBridge.invokeAction; runs on the JavaBridge thread). Ours start with
     * "mm:" and never reach the app's C# side:
     *   mm:haptic           light tick (view switch)
     *   mm:lessons:<json>   a week of the timetable, for the widget
 *   mm:abbr:<json>      names without an abbreviation yet ({s: [...], t: [...]})
     */
    public static boolean onBridge(String data) {
        if (data == null || !data.startsWith("mm:")) return false;
        try {
            if (data.equals("mm:haptic")) {
                main.post(() -> {
                    WebView w = BackHandler.visibleWebView();
                    if (w != null) w.performHapticFeedback(android.os.Build.VERSION.SDK_INT >= 34
                        ? android.view.HapticFeedbackConstants.SEGMENT_TICK : android.view.HapticFeedbackConstants.CLOCK_TICK);
                });
            } else if (data.startsWith("mm:log:")) {
                android.util.Log.i("Rector", "web: " + data.substring("mm:log:".length()));
            } else if (data.startsWith("mm:abbr:") || data.startsWith("mm:lessons:")) {
                // the page waits until this returns, so the files are written on a thread of our own
                BRIDGE.execute(() -> keep(data));
            }
        } catch (Throwable t) {
            android.util.Log.w("Rector", "bridge " + data.substring(0, Math.min(20, data.length())), t);
        }
        return true;
    }

    private static final java.util.concurrent.ExecutorService BRIDGE = java.util.concurrent.Executors.newSingleThreadExecutor();

    private static void keep(String data) {
        try {
            if (data.startsWith("mm:abbr:")) {
                // the agenda met names it has no abbreviation for yet
                org.json.JSONObject o = new org.json.JSONObject(data.substring("mm:abbr:".length()));
                Context c = appContext;
                if (c != null) {
                    Abbr.see(c, strings(o.optJSONArray("s")), strings(o.optJSONArray("t")));
                    pushAbbr(c);
                }
            } else if (data.startsWith("mm:lessons:")) {
                org.json.JSONObject o = new org.json.JSONObject(data.substring("mm:lessons:".length()));
                Context c = appContext;
                if (c != null) {
                    Lessons.store(c, o.getJSONArray("items"), o.getLong("from"), o.getLong("to"));
                    NextLessonWidget.refresh(c);
                    DayWidget.refresh(c);
                }
            }
        } catch (Throwable t) {
            android.util.Log.w("Rector", "bridge " + data.substring(0, Math.min(20, data.length())), t);
        }
    }

    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    static volatile Context appContext;

    private static java.util.List<String> strings(org.json.JSONArray a) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) out.add(a.optString(i));
        return out;
    }

    /** Web module pages we injected into (for sending them new abbreviations). */
    private static final java.util.WeakHashMap<WebView, Boolean> pages = new java.util.WeakHashMap<>();

    /** Send the current abbreviations to the open pages (any thread). */
    static void pushAbbr(Context c) {
        final String js = "(m=>{window.__mmAbbrIn?window.__mmAbbrIn(m):(window.__mmAbbr=m)})(" + Abbr.jsMap(c) + ")";
        main.post(() -> {
            for (WebView w : new java.util.ArrayList<>(pages.keySet())) {
                try { if (w != null) w.evaluateJavascript(js, null); } catch (Throwable ignored) { }
            }
        });
    }

    private static void inject(WebView view, String url) {
        try {
            if (view == null || url == null || !url.contains("/web-in-app/")) return;
            pages.put(view, Boolean.TRUE);
            // whose pages these are: early.js drops what it kept of another account
            String person = Accounts.chosenId(view.getContext());
            view.evaluateJavascript("window.__mmAccount=" + org.json.JSONObject.quote(person == null ? "" : person) + ";", null);
            view.evaluateJavascript("window.__mmAbbr=" + Abbr.jsMap(view.getContext()) + ";", null);
            prepare(view.getContext());
            view.evaluateJavascript(earlyJs, null);
            // the colour first: it replaces the blues in every stylesheet made after it
            view.evaluateJavascript(recolourJs, null);
            view.evaluateJavascript(themeJs(view.getContext()), null);
            view.evaluateJavascript(calendarJs, null);
            view.evaluateJavascript(pagesJs, null);
        } catch (Throwable t) {
            android.util.Log.w("Rector", "inject failed", t);
        }
    }

    /** The web pages in the current colours: true black (Theme.css) and your colour (mod/theme.js reads
     *  window.__mmTheme and replaces Magister's blues). */
    static String themeJs(Context c) {
        boolean dark = (c.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        Theme.ensure(c);
        String css = Theme.css(dark).replace("\\", "\\\\").replace("'", "\\'");
        float[] h = Theme.hsl(MenuViews.ACCENT);           // Magister's blues are mapped around its main blue, in both modes
        return "(()=>{const put=()=>{let s=document.getElementById('mm-theme');"
            + "if(!s){s=document.createElement('style');s.id='mm-theme';(document.head||document.documentElement).appendChild(s);}"
            + "s.textContent='" + css + "';"
            + "window.__mmTheme=" + (Theme.recolours() ? "{h:" + h[0] + ",s:" + h[1] + ",l:" + h[2] + ",dark:\"" + String.format("#%06x", Theme.headerDark() & 0xFFFFFF) + "\"}" : "null") + ";window.__mmRecolor&&window.__mmRecolor();"
            + "};if(document.documentElement)put();else addEventListener('DOMContentLoaded',put,{once:true});})()";
    }

    /** The theme changed: tell the open pages. */
    static void pushTheme(Context c) {
        main.post(() -> {
            for (WebView w : new java.util.ArrayList<>(pages.keySet())) {
                try { if (w != null) w.evaluateJavascript(themeJs(w.getContext()), null); } catch (Throwable ignored) { }
            }
        });
    }

    /** The scripts, read once. At app start this runs on another thread while .NET keeps this one busy (Prewarm). */
    static synchronized void prepare(Context c) throws Exception {
        if (pagesJs != null) return;
        earlyJs = readAsset(c, "mod/early.js");
        calendarJs = readAsset(c, "mod/calendar-swipe.js");
        recolourJs = readAsset(c, "mod/theme.js");
        pagesJs = readAsset(c, "mod/pages.js");
    }

    private static String readAsset(Context c, String name) throws Exception {
        try (InputStream in = c.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }
}

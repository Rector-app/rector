package nl.magistermod;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.WebView;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.OnBackPressedDispatcher;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.WeakHashMap;

/**
 * Android back while a web module (agenda, ...) shows a popup, e.g. a lesson's details:
 * close the popup instead of leaving the app. MAUI knows nothing about those popups,
 * and on a root page its own back callback is disabled, so back used to finish the app.
 *
 * Our callback is added after MAUI's, so it is asked first. It asks the visible web
 * page (window.__mmBack from early.js) to close its topmost popup; when there is none,
 * it disables itself for a moment and lets the dispatcher handle back as before.
 */
final class BackHandler {
    private static final String JS =
        "(()=>{try{return !!(window.__mmBack&&window.__mmBack())}catch(e){return false}})()";
    private static final long JS_TIMEOUT_MS = 400;
    private static final ArrayList<WeakReference<WebView>> views = new ArrayList<>();
    private static final WeakHashMap<Activity, Boolean> installed = new WeakHashMap<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    static void eachWebView(java.util.function.Consumer<WebView> f) {
        for (WeakReference<WebView> ref : views) { WebView w = ref.get(); if (w != null) f.accept(w); }
    }

    /** Called for every web module page (main thread). */
    static void track(WebView view) {
        try {
            boolean known = false;
            for (Iterator<WeakReference<WebView>> it = views.iterator(); it.hasNext(); ) {
                WebView w = it.next().get();
                if (w == null) it.remove();
                else if (w == view) known = true;
            }
            if (!known) views.add(new WeakReference<>(view));
            ensure(activityOf(view.getContext()));
        } catch (Throwable t) {
            Log.w("Rector", "back handler failed", t);
        }
    }

    /** Also from the menu (Sidebar): back on any page goes through us, also without a web module. */
    static void ensure(Activity a) {
        try {
            if (a instanceof ComponentActivity && !installed.containsKey(a)) {
                installed.put(a, Boolean.TRUE);
                install(a, ((ComponentActivity) a).getOnBackPressedDispatcher());
            }
        } catch (Throwable t) {
            Log.w("Rector", "back handler failed", t);
        }
    }

    private static void install(final Activity act, final OnBackPressedDispatcher dispatcher) {
        dispatcher.addCallback(new OnBackPressedCallback(true) {
            private boolean waiting;

            @Override
            public void handleOnBackPressed() {
                if (waiting) return;                     // still asking the page about the last press
                if (Sidebar.isDrawerOpen()) { Sidebar.closeDrawer(); return; }
                WebView w = Sidebar.isDrawerOpen() ? null : visibleWebView();
                if (w == null) { passOn(); return; }
                waiting = true;
                final boolean[] done = { false };
                final Runnable timeout = () -> {
                    if (done[0]) return;
                    done[0] = true; waiting = false;
                    passOn();
                };
                main.postDelayed(timeout, JS_TIMEOUT_MS);
                w.evaluateJavascript(JS, result -> {
                    if (done[0]) return;
                    done[0] = true; waiting = false;
                    main.removeCallbacks(timeout);
                    if (!"true".equals(result)) passOn();
                });
            }

            private void passOn() {
                setEnabled(false);
                try {
                    // nobody else wants it: the app would close; go to the page before instead (Nav)
                    if (!dispatcher.hasEnabledCallbacks()) Nav.backOrLeave(act);
                    else dispatcher.onBackPressed();
                }
                finally { setEnabled(true); }
            }
        });
    }

    static WebView visibleWebView() {
        Rect r = new Rect();
        for (WeakReference<WebView> ref : views) {
            WebView w = ref.get();
            if (w != null && w.isAttachedToWindow() && w.isShown() && w.getGlobalVisibleRect(r)
                    && r.width() > w.getWidth() / 2) {
                return w;
            }
        }
        return null;
    }

    static Activity activityOf(Context c) {
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) return (Activity) c;
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }
}

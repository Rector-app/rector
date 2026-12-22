package nl.magistermod;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import java.util.HashMap;
import java.util.Map;

/**
 * Colours for the whole app:
 *  - true-black dark mode: our pages use black backgrounds (CoverPage.style / SettingsPage); in the
 *    app's own views its dark greys (Magister.UI.Extension.Colors Grey900 / Grey800) are swapped for
 *    black in backgrounds after each layout pass (paint), the status bar with them; the web pages
 *    (agenda, …) get a black background (css)
 *  - your colour (accent): our views use it directly (MenuViews.ACCENT / ACCENT_DARK); in the app's
 *    own views every colour of Magister's blue family (Primary*, Highlight*, ExtraLightBlue, the menu
 *    gradient) gets your colour's hue and saturation with its own lightness, so light tints stay light
 *    and dark ones dark (paint); the web pages get the same through their colour variables (webJs)
 * Settings (files/mmplus/settings.json): "black" = true/false, "accent" = colour (absent: Magister blue).
 */
final class Theme {
    private static final int GREY900 = 0xFF151519, GREY800 = 0xFF011423;
    static final int DEFAULT_ACCENT = 0xFF1F97F9;

    /** The colours to pick from in Instellingen and in the first-start question (Blauw is Magister's). */
    static final int[] PRESETS = { DEFAULT_ACCENT, 0xFF4F5BD5, 0xFF8E44D9, 0xFFD6427A, 0xFFE0463C, 0xFFEF7A0B, 0xFF2E9D57, 0xFF0F9895, 0xFF5D6B7B };
    static final String[] PRESET_NAMES = { "Blauw", "Indigo", "Paars", "Roze", "Rood", "Oranje", "Groen", "Turquoise", "Grijs" };

    static volatile int version;
    private static boolean black, loaded;
    private static int accent = DEFAULT_ACCENT;
    private static float[] accentHsl = hsl(DEFAULT_ACCENT);

    /** Read the setting (app start, after a change). */
    static void load(Context c) {
        org.json.JSONObject s = Store.read(c, Store.SETTINGS);
        black = s.optBoolean("black", false);
        accent = s.has("accent") ? (s.optInt("accent", DEFAULT_ACCENT) | 0xFF000000) : DEFAULT_ACCENT;
        accentHsl = hsl(accent);
        MenuViews.ACCENT = onLight(accent);
        MenuViews.ACCENT_DARK = accent == DEFAULT_ACCENT ? MenuViews.ACCENT_DARK_DEFAULT : onDark(accent);
        swaps.clear();
        if (black) {
            swaps.put(GREY900, Color.BLACK);
            swaps.put(GREY800, 0xFF050608);
        }
        loaded = true;
        version++;
    }

    /** For code that may run before the app's start (widgets, the background check): load once. */
    static void ensure(Context c) { if (!loaded) try { load(c); } catch (Throwable ignored) { } }

    /** Your colour as picked (DEFAULT_ACCENT: Magister's blue). */
    static int accentColor() { return accent; }

    static void setAccent(Context c, int color) {
        if ((color | 0xFF000000) == DEFAULT_ACCENT) Store.putSetting(c, "accent", null);
        else Store.putSetting(c, "accent", color | 0xFF000000);
        load(c);
    }

    /** The colour as used on white, and under white text: not too light, not too dark. */
    static int onLight(int c) {
        if ((c | 0xFF000000) == DEFAULT_ACCENT) return DEFAULT_ACCENT;
        float[] h = hsl(c);
        return fromHsl(h[0], h[1], Math.max(0.30f, Math.min(0.52f, h[2])));
    }

    /** The colour on a dark background: lighter, like Magister's blue becomes #6CB8FF. */
    static int onDark(int c) {
        float[] h = hsl(c);
        return fromHsl(h[0], Math.min(1f, h[1] * 1.05f), Math.max(0.68f, Math.min(0.80f, h[2] + 0.17f)));
    }

    static boolean black() { return black; }

    static void setBlack(Context c, boolean on) {
        Store.putSetting(c, "black", on);
        load(c);
    }

    /** The accent for our views (your colour; Magister's blue by default). */
    static int accent(boolean dark) { return dark ? MenuViews.ACCENT_DARK : MenuViews.ACCENT; }

    /** The accent on white, for code that may run before the app's start (notifications, widgets). */
    static int accentFor(Context c) {
        // the background process lives on while the app changes the colour: look at the file again
        if (Bg.skip()) try { load(c); } catch (Throwable ignored) { } else ensure(c);
        return MenuViews.ACCENT;
    }

    static float[] hsl(int c) {
        float r = Color.red(c) / 255f, g = Color.green(c) / 255f, b = Color.blue(c) / 255f;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b)), l = (max + min) / 2f, h = 0, s = 0;
        if (max != min) {
            float d = max - min;
            s = l > 0.5f ? d / (2f - max - min) : d / (max + min);
            if (max == r) h = (g - b) / d + (g < b ? 6 : 0);
            else if (max == g) h = (b - r) / d + 2;
            else h = (r - g) / d + 4;
            h *= 60;
        }
        return new float[] { h, s, l };
    }

    static int fromHsl(float h, float s, float l) {
        float c = (1 - Math.abs(2 * l - 1)) * s, x = c * (1 - Math.abs((h / 60f) % 2 - 1)), m = l - c / 2;
        float r, g, b;
        if (h < 60) { r = c; g = x; b = 0; } else if (h < 120) { r = x; g = c; b = 0; } else if (h < 180) { r = 0; g = c; b = x; }
        else if (h < 240) { r = 0; g = x; b = c; } else if (h < 300) { r = x; g = 0; b = c; } else { r = c; g = 0; b = x; }
        return Color.rgb(Math.round((r + m) * 255), Math.round((g + m) * 255), Math.round((b + m) * 255));
    }

    /** One of Magister's blues (#1F97F9 and its lighter/darker family; not the near-black Grey800). */
    static boolean magisterBlue(int c) {
        if (Color.alpha(c) == 0) return false;
        float[] h = hsl(c);
        return h[0] >= 195 && h[0] <= 216 && h[1] >= 0.35f && h[2] >= 0.08f && h[2] <= 0.985f;
    }

    /** A colour of Magister's blue family in your colour: your hue, the saturation scaled like yours, and the
     *  lightness scaled around Magister's main blue (55%): that one becomes exactly your colour, lighter tints
     *  stay as much lighter (#E6F3FE stays a pale tint), darker shades as much darker. Without that a dark
     *  colour like teal came out as cyan. */
    static int toAccent(int c) {
        if (accent == DEFAULT_ACCENT || !magisterBlue(c)) return c;
        int a = Color.alpha(c);
        if (header && (c | 0xFF000000) == HEADER_DARK) return (a << 24) | (headerDark() & 0xFFFFFF);
        if ((c | 0xFF000000) == DEFAULT_ACCENT) return (a << 24) | (MenuViews.ACCENT & 0xFFFFFF);
        float[] h = hsl(c);
        float[] t = hsl(MenuViews.ACCENT);
        float sat = Math.min(1f, h[1] * t[1] / 0.95f);
        return (a << 24) | (fromHsl(t[0], sat, mapLightness(h[2], t[2])) & 0xFFFFFF);
    }

    /** Magister's page headers in dark mode (Colors.PrimaryDarkest): nearly black, in most colours without any colour
     *  left. In your colour they are a darker shade of it instead. */
    private static final int HEADER_DARK = 0xFF022A4B;

    static int headerDark() {
        float[] a = hsl(MenuViews.ACCENT);
        return fromHsl(a[0], a[1], Math.max(0.27f, Math.min(0.36f, a[2] * 0.70f)));
    }

    /** Set while the background of a page header (or the bar behind the status icons) is coloured. */
    private static boolean header;

    /** A strip along the whole width: a header, not a label or a page that has the same colour. */
    private static boolean isHeader(View v) {
        float dp = v.getResources().getDisplayMetrics().density;
        View root = v.getRootView();
        return v.getHeight() > 0 && v.getHeight() < 150 * dp && root != null && v.getWidth() >= root.getWidth() * 0.75f;
    }

    /** Magister's orange dot after a page title ("Agenda ."), and after your name in the menu. */
    private static final int DOT = 0xFFFF8205;

    /** Is an orange dot hard to see on this colour (orange, red, yellow and what is near)? Then it is white. */
    static boolean hidesDot(int c) {
        float[] h = hsl(c);
        return h[1] * (1 - Math.abs(2 * h[2] - 1)) >= 0.16f && (h[0] <= 52 || h[0] >= 348);
    }

    /** Lightness l of a Magister blue for an accent of lightness la (Magister's main blue is 55%). */
    static float mapLightness(float l, float la) {
        float base = 0.553f;
        return l <= base ? l * la / base : la + (l - base) * (1 - la) / (1 - base);
    }

    static boolean recolours() { return accent != DEFAULT_ACCENT; }

    static int mix(int a, int b, float t) {
        return Color.argb(255,
            Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
            Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
            Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    // ---------------------------------------------------------------- the app's views

    private static final Map<Integer, Integer> swaps = new HashMap<>();
    private static long lastPaint;
    private static float cost;                    // what a pass takes (ms), roughly
    private static int paintedVersion = -1;

    /** The app's own views in the current colours, after a layout pass: black instead of its dark greys
     *  (dark mode, "Echt zwart"), and your colour instead of its blues. Nothing when neither is on. */
    static void paint(Activity a) {
        if (a == null) return;
        boolean hue = recolours();
        if (swaps.isEmpty() && !hue && paintedVersion == version && !undo) return;
        long now = SystemClock.uptimeMillis();
        // A pass usually takes a millisecond or two: then every time, so new rows and spinners are in your colour before
        // they are drawn. Where it takes long, less often (up to four times a second).
        long pause = Math.min(250, (long) (cost * 4));
        if (paintedVersion == version && now - lastPaint < pause) {        // soon: once more right after
            if (!later) {
                later = true;
                final java.lang.ref.WeakReference<Activity> ar = new java.lang.ref.WeakReference<>(a);
                main.postDelayed(() -> { later = false; Activity x = ar.get(); if (x != null) paint(x); }, pause + 10 - (now - lastPaint));
            }
            return;
        }
        lastPaint = now;
        paintedVersion = version;
        boolean dark = (a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        boolean blk = dark && !swaps.isEmpty();
        if (!blk && !hue && !undo) return;
        long began = System.nanoTime();
        Window w = a.getWindow();
        header = true;
        w.setStatusBarColor(colour(w.getDecorView(), K_STATUS, w.getStatusBarColor(), blk));
        header = false;
        w.setNavigationBarColor(colour(w.getDecorView(), K_NAV, w.getNavigationBarColor(), blk));
        walk(w.getDecorView(), blk);
        // MAUI shows some pages (Accounts, modals) and popups in windows of their own
        if (Build.VERSION.SDK_INT >= 29) try {
            for (View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                if (root == w.getDecorView() || !root.isAttachedToWindow()) continue;
                if (!watched.containsKey(root)) {
                    watched.put(root, Boolean.TRUE);
                    final java.lang.ref.WeakReference<Activity> ar = new java.lang.ref.WeakReference<>(a);
                    root.getViewTreeObserver().addOnGlobalLayoutListener(() -> { Activity x = ar.get(); if (x != null) paint(x); });
                }
                walk(root, blk);
            }
        } catch (Throwable ignored) { }
        float ms = (System.nanoTime() - began) / 1e6f;
        cost += (ms - cost) * 0.3f;
        if (BuildFlags.DEVTOOLS) android.util.Log.i("RectorTheme", "pass " + ms + " ms, usually " + cost);
        if (hue) undo = true;       // once recoloured, keep walking: after going back to blue, views put their originals back
    }

    private static boolean undo, later;

    // A new page brings its own bar at the top, in Magister's blue. paint() may come a moment later
    // (it looks at everything, so not more than a few times a second): the bars are done before
    // every frame, so none is ever drawn in blue.
    private static final java.util.ArrayList<java.lang.ref.WeakReference<View>> bars = new java.util.ArrayList<>();

    /** After a layout pass: which bars there are now, in the current colours at once. */
    static void findBars(Activity a) {
        bars.clear();
        if (!recolours() && swaps.isEmpty() && !undo) return;
        View decor = a.getWindow().getDecorView();
        findBars(decor, 0);
        boolean blk = blackNow(a);
        for (java.lang.ref.WeakReference<View> r : bars) { View v = r.get(); if (v != null) walk(v, blk); }
        if (!watched.containsKey(decor)) {
            watched.put(decor, Boolean.TRUE);
            final java.lang.ref.WeakReference<Activity> ar = new java.lang.ref.WeakReference<>(a);
            decor.getViewTreeObserver().addOnPreDrawListener(() -> { Activity x = ar.get(); if (x != null) paintBars(x); return true; });
        }
    }

    private static void findBars(View v, int depth) {
        if (depth > 40 || v.getTag(R_TAG) != null || v instanceof android.webkit.WebView || v instanceof android.widget.AbsListView) return;
        String n = v.getClass().getSimpleName();
        if (n.endsWith("Toolbar") || n.equals("AppBarLayout")) {
            // what the bar lies on shows through it
            for (View p = v; p != null && bars.size() < 24; p = p.getParent() instanceof View ? (View) p.getParent() : null) {
                if (p != v && p.getHeight() > 3 * Math.max(1, v.getHeight())) break;
                bars.add(new java.lang.ref.WeakReference<>(p));
            }
            return;
        }
        if (v instanceof ViewGroup) { ViewGroup g = (ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) findBars(g.getChildAt(i), depth + 1); }
    }

    private static void paintBars(Activity a) {
        if (bars.isEmpty()) return;
        try {
            boolean blk = blackNow(a);
            for (java.lang.ref.WeakReference<View> r : bars) {
                View v = r.get();
                Drawable bg = v == null ? null : v.getBackground();
                if (bg != null && v.isShown()) { background(v, bg, blk, 0); tint(v); }
            }
        } catch (Throwable ignored) { }
    }

    private static boolean blackNow(Activity a) {
        return !swaps.isEmpty() && (a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }
    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final java.util.WeakHashMap<View, Boolean> watched = new java.util.WeakHashMap<>();

    private static Integer swap(int color) {
        Integer to = swaps.get(color | 0xFF000000);
        return to == null ? null : (Color.alpha(color) << 24) | (to & 0xFFFFFF);
    }

    // a view's original colours, per property: {original, what we set}. When the app sets a new colour
    // (a recycled list row), that is the new original; after a change of accent we map from the original.
    private static final int K_BG = 0x7f0d1e02, K_TEXT = 0x7f0d1e03, K_BGTINT = 0x7f0d1e04, K_IMGTINT = 0x7f0d1e05,
            K_STATUS = 0x7f0d1e06, K_NAV = 0x7f0d1e07, K_PROGRESS = 0x7f0d1e08;

    /** The colour to show for `now` (what the property has now), remembering the app's original. */
    private static int colour(View v, int key, int now, boolean blk) {
        int[] t = (int[]) v.getTag(key);
        int orig = t != null && t[1] == now ? t[0] : now;
        int to = orig;
        if (blk) { Integer b = swap(to); if (b != null) to = b; }
        to = toAccent(to);
        if (to != orig || t != null) v.setTag(key, new int[] { orig, to });
        return to;
    }

    // per drawable: {original, what we set} for its colours (several per gradient), and hue filters
    private static final java.util.WeakHashMap<Object, int[]> dColours = new java.util.WeakHashMap<>();
    private static final java.util.WeakHashMap<Drawable, Boolean> blueVerdict = new java.util.WeakHashMap<>();
    private static final java.util.WeakHashMap<Drawable, Float> filtered = new java.util.WeakHashMap<>();

    /** Like colour(), for a colour inside a drawable (key: the drawable, index: which colour). */
    private static int dColour(Object d, int i, int now, boolean blk) {
        int[] t = dColours.get(d);
        if (t == null || t.length <= 2 * i) {
            int[] n = new int[Math.max(2 * i + 2, t == null ? 0 : t.length)];
            java.util.Arrays.fill(n, 0x00000001);                    // "not set yet" (an alpha-0 colour we never use)
            if (t != null) System.arraycopy(t, 0, n, 0, t.length);
            t = n;
            dColours.put(d, t);
        }
        int orig = t[2 * i] != 0x00000001 && t[2 * i + 1] == now ? t[2 * i] : now;
        int to = orig;
        if (blk) { Integer b = swap(to); if (b != null) to = b; }
        to = toAccent(to);
        t[2 * i] = orig;
        t[2 * i + 1] = to;
        return to;
    }

    /** A view's background in the current colours; wrappers (ripple, layers, inset) are opened.
     *  Drawables from the app's resources share their colours with later copies: a page built after we
     *  recoloured one got a bar that seemed to be in your colour by itself, and kept it when you picked
     *  another. So each gets colours of its own (mutate) before we change them. */
    static void background(View v, Drawable bg, boolean blk, int depth) {
        if (depth == 0 && !header && isHeader(v)) {
            header = true;
            try { background(v, bg, blk, 1); } finally { header = false; }
            return;
        }
        if (depth > 5) return;
        if (bg instanceof ColorDrawable) {
            int now = ((ColorDrawable) bg).getColor(), to = dColour(bg, 0, now, blk);
            if (to != now) ((ColorDrawable) bg.mutate()).setColor(to);
        } else if (bg instanceof GradientDrawable && Build.VERSION.SDK_INT >= 24) {
            GradientDrawable g = (GradientDrawable) bg;
            int[] cols = g.getColors();
            if (cols != null && cols.length > 0) {                          // a gradient: every stop
                boolean changed = false;
                int[] out = new int[cols.length];
                for (int i = 0; i < cols.length; i++) { out[i] = dColour(bg, i, cols[i], blk); changed |= out[i] != cols[i]; }
                if (changed) { g.mutate(); g.setColors(out); }
            } else if (g.getColor() != null && !g.getColor().isStateful()) {
                int now = g.getColor().getDefaultColor(), to = dColour(bg, 0, now, blk);
                if (to != now) { g.mutate(); g.setColor(to); }
            }
        } else if (bg instanceof android.graphics.drawable.LayerDrawable) {      // RippleDrawable too
            android.graphics.drawable.LayerDrawable l = (android.graphics.drawable.LayerDrawable) bg;
            for (int i = 0; i < l.getNumberOfLayers(); i++) { Drawable d = l.getDrawable(i); if (d != null) background(v, d, blk, depth + 1); }
        } else if (Build.VERSION.SDK_INT >= 23 && bg instanceof android.graphics.drawable.DrawableWrapper) {
            Drawable d = ((android.graphics.drawable.DrawableWrapper) bg).getDrawable();
            if (d != null) background(v, d, blk, depth + 1);
        } else if (bg instanceof android.graphics.drawable.InsetDrawable) {
            Drawable d = ((android.graphics.drawable.InsetDrawable) bg).getDrawable();
            if (d != null) background(v, d, blk, depth + 1);
        } else if (!materialShape(bg, blk) && !mauiShape(bg)) {
            if (bg instanceof android.graphics.drawable.ShapeDrawable && !(bg instanceof android.graphics.drawable.PaintDrawable && hasShader(bg))) {
                int now = ((android.graphics.drawable.ShapeDrawable) bg).getPaint().getColor(), to = dColour(bg, 0, now, blk);
                if (to != now) {
                    bg.mutate();
                    ((android.graphics.drawable.ShapeDrawable) bg).getPaint().setColor(to);
                    bg.invalidateSelf();
                }
            }
            hueFilter(v, bg);            // whatever still draws blue (MAUI's gradients, custom drawables)
        }
    }

    private static boolean hasShader(Drawable d) {
        return ((android.graphics.drawable.ShapeDrawable) d).getPaint().getShader() != null;
    }

    /** Material's shape drawable (toolbars, cards): its fill colour, through reflection (app's own class). */
    private static boolean materialShape(Drawable d, boolean blk) {
        if (!d.getClass().getName().endsWith("MaterialShapeDrawable")) return false;
        try {
            java.lang.reflect.Method get = d.getClass().getMethod("getFillColor");
            android.content.res.ColorStateList cs = (android.content.res.ColorStateList) get.invoke(d);
            if (cs == null || cs.isStateful()) return true;
            int now = cs.getDefaultColor(), to = dColour(d, 0, now, blk);
            if (to != now) d.mutate().getClass().getMethod("setFillColor", android.content.res.ColorStateList.class)
                    .invoke(d, android.content.res.ColorStateList.valueOf(to));
        } catch (Throwable ignored) { }
        return true;
    }

    private static java.lang.reflect.Field mauiFill, mauiLine, mauiType, mauiColour;
    private static boolean noMaui;

    /** MAUI's drawable for boxes and outlines (labels like "Huiswerk"): plain colours are read and set exactly. It
     *  draws its outline with a paint of its own, which a colour filter doesn't reach. False: a gradient (hueFilter). */
    private static boolean mauiShape(Drawable d) {
        if (noMaui) return false;
        Class<?> c = d.getClass();
        while (c != null && !c.getName().equals("com.microsoft.maui.PlatformDrawable")) c = c.getSuperclass();
        if (c == null) return false;
        try {
            if (mauiColour == null) {
                mauiFill = c.getDeclaredField("backgroundStyle");
                mauiLine = c.getDeclaredField("borderStyle");
                mauiType = mauiFill.getType().getDeclaredField("paintType");
                java.lang.reflect.Field f = mauiFill.getType().getDeclaredField("solidColor");
                for (java.lang.reflect.Field x : new java.lang.reflect.Field[] { mauiFill, mauiLine, mauiType, f }) x.setAccessible(true);
                mauiColour = f;
            }
            Object fill = mauiFill.get(d), line = mauiLine.get(d);
            if (mauiType.getInt(line) == 1) {
                int now = mauiColour.getInt(line), to = dColour(d, 1, now, false);
                if (to != now) c.getMethod("setSolidBorder", int.class).invoke(d, to);
            }
            if (mauiType.getInt(fill) > 1) return false;
            if (filtered.remove(d) != null) d.setColorFilter(null);          // (it was a gradient before)
            if (mauiType.getInt(fill) == 1) {
                int now = mauiColour.getInt(fill), to = dColour(d, 0, now, false);
                if (to != now) c.getMethod("setSolidBackground", int.class).invoke(d, to);
            }
            return true;
        } catch (Throwable t) {
            noMaui = true;                                                    // another MAUI version: as before
            android.util.Log.w("Rector", "maui shape", t);
            return false;
        }
    }

    /** A drawable we can't read colours from: drawn once small; if it's mostly blue, a hue filter turns it
     *  into your colour (greys and white stay as they are). Taken off again when you go back to blue. */
    private static void hueFilter(View v, Drawable d) {
        float want = recolours() ? MenuViews.ACCENT & 0xFFFFFF : -1;
        Float has = filtered.get(d);
        if (has != null && has == want) return;
        if (want < 0) {
            if (has != null) { d.setColorFilter(null); filtered.remove(d); }
            return;
        }
        Boolean blue = blueVerdict.get(d);
        if (blue == null) {
            if (has != null) d.setColorFilter(null);
            blue = rendersBlue(d, v.getWidth(), v.getHeight());
            if (blue == null) return;                                         // not laid out yet
            blueVerdict.put(d, blue);
            if (BuildFlags.DEVTOOLS) android.util.Log.i("RectorTheme", "drawable " + d.getClass().getName() + " on " + v.getClass().getName() + " blue=" + blue);
        }
        if (!blue) return;
        d.mutate().setColorFilter(new android.graphics.ColorMatrixColorFilter(accentMatrix(MenuViews.ACCENT)));
        filtered.put(d, want);
    }

    /** null: no size yet; else whether most of what the drawable paints is Magister blue. */
    private static Boolean rendersBlue(Drawable d, int w, int h) {
        if (w <= 0 || h <= 0) return null;
        int n = 16;
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bm);
        android.graphics.Rect keep = new android.graphics.Rect(d.getBounds());
        try {
            d.setBounds(0, 0, w, h);
            c.scale(n / (float) w, n / (float) h);
            d.draw(c);
        } catch (Throwable t) {
            return false;
        } finally {
            d.setBounds(keep);
        }
        int painted = 0, blue = 0;
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
            int px = bm.getPixel(x, y);
            if (Color.alpha(px) < 100) continue;
            painted++;
            if (magisterBlue(px | 0xFF000000)) blue++;
        }
        bm.recycle();
        return painted > 0 && blue * 2 > painted;
    }

    /**
     * A colour matrix that turns Magister's blue into your colour exactly, and leaves white, greys, black
     * and orange (its dots) as they are; what lies between (a gradient's lighter blue) moves along.
     * (A hue rotation keeps the brightness: teal came out as cyan.)
     */
    static float[] accentMatrix(int to) {
        double[][] from = columns(DEFAULT_ACCENT, 0xFFFFFFFF, 0xFFFF8A00), goal = columns(to, 0xFFFFFFFF, 0xFFFF8A00), inv = invert(from);
        float[] m = new float[20];
        for (int r = 0; r < 3; r++) for (int c = 0; c < 3; c++) {
            double v = 0;
            for (int k = 0; k < 3; k++) v += goal[r][k] * inv[k][c];
            m[r * 5 + c] = (float) v;
        }
        m[18] = 1;
        return m;
    }

    private static double[][] columns(int... colours) {
        double[][] m = new double[3][3];
        for (int k = 0; k < 3; k++) { m[0][k] = Color.red(colours[k]); m[1][k] = Color.green(colours[k]); m[2][k] = Color.blue(colours[k]); }
        return m;
    }

    private static double[][] invert(double[][] a) {
        double[][] o = new double[3][3];
        double det = 0;
        for (int i = 0; i < 3; i++) det += a[0][i] * (a[1][(i + 1) % 3] * a[2][(i + 2) % 3] - a[1][(i + 2) % 3] * a[2][(i + 1) % 3]);
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++)
            o[i][j] = (a[(j + 1) % 3][(i + 1) % 3] * a[(j + 2) % 3][(i + 2) % 3] - a[(j + 1) % 3][(i + 2) % 3] * a[(j + 2) % 3][(i + 1) % 3]) / det;
        return o;
    }

    /** Coloured words in a sentence (the links on "Over deze app"): a span with the app's colour kept in it. */
    private static final class Dyed extends android.text.style.ForegroundColorSpan {
        final int orig;
        Dyed(int color, int orig) { super(color); this.orig = orig; }
    }

    static void spans(android.widget.TextView tv) {
        if (tv instanceof android.widget.EditText) return;              // (not while you type)
        android.text.Spanned old = (android.text.Spanned) tv.getText();
        android.text.SpannableString now = null;
        for (android.text.style.ForegroundColorSpan s : old.getSpans(0, old.length(), android.text.style.ForegroundColorSpan.class)) {
            int orig = s instanceof Dyed ? ((Dyed) s).orig : s.getForegroundColor(), to = toAccent(orig);
            if (to == s.getForegroundColor()) continue;
            if (now == null) now = new android.text.SpannableString(old);
            int a = old.getSpanStart(s), b = old.getSpanEnd(s), f = old.getSpanFlags(s);
            now.removeSpan(s);
            now.setSpan(new Dyed(to, orig), a, b, f);
        }
        if (now != null) tv.setText(now);
    }

    /** A background's tint. */
    private static void tint(View v) {
        android.content.res.ColorStateList bt = v.getBackgroundTintList();
        if (bt != null && !bt.isStateful()) {
            header = isHeader(v);                      // (MAUI colours its toolbar with a tint)
            int now = bt.getDefaultColor(), to = colour(v, K_BGTINT, now, false);
            header = false;
            if (to != now) v.setBackgroundTintList(android.content.res.ColorStateList.valueOf(to));
        }
    }

    static void walk(View v, boolean blk) {
        if (v.getVisibility() == View.GONE || v.getTag(R_TAG) != null) return;   // our own views are styled already
        Drawable bg = v.getBackground();
        if (bg != null) background(v, bg, blk, 0);
        tint(v);
        if (v instanceof android.widget.TextView) {
            android.widget.TextView tv = (android.widget.TextView) v;
            if (tv.getText() instanceof android.text.Spanned) spans(tv);
            if (!tv.getTextColors().isStateful()) {
                int now = tv.getCurrentTextColor(), to;
                int[] was = (int[]) v.getTag(K_TEXT);
                if ((was != null && was[1] == now ? was[0] : now) == DOT && tv.length() == 1) {
                    to = recolours() && hidesDot(accent) ? Color.WHITE : DOT;
                    v.setTag(K_TEXT, new int[] { DOT, to });
                } else to = colour(v, K_TEXT, now, false);
                if (to != now) tv.setTextColor(to);
            }
        } else if (v instanceof android.widget.ImageView) {
            if (BuildFlags.DEVTOOLS && recolours()) {                     // test builds: which icons are still blue
                Drawable id = ((android.widget.ImageView) v).getDrawable();
                if (id != null && !blueVerdict.containsKey(id)) {
                    Boolean b = rendersBlue(id, Math.max(1, id.getIntrinsicWidth() > 0 ? id.getIntrinsicWidth() : v.getWidth()),
                            Math.max(1, id.getIntrinsicHeight() > 0 ? id.getIntrinsicHeight() : v.getHeight()));
                    if (b != null) {
                        blueVerdict.put(id, b);
                        if (b) android.util.Log.i("RectorTheme", "blue image " + id.getClass().getName() + " in " + v.getClass().getName()
                                + " id=" + v.getId() + " desc=" + v.getContentDescription() + " size=" + v.getWidth() + "x" + v.getHeight());
                    }
                }
            }
            android.content.res.ColorStateList it = ((android.widget.ImageView) v).getImageTintList();
            if (it != null && !it.isStateful()) {
                int now = it.getDefaultColor(), to = colour(v, K_IMGTINT, now, false);
                if (to != now) ((android.widget.ImageView) v).setImageTintList(android.content.res.ColorStateList.valueOf(to));
            }
        } else if (v instanceof android.widget.ProgressBar) {
            android.content.res.ColorStateList pt = ((android.widget.ProgressBar) v).getIndeterminateTintList();
            if (pt != null && !pt.isStateful()) {
                int now = pt.getDefaultColor(), to = colour(v, K_PROGRESS, now, false);
                if (to != now) ((android.widget.ProgressBar) v).setIndeterminateTintList(android.content.res.ColorStateList.valueOf(to));
            }
        }
        if (v instanceof ViewGroup) {
            statusBarDrawable(v, blk);
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) walk(g.getChildAt(i), blk);
        }
    }

    // DrawerLayout draws the status bar's colour itself (getStatusBarBackgroundDrawable), AppBarLayout
    // can too (getStatusBarForeground): with an edge-to-edge window that is what you see up there
    private static final java.util.HashMap<Class<?>, java.lang.reflect.Method[]> statusGetters = new java.util.HashMap<>();

    private static void statusBarDrawable(View v, boolean blk) {
        java.lang.reflect.Method[] ms = statusGetters.get(v.getClass());
        if (ms == null) {
            java.util.ArrayList<java.lang.reflect.Method> found = new java.util.ArrayList<>();
            for (String n : new String[] { "getStatusBarBackgroundDrawable", "getStatusBarForeground" }) {
                try { found.add(v.getClass().getMethod(n)); } catch (Throwable ignored) { }
            }
            ms = found.toArray(new java.lang.reflect.Method[0]);
            statusGetters.put(v.getClass(), ms);
        }
        for (java.lang.reflect.Method m : ms) {
            try {
                Drawable d = (Drawable) m.invoke(v);
                if (d != null) {
                    header = true;
                    try { background(v, d, blk, 0); } finally { header = false; }
                    v.invalidate();
                }
            } catch (Throwable ignored) { }
        }
    }

    /** Marks a view tree as ours (left alone by paint). */
    static final int R_TAG = 0x7f0d1e01;
    static void mine(View v) { v.setTag(R_TAG, Boolean.TRUE); }

    // ---------------------------------------------------------------- the web pages

    /** CSS for the web pages ("" when nothing is set). */
    static String css(boolean dark) {
        String css = dark && black ? "html,body{background:#000!important}body.dark{--mm-dark:#000!important;--mm-dark-card:#111113!important}" : "";
        if (recolours() && hidesDot(accent)) css += ":root{--mm-dot:#fff}";
        // (no override of --dna-primary-hue/-sat: colours made from those have a fixed lightness, so a dark
        //  colour like teal came out as cyan; theme.js maps them with the right lightness instead)
        return css;
    }

    private Theme() { }
}

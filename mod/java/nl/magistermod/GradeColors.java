package nl.magistermod;

import android.content.res.Configuration;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Locale;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Grade colours on the app's grade pages (Cijfers, Alle cijfers, a subject's grades,
 * a grade's details): below 5,5 red, 8 or higher green, in between the app's own colour.
 * Grades that don't count are shown grey by the app (GradeNotValidTextColor) and stay so.
 *
 * The labels are found by their AutomationId, which MAUI puts in the content description.
 * Rows of a list are re-checked before every frame (a recycled row gets another grade
 * without a layout pass); other labels are collected on layout.
 */
final class GradeColors implements ViewTreeObserver.OnPreDrawListener {
    private static final String[] LABELS = { "CijferLabel", "LaatsteCijferLabel", "GemiddeldeCijferLabel" };
    private static final String[] LISTS = { "LaatsteCijfersListView", "CijfersListView", "CijfersPerVakListView",
        "GerelateerdeKolommenListView" };
    /** The app's grey for grades that don't count (Grey500, light and dark). */
    private static final int NOT_VALID = 0xFF8E8E93;

    private static final Pattern NUMBER = Pattern.compile("^\\s*(\\d{1,2})(?:[.,](\\d{1,3}))?\\s*\\*?\\s*$");

    private final WeakHashMap<ListView, Boolean> lists = new WeakHashMap<>();
    private final WeakHashMap<TextView, Boolean> singles = new WeakHashMap<>();
    /** label -> {colour the app gave it, colour we gave it (0: none)} */
    private final WeakHashMap<TextView, int[]> state = new WeakHashMap<>();
    /** row view -> its grade labels */
    private final WeakHashMap<View, TextView[]> rows = new WeakHashMap<>();

    /** After a layout pass: look for grade lists and labels in the page. */
    void scan(View content) {
        if (content == null) return;
        last = new java.lang.ref.WeakReference<>(content);
        lastScan = android.os.SystemClock.uptimeMillis();
        singles.clear();
        walk(content, false);
    }

    private java.lang.ref.WeakReference<View> last = new java.lang.ref.WeakReference<>(null);
    private long lastScan;

    private void walk(View v, boolean inList) {
        if (v.getVisibility() != View.VISIBLE) return;
        CharSequence d = v.getContentDescription();
        if (v instanceof ListView) {
            if (d != null && in(d, LISTS)) lists.put((ListView) v, Boolean.TRUE);
            inList = true;
        } else if (d != null && in(d, LISTS)) {
            // the list's MAUI renderer may carry the id; the ListView is inside it
            ListView lv = firstList(v);
            if (lv != null) lists.put(lv, Boolean.TRUE);
        }
        if (!inList && v instanceof TextView && d != null && in(d, LABELS)) singles.put((TextView) v, Boolean.TRUE);
        if (v instanceof ViewGroup && !(v instanceof ListView)) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) walk(g.getChildAt(i), inList);
        }
    }

    private static ListView firstList(View v) {
        if (v instanceof ListView) return (ListView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ListView r = firstList(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    @Override public boolean onPreDraw() {
        try {
            // pages that slide in (the periods in "Alle cijfers") come without a layout pass
            View c = last.get();
            if (c != null && android.os.SystemClock.uptimeMillis() - lastScan > 600) scan(c);
            for (ListView lv : new ArrayList<>(lists.keySet())) {
                if (lv == null) continue;
                if (!lv.isAttachedToWindow()) { lists.remove(lv); continue; }
                for (int i = 0; i < lv.getChildCount(); i++) {
                    View row = lv.getChildAt(i);
                    TextView[] labels = rows.get(row);
                    if (labels == null) {
                        ArrayList<TextView> found = new ArrayList<>();
                        collect(row, found);
                        labels = found.toArray(new TextView[0]);
                        // a row that isn't bound yet has no labels; look again next frame
                        if (labels.length > 0) rows.put(row, labels);
                    }
                    for (TextView t : labels) apply(t);
                }
            }
            for (TextView t : new ArrayList<>(singles.keySet())) if (t != null) apply(t);
        } catch (Throwable ignored) { }
        return true;
    }

    private static void collect(View v, ArrayList<TextView> out) {
        CharSequence d = v.getContentDescription();
        if (v instanceof TextView && d != null && in(d, LABELS)) out.add((TextView) v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out);
        }
    }

    private void apply(TextView t) {
        int cur = t.getCurrentTextColor();
        int[] s = state.get(t);
        if (s == null) {
            s = new int[] { cur, 0 };
            state.put(t, s);
            t.setFontFeatureSettings("tnum");
        } else if (s[1] == 0 || cur != s[1]) {
            s[0] = cur;                 // the app (re)coloured it
            s[1] = 0;
        }
        Integer want = s[0] == NOT_VALID ? null : colorFor(t.getText(), dark(t));
        int target = want != null ? want : s[0];
        if (cur != target) t.setTextColor(target);
        s[1] = want != null ? target : 0;
    }

    private static boolean dark(View v) {
        return (v.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    static final int RED = 0xFFC62828, RED_DARK = 0xFFFF7B72, GREEN = 0xFF2E7D32, GREEN_DARK = 0xFF56D364;

    /** Red, green or null (the app's colour) for a grade as shown. */
    static Integer colorFor(CharSequence text, boolean dark) {
        double v = value(text);
        if (Double.isNaN(v)) {
            String w = text == null ? "" : text.toString().trim().toUpperCase(Locale.ROOT).replace(" ", "");
            if (w.isEmpty()) return null;
            switch (w) {
                case "O": case "ONV": case "ONVOLDOENDE": case "S": case "ZS": case "SLECHT": case "ZEERSLECHT":
                case "ZW": case "ZWAK": case "M": case "MATIG":
                    return dark ? RED_DARK : RED;
                case "G": case "GOED": case "ZG": case "ZEERGOED": case "U": case "UITMUNTEND": case "E": case "EXCELLENT":
                    return dark ? GREEN_DARK : GREEN;
                default:
                    return null;
            }
        }
        if (v < 5.5) return dark ? RED_DARK : RED;
        if (v >= 8.0) return dark ? GREEN_DARK : GREEN;
        return null;
    }

    /** A grade like "7,5" or "10" as a number 1-10, NaN otherwise. */
    static double value(CharSequence text) {
        if (text == null) return Double.NaN;
        Matcher m = NUMBER.matcher(text);
        if (!m.matches()) return Double.NaN;
        double v = Double.parseDouble(m.group(1) + (m.group(2) != null ? "." + m.group(2) : ""));
        return v >= 1 && v <= 10 ? v : Double.NaN;
    }

    private static boolean in(CharSequence d, String[] ids) {
        for (String id : ids) if (id.contentEquals(d)) return true;
        return false;
    }
}

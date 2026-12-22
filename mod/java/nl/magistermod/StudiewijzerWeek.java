package nl.magistermod;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * A studiewijzer's parts (the app's StudiewijzerOnderdelenPage): the part of this week gets an
 * accent bar and a "Deze week" tag, and the list scrolls to it once. The app's list doesn't
 * know the parts' dates, so they come from …/studiewijzers/{id} (Onderdelen: Titel, Van,
 * TotEnMet), found by the studiewijzer's title on the page; kept in sw_parts.json.
 */
final class StudiewijzerWeek {
    private static final String FILE = "sw_parts.json";
    private static final WeakHashMap<ListView, String> scrolled = new WeakHashMap<>();
    private static final WeakHashMap<ListView, Integer> scrolling = new WeakHashMap<>();
    private static final Set<String> fetching = new HashSet<>();

    /** Another account. */
    static void forget() { fetching.clear(); scrolled.clear(); scrolling.clear(); }

    private static JSONObject kept;
    private static String keptFor;

    /** The day of a date from the server: a time with a zone (midnight here is 23:00 UTC the day before) in ours. */
    static String day(String s) {
        if (s.length() > 10 && (s.endsWith("Z") || s.matches(".*[+-]\\d\\d:?\\d\\d$"))) try {
            return java.time.Instant.ofEpochMilli(Accounts.parseDate(s)).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString();
        } catch (Throwable ignored) { }
        return s.length() >= 10 ? s.substring(0, 10) : s;
    }

    private static final long MAX_AGE = 6 * 3_600_000L;       // then the parts are asked again (what we have shows meanwhile)

    /** After each layout pass. */
    static void attach(View content) {
        try {
            View lvr = CoverPage.byId(content, "StudiewijzerOnderdelenListView");
            if (lvr == null) return;
            ListView lv = lvr instanceof ListView ? (ListView) lvr : find(lvr);
            if (lv == null) return;
            Context c = lv.getContext();
            String stamp = Store.stamp(c, FILE);                  // (this runs after every layout pass)
            if (!stamp.equals(keptFor)) { kept = Store.read(c, FILE); keptFor = stamp; }
            JSONObject store = kept;
            // which studiewijzer: a title on the page that we know
            String title = null;
            JSONObject list = store.optJSONObject("list");
            List<String> texts = new ArrayList<>();
            texts(content, lv, texts);
            if (list != null) for (String t : texts) if (list.has(t)) { title = t; break; }
            if (title == null) { fetchList(c, texts); return; }
            JSONArray parts = store.optJSONObject("parts") != null ? store.optJSONObject("parts").optJSONArray(title) : null;
            JSONObject at = store.optJSONObject("at");
            long age = System.currentTimeMillis() - (at == null ? 0 : at.optLong(title));
            if (parts == null || age > MAX_AGE || age < 0) fetchParts(c, title, list.optInt(title));
            if (parts == null) return;
            String now = LocalDate.now().toString();
            Set<String> thisWeek = new HashSet<>();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.optJSONObject(i);
                if (p == null) continue;
                String van = p.optString("v"), tot = p.optString("t");
                if (van.length() >= 10 && tot.length() >= 10 && day(van).compareTo(now) <= 0 && day(tot).compareTo(now) >= 0) thisWeek.add(p.optString("n"));
            }
            int hit = -1;
            for (int i = 0; i < lv.getChildCount(); i++) {
                View row = lv.getChildAt(i);
                TextView label = Sidebar.labelView(row);
                boolean on = label != null && thisWeek.contains(label.getText().toString().trim());
                Drawable fg = row.getForeground();
                if (on && !(fg instanceof Mark)) row.setForeground(new Mark(c));
                else if (!on && fg instanceof Mark) row.setForeground(null);
                if (on && hit < 0) hit = lv.getFirstVisiblePosition() + i;
            }
            // scroll to this week's part once: step down until it shows (rows are made as they scroll in)
            Integer steps = scrolling.get(lv);
            if (!title.equals(scrolled.get(lv)) && !thisWeek.isEmpty()) {
                if (hit >= 0) {
                    scrolled.put(lv, title);
                    scrolling.remove(lv);
                    final int pos = hit;
                    if (pos > 1) lv.post(() -> lv.smoothScrollToPositionFromTop(pos, Math.round(24 * c.getResources().getDisplayMetrics().density), 250));
                } else if (lv.getAdapter() != null && lv.getLastVisiblePosition() < lv.getAdapter().getCount() - 1 && (steps == null || steps < 20)) {
                    scrolling.put(lv, steps == null ? 1 : steps + 1);
                    lv.post(() -> lv.smoothScrollBy(Math.round(lv.getHeight() * 0.8f), 120));
                } else {
                    scrolled.put(lv, title);                   // not in the list: leave it
                    scrolling.remove(lv);
                }
            }
        } catch (Throwable t) {
            Log.w("Rector", "sw week", t);
        }
    }

    private static ListView find(View v) {
        if (v instanceof ListView) return (ListView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { ListView r = find(g.getChildAt(i)); if (r != null) return r; }
        }
        return null;
    }

    private static void texts(View v, View skip, List<String> out) {
        if (v == skip || v.getVisibility() != View.VISIBLE) return;
        if (v instanceof TextView) { String t = ((TextView) v).getText().toString().trim(); if (t.length() > 2) out.add(t); return; }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) texts(g.getChildAt(i), skip, out);
        }
    }

    private static void fetchList(Context c, List<String> texts) {
        if (!fetching.add("list")) return;
        final Context app = c.getApplicationContext();
        ExtraPage.IO.execute(() -> {
            try {
                Accounts.Session s = Accounts.fresh(app);
                if (s == null) return;
                JSONArray items = s.get("/leerlingen/" + s.personId + "/studiewijzers").optJSONArray("Items");
                JSONObject list = new JSONObject();
                for (int i = 0; items != null && i < items.length(); i++) {
                    JSONObject j = items.optJSONObject(i);
                    if (j != null) list.put(j.optString("Titel").trim(), j.optInt("Id"));
                }
                JSONObject store = Store.read(app, FILE);
                store.put("list", list);
                Store.write(app, FILE, store);
            } catch (Throwable t) {
                Log.i("Rector", "sw list: " + t.getMessage());
            } finally {
                // ask again later (a new studiewijzer), not on every layout pass
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> fetching.remove("list"), 60_000);
            }
        });
    }

    private static void fetchParts(Context c, String title, int id) {
        if (id <= 0 || !fetching.add(title)) return;
        final Context app = c.getApplicationContext();
        ExtraPage.IO.execute(() -> {
            try {
                Accounts.Session s = Accounts.require(app);
                JSONObject sw = s.get("/leerlingen/" + s.personId + "/studiewijzers/" + id);
                JSONObject ond = sw.optJSONObject("Onderdelen");
                JSONArray items = ond == null ? null : ond.optJSONArray("Items");
                JSONArray out = new JSONArray();
                for (int i = 0; items != null && i < items.length(); i++) {
                    JSONObject j = items.optJSONObject(i);
                    if (j == null) continue;
                    out.put(new JSONObject().put("n", j.optString("Titel").trim()).put("v", j.optString("Van", "")).put("t", j.optString("TotEnMet", "")));
                }
                JSONObject store = Store.read(app, FILE);
                JSONObject parts = store.optJSONObject("parts");
                if (parts == null) { parts = new JSONObject(); store.put("parts", parts); }
                parts.put(title, out);
                JSONObject at = store.optJSONObject("at");
                if (at == null) { at = new JSONObject(); store.put("at", at); }
                at.put(title, System.currentTimeMillis());
                Store.write(app, FILE, store);
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> fetching.remove(title));
            } catch (Throwable t) {
                Log.i("Rector", "sw parts: " + t.getMessage());
                // (no connection: not again on every layout pass)
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> fetching.remove(title), 60_000);
            }
        });
    }

    /** Accent bar on the left and a "Deze week" tag on the right. */
    private static final class Mark extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final float dp;
        private final boolean dark;

        Mark(Context c) {
            dp = Scale.dp(c);
            dark = (c.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            tp.setTextSize(11 * dp);
            tp.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            tp.setTextAlign(Paint.Align.CENTER);
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            int accent = Theme.accent(dark);
            p.setColor(MenuViews.withAlpha(accent, dark ? 0.14f : 0.08f));
            c.drawRect(b, p);
            p.setColor(accent);
            c.drawRect(b.left, b.top + 6 * dp, b.left + 4 * dp, b.bottom - 6 * dp, p);
            String t = "DEZE WEEK";
            float w = tp.measureText(t) + 14 * dp, h = 20 * dp;
            r.set(b.right - 16 * dp - w, b.top + 8 * dp, b.right - 16 * dp, b.top + 8 * dp + h);
            p.setColor(accent);
            c.drawRoundRect(r, h / 2, h / 2, p);
            tp.setColor(dark ? 0xFF0B1A2A : 0xFFFFFFFF);
            Paint.FontMetrics fm = tp.getFontMetrics();
            c.drawText(t, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2, tp);
        }

        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private StudiewijzerWeek() { }
}

package nl.magistermod;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Your own subject and period for a studiewijzer, where the automatic reading of its title
 * (StudiewijzerNames) gets it wrong. Kept in files/mmplus/sw.json by the studiewijzer's
 * title, with every title seen so far (for the settings screen):
 *   { "seen": [title, …], "own": { title: { "s": subject, "p": [periods], "w": "Semester" } } }
 * A missing "s" or "p" means: automatic. "p": [] means: no period.
 */
final class StudiewijzerOwn {
    static final String FILE = "sw.json";
    /** Bumped on every change; the Studiewijzers page regroups when it differs. */
    static volatile int version;

    static final class Own {
        String subject;           // null: automatic
        int[] periods;            // null: automatic; empty: none
        String word;              // "Kwintaal" / "Periode" / "Semester" (with periods)
        boolean isEmpty() { return (subject == null || subject.isEmpty()) && periods == null; }
    }

    static Map<String, Own> all(Context c) {
        HashMap<String, Own> m = new HashMap<>();
        JSONObject own = Store.read(c, FILE).optJSONObject("own");
        if (own == null) return m;
        for (java.util.Iterator<String> it = own.keys(); it.hasNext(); ) {
            String t = it.next();
            JSONObject j = own.optJSONObject(t);
            if (j == null) continue;
            Own o = new Own();
            if (j.has("s")) o.subject = j.optString("s");
            JSONArray p = j.optJSONArray("p");
            if (p != null) {
                o.periods = new int[p.length()];
                for (int i = 0; i < p.length(); i++) o.periods[i] = p.optInt(i);
            }
            o.word = j.optString("w", "Periode");
            m.put(t, o);
        }
        return m;
    }

    static Own get(Context c, String title) {
        Own o = all(c).get(title);
        return o != null ? o : new Own();
    }

    /** Store (or, when empty, forget) your own choice for this title. */
    static void set(Context c, String title, Own o) {
        JSONObject root = Store.read(c, FILE);
        try {
            JSONObject own = root.optJSONObject("own");
            if (own == null) { own = new JSONObject(); root.put("own", own); }
            if (o == null || o.isEmpty()) own.remove(title);
            else {
                JSONObject j = new JSONObject();
                if (o.subject != null && !o.subject.trim().isEmpty()) j.put("s", o.subject.trim());
                if (o.periods != null) {
                    JSONArray p = new JSONArray();
                    for (int v : o.periods) p.put(v);
                    j.put("p", p);
                    j.put("w", o.word == null ? "Periode" : o.word);
                }
                own.put(title, j);
            }
            Store.write(c, FILE, root);
        } catch (Throwable ignored) { }
        version++;
    }

    /** Titles the Studiewijzers page showed (the current list replaces the old one). */
    static void see(Context c, List<String> titles) {
        LinkedHashSet<String> now = new LinkedHashSet<>();
        for (String t : titles) if (t != null && !t.trim().isEmpty()) now.add(t);
        if (now.isEmpty()) return;
        JSONObject root = Store.read(c, FILE);
        JSONArray old = root.optJSONArray("seen");
        if (old != null && old.length() == now.size()) {
            boolean same = true;
            int i = 0;
            for (String t : now) if (!t.equals(old.optString(i++))) { same = false; break; }
            if (same) return;
        }
        try {
            root.put("seen", new JSONArray(new ArrayList<>(now)));
            Store.write(c, FILE, root);
        } catch (Throwable ignored) { }
    }

    static List<String> seen(Context c) {
        ArrayList<String> out = new ArrayList<>();
        JSONArray a = Store.read(c, FILE).optJSONArray("seen");
        for (int i = 0; a != null && i < a.length(); i++) out.add(a.optString(i));
        return out;
    }

    /** The rows of the Studiewijzers page for these titles, with your own choices applied. */
    static List<StudiewijzerNames.Group> group(Context c, List<String> titles) {
        return StudiewijzerNames.group(titles, teachers(c), all(c));
    }

    /** How a title is read without your own choices (for "Automatisch: …"). */
    static StudiewijzerNames.Entry auto(Context c, List<String> titles, String title) {
        for (StudiewijzerNames.Group g : StudiewijzerNames.group(titles, teachers(c), null)) {
            for (StudiewijzerNames.Entry e : g.entries) if (e.title.equals(title)) return e;
        }
        return null;
    }

    /** Teacher codes as the timetable knows them (removed from titles). */
    static Set<String> teachers(Context c) {
        Set<String> teachers = new HashSet<>();
        try {
            Abbr.Table table = Abbr.table(c);
            for (String name : Abbr.seen(c, Abbr.TEACHERS)) { teachers.add(table.teacher(name)); teachers.add(Abbr.autoTeacher(name)); }
        } catch (Throwable ignored) { }
        return teachers;
    }

    /** Children left to right, wrapping to a new line when full (chips). */
    static final class Flow extends ViewGroup {
        private final int gap;
        Flow(Context c, int gap) { super(c); this.gap = gap; }

        @Override protected void onMeasure(int ws, int hs) {
            int max = Math.max(0, MeasureSpec.getSize(ws) - getPaddingLeft() - getPaddingRight());
            int x = 0, y = 0, lineH = 0, widest = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v.getVisibility() == GONE) continue;
                LayoutParams lp = v.getLayoutParams();
                v.measure(lp != null && lp.width >= 0 ? MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY) : MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST),
                    lp != null && lp.height >= 0 ? MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY) : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int w = v.getMeasuredWidth(), h = v.getMeasuredHeight();
                if (x > 0 && x + w > max) { x = 0; y += lineH + gap; lineH = 0; }
                x += w + gap;
                lineH = Math.max(lineH, h);
                widest = Math.max(widest, x - gap);
            }
            int padH = getPaddingLeft() + getPaddingRight();
            setMeasuredDimension(MeasureSpec.getMode(ws) == MeasureSpec.EXACTLY ? max + padH : widest + padH,
                y + lineH + getPaddingTop() + getPaddingBottom());
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int max = r - l - getPaddingLeft() - getPaddingRight();
            int x = 0, y = 0, lineH = 0, pl = getPaddingLeft(), pt = getPaddingTop();
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v.getVisibility() == GONE) continue;
                int w = v.getMeasuredWidth(), h = v.getMeasuredHeight();
                if (x > 0 && x + w > max) { x = 0; y += lineH + gap; lineH = 0; }
                v.layout(pl + x, pt + y, pl + x + w, pt + y + h);
                x += w + gap;
                lineH = Math.max(lineH, h);
            }
        }
    }

    private StudiewijzerOwn() { }
}

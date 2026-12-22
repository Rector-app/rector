package nl.magistermod;

import android.content.Context;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Upcoming lessons for the widget (files/mmplus/lessons.json), from the background
 * check and from the agenda whenever it loads a week (early.js -> bridge "mm:lessons").
 */
final class Lessons {
    static final class L {
        long start, end;
        String subject = "", location = "", hours = "";
        List<String> subjects = new ArrayList<>(), teachers = new ArrayList<>();
        boolean cancelled;
    }

    /** One raw API item ("afspraak") -> L. */
    static L from(JSONObject e) {
        L l = new L();
        l.start = Accounts.parseDate(e.optString("Start"));
        l.end = Accounts.parseDate(e.optString("Einde"));
        // as the agenda names them: the subjects, else the description ("biolv - doej - g1.biolv1")
        JSONArray vak = e.optJSONArray("Vakken");
        for (int i = 0; vak != null && i < vak.length(); i++) {
            JSONObject v = vak.optJSONObject(i);
            String n = v == null ? "" : Checker.cap(v.optString("Naam").trim());
            if (!n.isEmpty()) l.subjects.add(n);
        }
        if (l.subjects.isEmpty()) {
            String o = e.optString("Omschrijving", "").trim();
            if (!o.isEmpty() && !"null".equals(o)) l.subjects.add(o);
        }
        l.subject = l.subjects.isEmpty() ? "" : Checker.cap(String.join(", ", l.subjects));
        JSONArray doc = e.optJSONArray("Docenten");
        for (int i = 0; doc != null && i < doc.length(); i++) {
            JSONObject d = doc.optJSONObject(i);
            if (d == null) continue;
            String n = d.optString("Naam", "").trim();
            if (n.isEmpty() || "null".equals(n)) n = d.optString("Docentcode", "").trim();
            if (!n.isEmpty() && !"null".equals(n)) l.teachers.add(n);
        }
        String loc = e.optString("Lokatie", "");
        if ((loc.isEmpty() || "null".equals(loc)) && e.optJSONArray("Lokalen") != null && e.optJSONArray("Lokalen").length() > 0) {
            loc = e.optJSONArray("Lokalen").optJSONObject(0).optString("Naam");
        }
        l.location = "null".equals(loc) ? "" : loc;
        int a = e.optInt("LesuurVan"), b = e.optInt("LesuurTotMet");
        l.hours = a <= 0 ? "" : (b > a ? a + "e–" + b + "e uur" : a + "e uur");
        int st = e.optInt("Status");
        l.cancelled = st == 4 || st == 5;
        return l;
    }

    /** Replace what we know for [from, to) with these items. */
    static synchronized void store(Context c, JSONArray items, long from, long to) {
        try {
            long keepFrom = System.currentTimeMillis() - 86_400_000L, keepTo = System.currentTimeMillis() + 16 * 86_400_000L;
            JSONArray out = new JSONArray();
            java.util.LinkedHashSet<String> subj = new java.util.LinkedHashSet<>(), teach = new java.util.LinkedHashSet<>();
            JSONArray old = Store.read(c, Store.LESSONS).optJSONArray("items");
            for (int i = 0; old != null && i < old.length(); i++) {
                JSONObject o = old.getJSONObject(i);
                long s = o.optLong("s");
                if ((s < from || s >= to) && s >= keepFrom && s < keepTo) out.put(o);
            }
            for (int i = 0; i < items.length(); i++) {
                JSONObject e = items.getJSONObject(i);
                if (e.optBoolean("DuurtHeleDag")) continue;
                L l = from(e);
                subj.addAll(l.subjects);
                teach.addAll(l.teachers);
                if (l.start < from || l.start >= to || l.start < keepFrom || l.start >= keepTo) continue;
                JSONObject o = new JSONObject();
                o.put("s", l.start); o.put("e", l.end); o.put("t", l.subject);
                o.put("l", l.location); o.put("h", l.hours); o.put("c", l.cancelled);
                o.put("v", new JSONArray(l.subjects)); o.put("d", new JSONArray(l.teachers));
                out.put(o);
            }
            Abbr.see(c, subj, teach);
            JSONObject root = new JSONObject();
            root.put("items", out);
            root.put("at", System.currentTimeMillis());
            Store.write(c, Store.LESSONS, root);
        } catch (Throwable t) {
            android.util.Log.w("Rector", "lessons store", t);
        }
    }

    /** Lessons today, as far as we know? (Nothing known, or known for too long: maybe.) */
    static boolean maybeToday(Context c) {
        long at = Store.read(c, Store.LESSONS).optLong("at");
        List<L> all = load(c);
        if (all == null || System.currentTimeMillis() - at > 2 * 86_400_000L) return true;
        java.time.LocalDate today = java.time.LocalDate.now();
        long from = Checker.startOfDay(today), to = Checker.startOfDay(today.plusDays(1));
        for (L l : all) if (l.start < to && l.end > from) return true;
        return false;
    }

    /** Known lessons, by start time; null if we never had any data. */
    static List<L> load(Context c) {
        JSONObject root = Store.read(c, Store.LESSONS);
        JSONArray a = root.optJSONArray("items");
        if (a == null) return null;
        ArrayList<L> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            L l = new L();
            l.start = o.optLong("s"); l.end = o.optLong("e"); l.subject = o.optString("t");
            l.location = o.optString("l"); l.hours = o.optString("h"); l.cancelled = o.optBoolean("c");
            JSONArray v = o.optJSONArray("v"), d = o.optJSONArray("d");
            for (int k = 0; v != null && k < v.length(); k++) l.subjects.add(v.optString(k));
            for (int k = 0; d != null && k < d.length(); k++) l.teachers.add(d.optString(k));
            if (l.subjects.isEmpty() && !l.subject.isEmpty()) l.subjects.add(l.subject);
            out.add(l);
        }
        Collections.sort(out, (x, y) -> Long.compare(x.start, y.start));
        return out;
    }

    private Lessons() { }
}

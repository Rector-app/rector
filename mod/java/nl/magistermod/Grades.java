package nl.magistermod;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * This school year's grades with their weights, for the grade tools (GradeCard).
 *
 *  - grades: …/aanmeldingen/<id>/cijfers/cijferoverzichtvooraanmelding (one call, like
 *    the app's own Cijfers pages), kept in files/mmplus/grades.json for offline use
 *  - weights: …/cijfers/extracijferkolominfo/<kolom id>, one call per grade column (the
 *    app does the same when you open a subject); kept in weights.json, as weights hardly
 *    ever change once set
 *
 * Network calls must run off the main thread.
 */
final class Grades {
    private static final String TAG = "Rector";
    static final String FILE = "grades.json", WEIGHTS = "weights.json";
    /** Re-ask a known weight after this long (a teacher may still change it). */
    private static final long WEIGHT_MAX_AGE = 3L * 24 * 3600 * 1000;

    /** Written by the background check when it saw a new grade: {t}. */
    static final String NEW = "grades_new.json";
    /** Data younger than this is good enough when you come back to a page. */
    static final long RECENT = 10 * 60_000L;

    /** Is data fetched at t still good (recent, and no new grade was seen since)? */
    static boolean recent(Context c, long t) {
        long age = System.currentTimeMillis() - t;
        return age >= 0 && age < RECENT && Store.read(c, NEW).optLong("t") < t;
    }

    static final class G {
        String vak, periode, str, naam;
        int kolomId, soort, volg;
        boolean telt, herkansing, onder;   // onder: made of underlying columns (a retake column: best attempt counts)

        /** A retake column: the attempts are underneath, the best one counts. */
        boolean isRetake() { return herkansing && onder; }
        double value;               // NaN if not a number
        long date;                  // DatumIngevoerd (ms), 0 if unknown

        boolean isAverage() { return (soort >= 2 && soort <= 7) || soort == 13 || soort == 14; }
        /** A grade of its own that counts towards the average. */
        // (IsHerkansingKolom means "can be retaken", not "is a retake": those count normally)
        boolean counts() { return soort == 1 && telt && !Double.isNaN(value); }
    }

    static final class Data {
        final List<G> items;
        final long fetched;
        Data(List<G> items, long fetched) { this.items = items; this.fetched = fetched; }
    }

    // ---------------------------------------------------------------- cache

    static Data cached(Context c) {
        JSONObject o = Store.read(c, FILE);
        JSONArray a = o.optJSONArray("items");
        if (a == null) return null;
        ArrayList<G> list = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject j = a.optJSONObject(i);
            if (j == null) continue;
            G g = new G();
            g.vak = j.optString("v");
            g.periode = j.optString("p");
            g.str = j.optString("s");
            g.naam = j.optString("n");
            g.kolomId = j.optInt("k");
            g.soort = j.optInt("t");
            g.volg = j.optInt("o");
            g.telt = j.optBoolean("c");
            g.herkansing = j.optBoolean("h");
            g.onder = j.optBoolean("u");
            g.date = j.optLong("d");
            g.value = GradeColors.value(g.str);
            list.add(g);
        }
        return new Data(list, o.optLong("t"));
    }

    /** kolom id -> weight, as far as known. */
    static Map<Integer, Double> weights(Context c) {
        JSONObject o = Store.read(c, WEIGHTS);
        HashMap<Integer, Double> m = new HashMap<>();
        for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject e = o.optJSONObject(k);
            if (e != null && e.has("w")) try { m.put(Integer.parseInt(k), e.optDouble("w")); } catch (NumberFormatException ignored) { }
        }
        return m;
    }

    interface Change { void on(JSONObject o) throws Exception; }

    /** Change part of one of our files. Two threads do that (CijfersPage, GradeCard): one at a time, or one loses the other's. */
    private static synchronized void change(Context c, String file, Change what) throws Exception {
        JSONObject o = Store.read(c, file);
        what.on(o);
        Store.write(c, file, o);
    }

    // ---------------------------------------------------------------- network

    /** Fresh grades (stored for next time); throws when offline or not logged in. */
    static Data fetch(Context c) throws Exception {
        Accounts.Session s = session(c);
        int aid = aanmelding(c, s);
        JSONObject res = s.get("/personen/" + s.personId + "/aanmeldingen/" + aid
            + "/cijfers/cijferoverzichtvooraanmelding?actievePerioden=false&alleenBerekendeKolommen=false&alleenPTAKolommen=false");
        JSONArray items = res.optJSONArray("Items");
        JSONArray out = new JSONArray();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            JSONObject vak = it.optJSONObject("Vak"), per = it.optJSONObject("CijferPeriode"), kol = it.optJSONObject("CijferKolom");
            if (vak == null || per == null || kol == null) continue;
            JSONObject j = new JSONObject();
            j.put("v", vak.optString("Omschrijving"));
            j.put("p", per.optString("Naam"));
            j.put("s", it.optString("CijferStr"));
            j.put("n", kol.optString("KolomNaam"));
            j.put("k", kol.optInt("Id"));
            j.put("t", kol.optInt("KolomSoort"));
            j.put("o", kol.optInt("KolomVolgNummer"));
            j.put("h", kol.optBoolean("IsHerkansingKolom"));
            j.put("u", kol.optBoolean("HeeftOnderliggendeKolommen"));
            j.put("c", it.optBoolean("TeltMee", true) && !it.optBoolean("Vrijstelling") && !it.optBoolean("Inhalen")
                && !it.optBoolean("VakVrijstelling") && !it.optBoolean("VakOntheffing"));
            j.put("d", Accounts.parseDate(it.optString("DatumIngevoerd", "")));
            out.put(j);
        }
        change(c, FILE, o -> o.put("t", System.currentTimeMillis()).put("items", out));
        return cached(c);
    }

    /**
     * Weights for these grade columns: asks the ones not known yet (or not for a while).
     * Returns all known weights; missing ones stay missing when the network fails.
     */
    static Map<Integer, Double> fetchWeights(Context c, Collection<Integer> kolommen) {
        JSONObject o = Store.read(c, WEIGHTS), got = new JSONObject();
        long now = System.currentTimeMillis();
        try {
            Accounts.Session s = null;
            int aid = 0;
            for (Integer k : kolommen) {
                JSONObject e = o.optJSONObject(String.valueOf(k));
                if (e != null && now - e.optLong("t") < WEIGHT_MAX_AGE) continue;
                if (s == null) { s = session(c); aid = aanmelding(c, s); }
                JSONObject info = s.get("/personen/" + s.personId + "/aanmeldingen/" + aid + "/cijfers/extracijferkolominfo/" + k);
                JSONObject n = new JSONObject();
                n.put("w", info.optDouble("Weging", 0));
                n.put("t", now);
                got.put(String.valueOf(k), n);
            }
        } catch (Throwable t) {
            Log.i(TAG, "grades: weights: " + t);
        }
        if (got.length() > 0) try {
            change(c, WEIGHTS, w -> { for (java.util.Iterator<String> it = got.keys(); it.hasNext(); ) { String k = it.next(); w.put(k, got.get(k)); } });
        } catch (Exception e) { Log.w(TAG, "weights", e); }
        return weights(c);
    }

    private static Accounts.Session session(Context c) throws Exception {
        return Accounts.require(c);
    }

    /** The current enrolment (this school year); remembered until it ends. */
    private static int aanmelding(Context c, Accounts.Session s) throws Exception {
        JSONObject o = Store.read(c, FILE);
        String today = LocalDate.now().toString();
        if (o.optInt("aid") > 0 && today.compareTo(o.optString("aidEnd", "")) <= 0) return o.optInt("aid");
        JSONObject res = s.get("/leerlingen/" + s.personId + "/aanmeldingen?begin=" + today + "&einde=" + LocalDate.now().plusDays(1));
        // this endpoint answers in camelCase ("items", "id", "begin"); older ones in PascalCase
        JSONArray items = res.has("items") ? res.optJSONArray("items") : res.optJSONArray("Items");
        JSONObject best = null;
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject a = items.optJSONObject(i);
            if (a == null) continue;
            String b = any(a, "begin", "Begin"), e = any(a, "einde", "Einde");
            boolean now = (b.length() < 10 || b.substring(0, 10).compareTo(today) <= 0) && (e.length() < 10 || e.substring(0, 10).compareTo(today) >= 0);
            if (!now) continue;
            if (best == null || (main(a) && !main(best))) best = a;
        }
        if (best == null && items != null && items.length() > 0) best = items.optJSONObject(items.length() - 1);
        if (best == null) throw new Exception("no aanmelding");
        int id = best.has("id") ? best.optInt("id") : best.optInt("Id");
        if (id <= 0) throw new Exception("no aanmelding id");
        String end = any(best, "einde", "Einde");
        change(c, FILE, f -> f.put("aid", id).put("aidEnd", end.length() >= 10 ? end.substring(0, 10) : LocalDate.now().plusDays(7).toString()));
        return id;
    }

    private static String any(JSONObject o, String a, String b) { return o.has(a) ? o.optString(a, "") : o.optString(b, ""); }
    private static boolean main(JSONObject o) { return o.optBoolean("isHoofdAanmelding", o.optBoolean("IsHoofdAanmelding")); }

    // ---------------------------------------------------------------- the grades behind an average

    /** A grade that an average column is made of, with its weight (…/cijfers/gerelateerdekolommen/<kolom>). */
    static final class R {
        String naam, periode;
        double value, weight;
        boolean counts;
        int volg;
    }

    /** The grades behind average column {@code kolomId}: fresh (fetch) or as last fetched; null if never. */
    static List<R> related(Context c, int kolomId, boolean fetch) { return related(relatedAll(c), c, kolomId, fetch); }

    /** Everything related() has kept; for asking about many columns without reading the file each time. */
    static JSONObject relatedAll(Context c) { return Store.read(c, FILE).optJSONObject("rel"); }

    /**
     * As related(fetch), but only asks when this subject's grades changed since the last time, or
     * after a day (a weight can change without a grade changing). Opening Cijfers used to ask for every subject, every time.
     */
    static List<R> relatedFresh(Context c, G avg, Data d, boolean force) throws Exception {
        StringBuilder b = new StringBuilder();
        for (G g : d.items) if (avg.vak.equals(g.vak)) b.append(g.kolomId).append('=').append(g.str).append(g.telt).append(';');
        String sig = Integer.toHexString(b.toString().hashCode()), k = String.valueOf(avg.kolomId);
        JSONObject o = Store.read(c, FILE), info = o.optJSONObject("relInfo"), was = info == null ? null : info.optJSONObject(k);
        long now = System.currentTimeMillis();
        boolean ask = force || was == null || !sig.equals(was.optString("s")) || Math.abs(now - was.optLong("t")) > 24 * 3_600_000L
            || o.optJSONObject("rel") == null || !o.optJSONObject("rel").has(k);
        if (!ask) return related(o.optJSONObject("rel"), c, avg.kolomId, false);
        fetchRelated(c, avg.kolomId);
        change(c, FILE, f -> {
            JSONObject i = f.optJSONObject("relInfo");
            if (i == null) { i = new JSONObject(); f.put("relInfo", i); }
            i.put(k, new JSONObject().put("s", sig).put("t", now));
        });
        return related(c, avg.kolomId, false);
    }

    private static JSONArray fetchRelated(Context c, int kolomId) throws Exception {
        Accounts.Session s = session(c);
        JSONArray a = s.get("/personen/" + s.personId + "/cijfers/gerelateerdekolommen/" + kolomId).optJSONArray("Items");
        final JSONArray items = a == null ? new JSONArray() : a;
        change(c, FILE, f -> {
            JSONObject rel = f.optJSONObject("rel");
            if (rel == null) { rel = new JSONObject(); f.put("rel", rel); }
            rel.put(String.valueOf(kolomId), items);
        });
        return items;
    }

    /** From rel (relatedAll). */
    static List<R> related(JSONObject rel, Context c, int kolomId, boolean fetch) {
        JSONArray items = null;
        if (fetch) {
            try {
                items = fetchRelated(c, kolomId);
            } catch (Throwable t) {
                Log.i(TAG, "grades: related " + kolomId + ": " + t.getMessage());
            }
        }
        if (items == null && rel != null) items = rel.optJSONArray(String.valueOf(kolomId));
        if (items == null) return null;
        List<R> out = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject j = items.optJSONObject(i);
            if (j == null) continue;
            R r = new R();
            r.naam = j.optString("Kolomnaam", j.optString("Kolomkop", ""));
            r.periode = j.optString("Cijferperiode", "");
            r.value = GradeColors.value(j.optString("Cijfer", ""));
            r.weight = j.optDouble("Weegfactor", 0);
            r.volg = j.optInt("VolgNr", j.optInt("Kolomnr", i));
            r.counts = j.optBoolean("TeltMee", true) && j.optInt("SoortKolom", 1) == 1 && !Double.isNaN(r.value) && r.weight > 0;
            out.add(r);
        }
        return out;
    }
}

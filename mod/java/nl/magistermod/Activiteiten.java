package nl.magistermod;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Activiteiten (activities you sign up for, with parts: "onderdelen"), as the website has them:
 *   GET    /api/personen/{id}/activiteiten                      the list
 *   GET    /api/personen/{id}/activiteiten/{a}                  one
 *   GET    /api/personen/{id}/activiteiten/{a}/onderdelen       its parts
 *   POST   …/onderdelen/{o}/inschrijvingen                      sign up
 *   DELETE …/onderdelen/{o}/inschrijvingen                      sign out
 * Whether you may sign up follows the website (ActiviteitenService.isInschrijvenMogelijk).
 * The list is kept in files/mmplus/activiteiten.json (offline, and the menu's count).
 */
final class Activiteiten {
    static final String FILE = "activiteiten.json";

    static final class A {
        int id, aantal, min, max;
        String titel = "", details = "";
        long start, einde;
        JSONObject raw;

        boolean inPeriod() {
            long now = System.currentTimeMillis();
            return (start == 0 || now > start) && (einde == 0 || now < einde);
        }
        /** Signing up is still needed (or possible and nothing chosen yet). */
        boolean needsChoice() { return inPeriod() && aantal < Math.max(1, min); }
        /** Enough parts chosen (at least the minimum, at most the maximum). */
        boolean valid() { return aantal >= min && min != 0 && aantal <= max && max != 0; }
    }

    static final class D {
        int id, activiteitId, max, vrij;
        String titel = "", details = "";
        long start, einde;
        boolean ingeschreven, verplicht, opInTeSchrijven;
        JSONArray bijlagen = new JSONArray();
    }

    static A parse(JSONObject j) {
        A a = new A();
        a.raw = j;
        a.id = j.optInt("Id");
        a.titel = Opdrachten.str(j, "Titel");
        a.details = Opdrachten.str(j, "Details");
        a.aantal = j.optInt("AantalInschrijvingen");
        a.min = j.optInt("MinimumAantalInschrijvingenPerActiviteit");
        a.max = j.optInt("MaximumAantalInschrijvingenPerActiviteit");
        a.start = Accounts.parseDate(Opdrachten.str(j, "StartInschrijfdatum"));
        a.einde = Accounts.parseDate(Opdrachten.str(j, "EindeInschrijfdatum"));
        return a;
    }

    static D parseD(JSONObject j, A a) {
        D d = new D();
        d.id = j.optInt("Id");
        d.activiteitId = j.optInt("ActiviteitId", a == null ? 0 : a.id);
        d.titel = Opdrachten.str(j, "Titel");
        d.details = Opdrachten.str(j, "Details");
        d.max = j.optInt("MaxAantalDeelnemers");
        d.vrij = j.optInt("AantalPlaatsenBeschikbaar");
        d.ingeschreven = j.optBoolean("IsIngeschreven");
        d.verplicht = j.optBoolean("IsVerplichtIngeschreven");
        d.opInTeSchrijven = j.optBoolean("IsOpInTeSchrijven", true);
        d.start = Accounts.parseDate(Opdrachten.str(j, "StartInschrijfdatum"));
        d.einde = Accounts.parseDate(Opdrachten.str(j, "EindeInschrijfdatum"));
        if (d.start == 0 && a != null) d.start = a.start;
        if (d.einde == 0 && a != null) d.einde = a.einde;
        if (j.optJSONArray("Bijlagen") != null) d.bijlagen = j.optJSONArray("Bijlagen");
        return d;
    }

    /** As the website: in the period, not compulsory, room in your choices and in the part. */
    static boolean canChange(A a, D d) {
        long now = System.currentTimeMillis();
        boolean period = (d.start == 0 || now > d.start) && (d.einde == 0 || now < d.einde);
        boolean room = d.ingeschreven || a.aantal < a.max || a.max == 0;
        boolean seats = d.ingeschreven || d.vrij > 0 || d.max == 0;
        return d.opInTeSchrijven && period && !d.verplicht && room && seats;
    }

    // ---------------------------------------------------------------- network (not on the main thread)

    static List<A> cached(Context c) {
        JSONArray a = Store.read(c, FILE).optJSONArray("items");
        if (a == null) return null;
        List<A> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) if (a.optJSONObject(i) != null) out.add(parse(a.optJSONObject(i)));
        return out;
    }

    static long fetchedAt(Context c) { return Store.read(c, FILE).optLong("t"); }

    static List<A> fetch(Context c) throws Exception { return fetch(c, 0); }

    /** What we have if it's younger than age ms (or being fetched right now), else a new list. */
    static synchronized List<A> fetch(Context c, long age) throws Exception {
        long old = System.currentTimeMillis() - fetchedAt(c);
        if (old >= 0 && old < age) { List<A> have = cached(c); if (have != null) return have; }
        Accounts.Session s = session(c);
        JSONArray all = new JSONArray();
        int total = Integer.MAX_VALUE;
        for (int skip = 0, page = 0; skip < total && page < 10; page++) {
            JSONObject r = s.get("/personen/" + s.personId + "/activiteiten?skip=" + skip + "&top=50");
            JSONArray items = r.optJSONArray("Items");
            total = r.optInt("TotalCount", 0);
            if (items == null || items.length() == 0) break;
            for (int i = 0; i < items.length(); i++) all.put(items.get(i));
            skip += items.length();
        }
        Store.write(c, FILE, new JSONObject().put("t", System.currentTimeMillis()).put("items", all));
        return cached(c);
    }

    static A one(Context c, int id) throws Exception {
        Accounts.Session s = session(c);
        return parse(s.get("/personen/" + s.personId + "/activiteiten/" + id));
    }

    static List<D> onderdelen(Context c, A a) throws Exception {
        Accounts.Session s = session(c);
        JSONObject r = s.get("/personen/" + s.personId + "/activiteiten/" + a.id + "/onderdelen");
        JSONArray items = r.optJSONArray("Items");
        List<D> out = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) if (items.optJSONObject(i) != null) out.add(parseD(items.optJSONObject(i), a));
        return out;
    }

    /** Sign up for (on) or out of (off) a part. */
    static void inschrijven(Context c, A a, D d, boolean on) throws Exception {
        Accounts.Session s = session(c);
        String path = "/api/personen/" + s.personId + "/activiteiten/" + a.id + "/onderdelen/" + d.id + "/inschrijvingen";
        if (on) {
            s.call("POST", path, new JSONObject().put("persoonId", s.personId).put("activiteitId", a.id).put("onderdeelId", d.id).toString());
        } else {
            s.call("DELETE", path, null);
        }
    }

    /** The menu's count: activities that still need a choice and that you haven't opened yet. */
    static int openCount(Context c) {
        List<A> l = cached(c);
        if (l == null) return 0;
        JSONArray seen = Store.read(c, VIEWED).optJSONArray("ids");
        int n = 0;
        for (A a : l) if (a.needsChoice() && !has(seen, a.id)) n++;
        return n;
    }

    static final String VIEWED = "viewed_activiteiten.json";

    private static boolean has(JSONArray a, int id) {
        if (a != null) for (int i = 0; i < a.length(); i++) if (a.optInt(i) == id) return true;
        return false;
    }

    /** Opened in the app: no longer counted on the menu. */
    static void markViewed(Context c, int id) {
        JSONObject o = Store.read(c, VIEWED);
        JSONArray a = o.optJSONArray("ids");
        if (a == null) a = new JSONArray();
        if (has(a, id)) return;
        a.put(id);
        while (a.length() > 200) a.remove(0);
        try { o.put("ids", a); } catch (Exception e) { return; }
        Store.write(c, VIEWED, o);
    }

    private static Accounts.Session session(Context c) throws Exception {
        return Accounts.require(c);
    }

    private Activiteiten() { }
}

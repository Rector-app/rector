package nl.magistermod;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Opdrachten (ELO assignments) as the website has them, through the app's own login:
 *  - list:    GET /api/personen/{id}/opdrachten?skip&top&startdatum&einddatum (this school year)
 *  - detail:  GET /api/personen/{id}/opdrachten/{opdracht}  (Bijlagen, VersieNavigatieItems)
 *  - version: GET the Href of a VersieNavigatieItem (LeerlingOpmerking, LeerlingBijlagen,
 *             DocentOpmerking, FeedbackBijlagen, Beoordeling, …)
 *  - hand in: every file: POST /api/bestanden/upload {name} -> {storageId, uri}, PUT the file
 *             to uri; then PUT /api/personen/{id}/opdrachten/versie/{versie} with the comment
 *             and the files ({Id:0, Naam, ContentType, UniqueId: storageId}). Handing in again
 *             (OpnieuwInleveren) is a new version: POST …/opdrachten/{opdracht}/versie.
 * The website marks an opdracht "started" (GestartOp) when you open it; we only do that just
 * before handing in, as the website's flow always has it started by then.
 * The list is kept in files/mmplus/opdrachten.json (offline, and the menu's count).
 */
final class Opdrachten {
    private static final String TAG = "Rector";
    static final String FILE = "opdrachten.json";

    // Contracts.ELO.Opdrachten.Enums.OpdrachtStatus
    static final int GEEN = 0, BEOORDEELD = 1, GESTART = 2, HERKANSING = 3, INGELEVERD = 4, NIET_GESTART = 5,
        WACHT_OP_PLAGIAAT = 6, OPNIEUW_INLEVEREN = 7, NIET_INGELEVERD = 8;

    static final class O {
        int id, status, laatsteVersie;
        String titel = "", vak = "", omschrijving = "", beoordeling = "";
        long voor, ingeleverd, beoordeeld;
        boolean opnieuw, afgesloten, mag;
        JSONObject raw;

        /** Still to do (the website's "openstaand"). */
        boolean isOpen() {
            if (afgesloten) return false;
            switch (status) {
                case INGELEVERD: case WACHT_OP_PLAGIAAT: return opnieuw;
                case BEOORDEELD: return false;
                default: return true;
            }
        }
        boolean isLate() { return isOpen() && voor > 0 && voor < System.currentTimeMillis(); }
        /** Graded, but it has to be done again: that is what's left to do. */
        boolean isAgain() { return isOpen() && (status == HERKANSING || status == OPNIEUW_INLEVEREN); }
        boolean isGraded() { return status == BEOORDEELD || (beoordeling != null && !beoordeling.isEmpty()); }
    }

    static O parse(JSONObject j) {
        O o = new O();
        o.raw = j;
        o.id = j.optInt("Id");
        o.titel = str(j, "Titel");
        o.vak = str(j, "Vak");
        o.omschrijving = str(j, "Omschrijving");
        o.beoordeling = str(j, "Beoordeling");
        o.status = j.optInt("StatusLaatsteOpdrachtVersie");
        o.laatsteVersie = j.optInt("LaatsteOpdrachtVersienummer");
        o.voor = Accounts.parseDate(str(j, "InleverenVoor"));
        o.ingeleverd = Accounts.parseDate(str(j, "IngeleverdOp"));
        o.beoordeeld = Accounts.parseDate(str(j, "BeoordeeldOp"));
        o.opnieuw = j.optBoolean("OpnieuwInleveren");
        o.afgesloten = j.optBoolean("Afgesloten");
        o.mag = j.optBoolean("MagInleveren");
        return o;
    }

    static String str(JSONObject j, String k) {
        Object v = any(j, k);
        return v == null || v == JSONObject.NULL ? "" : String.valueOf(v);
    }

    /** A field by name, also when the server spells it in other case ("Verantwoordingtype"). */
    static Object any(JSONObject j, String k) {
        if (j == null) return null;
        if (j.has(k)) return j.opt(k);
        for (java.util.Iterator<String> it = j.keys(); it.hasNext(); ) { String n = it.next(); if (n.equalsIgnoreCase(k)) return j.opt(n); }
        return null;
    }

    static int integer(JSONObject j, String k) {
        Object v = any(j, k);
        if (v instanceof Number) return ((Number) v).intValue();
        try { return v == null ? 0 : Integer.parseInt(String.valueOf(v).trim()); } catch (NumberFormatException e) { return 0; }
    }

    static boolean bool(JSONObject j, String k) {
        Object v = any(j, k);
        return v instanceof Boolean ? (Boolean) v : v != null && "true".equalsIgnoreCase(String.valueOf(v));
    }

    // ---------------------------------------------------------------- list

    static final class Data {
        final List<O> items;
        final long fetched;
        Data(List<O> items, long fetched) { this.items = items; this.fetched = fetched; }
    }

    static Data cached(Context c) {
        JSONObject o = Store.read(c, FILE);
        JSONArray a = o.optJSONArray("items");
        if (a == null) return null;
        List<O> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) if (a.optJSONObject(i) != null) out.add(parse(a.optJSONObject(i)));
        return new Data(out, o.optLong("t"));
    }

    /** This school year's opdrachten, fresh (and stored). Network: not on the main thread. */
    static Data fetch(Context c) throws Exception { return fetch(c, 0); }

    /** What we have if it's younger than age ms (or being fetched right now), else a new list. */
    static synchronized Data fetch(Context c, long age) throws Exception {
        if (age > 0) {
            Data have = cached(c);
            long old = have == null ? -1 : System.currentTimeMillis() - have.fetched;
            if (old >= 0 && old < age) return have;
        }
        Accounts.Session s = session(c);
        LocalDate now = LocalDate.now();
        int y = now.getMonthValue() >= 8 ? now.getYear() : now.getYear() - 1;
        String range = "&startdatum=" + y + "-08-01&einddatum=" + (y + 1) + "-07-31";
        JSONArray all = new JSONArray();
        int total = Integer.MAX_VALUE;
        for (int skip = 0, page = 0; skip < total && page < 10; page++) {
            JSONObject r = s.get("/personen/" + s.personId + "/opdrachten?skip=" + skip + "&top=100" + range);
            JSONArray items = r.optJSONArray("Items");
            total = r.optInt("TotalCount", 0);
            if (items == null || items.length() == 0) break;
            for (int i = 0; i < items.length(); i++) all.put(items.get(i));
            skip += items.length();
        }
        Store.write(c, FILE, new JSONObject().put("t", System.currentTimeMillis()).put("items", all));
        return cached(c);
    }

    // ---------------------------------------------------------------- detail

    static final class Versie {
        int id, nummer, status;
        String leerlingOpmerking = "", docentOpmerking = "", beoordeling = "";
        long gestart, ingeleverd, beoordeeld, voor;
        boolean teLaat;
        JSONArray leerlingBijlagen = new JSONArray(), feedbackBijlagen = new JSONArray();
        JSONObject raw;
    }

    static final class Detail {
        O o;
        JSONArray bijlagen = new JSONArray();
        String docenten = "";
        final List<Versie> versies = new ArrayList<>();      // newest first
        Versie latest() { return versies.isEmpty() ? null : versies.get(0); }

        /** Handing in is possible now: a version that isn't handed in yet, or a new one may be made. */
        boolean canHandIn() {
            if (o == null || !o.mag || o.afgesloten) return false;
            Versie v = latest();
            if (v == null) return false;
            if (v.ingeleverd == 0) return true;
            return o.opnieuw && (o.voor == 0 || o.voor >= System.currentTimeMillis());
        }
        /** The hand-in makes a new version (handing in again). */
        boolean isNewVersion() { Versie v = latest(); return v != null && v.ingeleverd != 0; }
    }

    static Detail detail(Context c, int id) throws Exception {
        Accounts.Session s = session(c);
        JSONObject j = s.get("/personen/" + s.personId + "/opdrachten/" + id);
        Detail d = new Detail();
        d.o = parse(j);
        JSONArray b = j.optJSONArray("Bijlagen");
        if (b != null) d.bijlagen = b;
        JSONArray doc = j.optJSONArray("Docenten");
        List<String> names = new ArrayList<>();
        for (int i = 0; doc != null && i < doc.length(); i++) {
            JSONObject t = doc.optJSONObject(i);
            if (t == null) continue;
            String n = str(t, "Naam");
            if (n.isEmpty()) n = str(t, "Docentcode");
            if (!n.isEmpty()) names.add(n);
        }
        d.docenten = String.join(", ", names);
        JSONArray nav = j.optJSONArray("VersieNavigatieItems");
        for (int i = 0; nav != null && i < nav.length(); i++) {
            JSONObject n = nav.optJSONObject(i);
            String href = n == null ? null : link(n.optJSONArray("Links"), "Self");
            if (href == null) continue;
            try {
                d.versies.add(versie(s.getPath(href)));
            } catch (Throwable t) {
                // (without the newest version the page would take an older one for it, and hand in a new one)
                if (!(t instanceof Accounts.HttpError) || ((Accounts.HttpError) t).code >= 500 || ((Accounts.HttpError) t).code == 429) throw t;
                Log.i(TAG, "opdracht versie: " + t.getMessage());
            }
        }
        d.versies.sort((a, bb) -> Integer.compare(bb.nummer, a.nummer));
        return d;
    }

    static Versie versie(JSONObject j) {
        Versie v = new Versie();
        v.raw = j;
        v.id = j.optInt("Id");
        v.nummer = j.optInt("VersieNummer");
        v.status = j.optInt("Status");
        v.leerlingOpmerking = str(j, "LeerlingOpmerking");
        v.docentOpmerking = str(j, "DocentOpmerking");
        v.beoordeling = str(j, "Beoordeling");
        v.gestart = Accounts.parseDate(str(j, "GestartOp"));
        v.ingeleverd = Accounts.parseDate(str(j, "IngeleverdOp"));
        v.beoordeeld = Accounts.parseDate(str(j, "BeoordeeldOp"));
        v.voor = Accounts.parseDate(str(j, "InleverenVoor"));
        v.teLaat = j.optBoolean("IsTeLaat");
        if (j.optJSONArray("LeerlingBijlagen") != null) v.leerlingBijlagen = j.optJSONArray("LeerlingBijlagen");
        if (j.optJSONArray("FeedbackBijlagen") != null) v.feedbackBijlagen = j.optJSONArray("FeedbackBijlagen");
        return v;
    }

    /** The Href of the link with this Rel (else the first link). */
    static String link(JSONArray links, String rel) {
        if (links == null) return null;
        String first = null;
        for (int i = 0; i < links.length(); i++) {
            JSONObject l = links.optJSONObject(i);
            if (l == null || str(l, "Href").isEmpty()) continue;
            if (first == null) first = str(l, "Href");
            if (rel.equalsIgnoreCase(str(l, "Rel"))) return str(l, "Href");
        }
        return first;
    }

    // ---------------------------------------------------------------- hand in

    /** A file picked to hand in. */
    static final class Upload {
        String name, type;
        long size = -1;
        android.net.Uri uri;
    }

    interface Progress { void on(String what); }

    /**
     * Hand in: upload the files, then send the version with the comment and all files.
     * {@code keep}: files of this version that were uploaded before and stay.
     */
    static void handIn(Context c, Detail d, String comment, JSONArray keep, List<Upload> files, Progress p) throws Exception {
        Accounts.Session s = session(c);
        JSONArray bijlagen = new JSONArray();
        for (int i = 0; keep != null && i < keep.length(); i++) bijlagen.put(keep.get(i));
        int n = 0;
        for (Upload u : files) {
            n++;
            final String label = files.size() == 1 ? "Bestand uploaden" : "Bestand " + n + " van " + files.size() + " uploaden";
            p.on(label + "…");
            JSONObject req = s.call("POST", "/api/bestanden/upload", new JSONObject().put("name", u.name).toString());
            String storageId = str(req, "storageId"), uri = str(req, "uri");
            if (storageId.isEmpty() || uri.isEmpty()) throw new Accounts.HttpError(0, "Magister gaf geen plek om het bestand op te slaan");
            // the storage wants to know the size first; some apps don't say it: make a copy then
            java.io.File copy = null;
            try {
                if (u.size < 0) { copy = java.io.File.createTempFile("upload", null, c.getCacheDir()); u.size = copyTo(c, u, copy); }
            } catch (java.io.IOException | SecurityException e) {
                if (copy != null) copy.delete();
                throw new Accounts.HttpError(0, "\"" + u.name + "\" kan niet worden gelezen");
            }
            try (InputStream in = open(c, u, copy)) {
                final long total = u.size;
                final long[] last = { 0 };
                Accounts.Session.putBlob(uri, in, u.size, u.type, done -> {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (total <= 0 || now - last[0] < 250) return;
                    last[0] = now;
                    p.on(label + " · " + Math.min(99, done * 100 / total) + "%");
                });
            } finally {
                if (copy != null) copy.delete();
            }
            bijlagen.put(new JSONObject().put("Id", 0).put("Naam", u.name)
                .put("ContentType", u.type == null ? "application/octet-stream" : u.type).put("UniqueId", storageId));
        }
        p.on("Inleveren…");
        Versie v = d.latest();
        String now = Instant.now().toString();
        if (!d.isNewVersion()) {
            JSONObject body = new JSONObject(v.raw.toString());
            body.put("Titel", d.o.titel);
            body.put("OpdrachtId", d.o.id);
            if (v.gestart == 0 && (v.status == NIET_GESTART || v.status == GEEN)) {
                // started first, as the website does when you open it
                JSONObject start = new JSONObject(body.toString()).put("GestartOp", now).put("Status", GESTART);
                s.call("PUT", "/api/personen/" + s.personId + "/opdrachten/versie/" + v.id, start.toString());
                body.put("GestartOp", now).put("Status", GESTART);
            }
            body.put("LeerlingOpmerking", comment);
            body.put("LeerlingBijlagen", bijlagen);
            s.call("PUT", "/api/personen/" + s.personId + "/opdrachten/versie/" + v.id, body.toString());
        } else {
            JSONObject body = new JSONObject()
                .put("Id", -1)
                .put("Links", d.o.raw.optJSONArray("Links") != null ? d.o.raw.optJSONArray("Links") : new JSONArray())
                .put("Titel", d.o.titel).put("Vak", d.o.vak)
                .put("Status", OPNIEUW_INLEVEREN)
                .put("OpdrachtId", d.o.id)
                .put("LeerlingOpmerking", comment)
                .put("DocentOpmerking", JSONObject.NULL)
                .put("LeerlingBijlagen", bijlagen)
                .put("FeedbackBijlagen", JSONObject.NULL)
                .put("GestartOp", now)
                .put("InleverenVoor", d.o.raw.opt("InleverenVoor"))
                .put("IngeleverdOp", JSONObject.NULL)
                .put("Beoordeling", JSONObject.NULL)
                .put("BeoordeeldOp", JSONObject.NULL)
                .put("VersieNummer", v.nummer + 1)
                .put("IsTeLaat", JSONObject.NULL);
            s.call("POST", "/api/personen/" + s.personId + "/opdrachten/" + d.o.id + "/versie", body.toString());
        }
    }

    private static InputStream open(Context c, Upload u, java.io.File copy) throws Exception {
        try {
            InputStream in = copy != null ? new java.io.FileInputStream(copy) : c.getContentResolver().openInputStream(u.uri);
            if (in != null) return in;
        } catch (java.io.IOException | SecurityException ignored) { }
        throw new Accounts.HttpError(0, "\"" + u.name + "\" kan niet worden gelezen");
    }

    private static long copyTo(Context c, Upload u, java.io.File to) throws java.io.IOException {
        try (InputStream in = c.getContentResolver().openInputStream(u.uri); java.io.OutputStream out = new java.io.FileOutputStream(to)) {
            if (in == null) throw new java.io.IOException("no stream");
            byte[] buf = new byte[64 * 1024];
            long n = 0;
            for (int k; (k = in.read(buf)) > 0; ) { out.write(buf, 0, k); n += k; }
            return n;
        }
    }

    // ---------------------------------------------------------------- menu count

    /** Open ones whose deadline hasn't passed (for the menu's badge). */
    static int openCount(Context c) {
        Data d = cached(c);
        if (d == null) return 0;
        int n = 0;
        for (O o : d.items) if (o.isOpen() && o.mag && !o.isLate()) n++;
        return n;
    }

    private static Accounts.Session session(Context c) throws Exception {
        return Accounts.require(c);
    }

    private Opdrachten() { }
}

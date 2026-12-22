package nl.magistermod;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.Iterator;

/**
 * More notifications from the background check (Checker, ":mmbg" process), each with a
 * switch in Instellingen and a channel of its own:
 *  - roosterwijzigingen: a lesson in the coming days moved to another room or time
 *  - opdrachten: a new one, the deadline within 24 hours, feedback / a grade
 *  - activiteiten: signing up opened, or closes within 24 hours
 *  - afwezigheid: a new absence was registered (to catch mistakes early)
 * Every kind remembers what it has seen (files/mmplus/seen_*.json); the first run only
 * remembers, so installing doesn't bring a flood. No message notifications: Magister's own
 * push already brings those.
 */
final class Notify {
    private static final String TAG = "Rector";
    static final String CH_CHANGES = "mm_changes", CH_MESSAGES = "mm_messages", CH_OPDRACHTEN = "mm_opdrachten",
        CH_ACTIVITEITEN = "mm_activiteiten", CH_ABSENCES = "mm_absences";

    /** Setting key, channel, name, description, default. */
    static final String[][] KINDS = {
        { "changes", CH_CHANGES, "Roosterwijzigingen", "Een les verhuist naar een ander lokaal of tijdstip" },
        { "opdrachten", CH_OPDRACHTEN, "Opdrachten", "Nieuwe opdracht, deadline binnen 24 uur, feedback of cijfer" },
        { "activiteiten", CH_ACTIVITEITEN, "Activiteiten", "Inschrijven is open, of sluit binnen 24 uur" },
        { "absences", CH_ABSENCES, "Afwezigheid", "Als er een nieuwe afwezigheid wordt geregistreerd" },
    };

    static boolean on(Context c, String key) { return Store.read(c, Store.SETTINGS).optBoolean("n_" + key, true); }
    static void set(Context c, String key, boolean v) { Store.putSetting(c, "n_" + key, v); }

    /** What each kind has seen. */
    static String seenFile(String key) { return "seen_" + ("changes".equals(key) ? "rooster" : key) + ".json"; }

    /** May Rector show notifications? (The permission only exists since Android 13; asking for it before always says no.) */
    static boolean allowed(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        return nm != null && nm.areNotificationsEnabled();
    }

    static boolean anyOn(Context c) {
        for (String[] k : KINDS) if (on(c, k[0])) return true;
        return false;
    }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.deleteNotificationChannel(CH_MESSAGES);                  // from versions with message notifications
        for (String[] k : KINDS) {
            NotificationChannel ch = new NotificationChannel(k[1], k[2], NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription(k[3]);
            nm.createNotificationChannel(ch);
        }
    }

    /** The background check: everything switched on (each on its own; one failing doesn't stop the rest). */
    static void run(Context c, Accounts.Session s, JSONArray afspraken, boolean asked) {
        if (on(c, "changes") && afspraken != null) try { changes(c, afspraken); } catch (Throwable t) { Log.i(TAG, "changes: " + t); }
        if (on(c, "opdrachten")) try { opdrachten(c, asked); } catch (Throwable t) { Log.i(TAG, "opdrachten: " + t); }
        if (on(c, "activiteiten")) try { activiteiten(c, asked); } catch (Throwable t) { Log.i(TAG, "activiteiten: " + t); }
        if (on(c, "absences")) try { absences(c, s); } catch (Throwable t) { Log.i(TAG, "absences: " + t); }
    }

    // ---------------------------------------------------------------- roosterwijzigingen

    private static void changes(Context c, JSONArray items) throws Exception {
        String file = "seen_rooster.json";
        boolean first = !Store.exists(c, file);
        JSONObject seen = Store.read(c, file);
        long now = System.currentTimeMillis(), soon = now + 3L * 86_400_000L;
        Abbr.Table abbr = null;
        JSONObject next = new JSONObject();
        for (int i = 0; i < items.length(); i++) {
            JSONObject e = items.getJSONObject(i);
            int st = e.optInt("Status");
            if (st == 4 || st == 5) continue;                      // cancelled: the other notification
            long start = Accounts.parseDate(e.optString("Start")), end = Accounts.parseDate(e.optString("Einde"));
            if (end < now) continue;
            Lessons.L l = Lessons.from(e);
            String id = String.valueOf(e.optLong("Id"));
            JSONObject was = seen.optJSONObject(id);
            // a change further ahead than 3 days: keep the old times and room, so it's reported once it's near
            boolean later = !first && was != null && start > soon;
            next.put(id, later ? was : new JSONObject().put("s", start).put("e", end).put("l", l.location));
            if (first || was == null || start > soon) continue;
            boolean room = !was.optString("l").equals(l.location) && !l.location.isEmpty();
            boolean time = was.optLong("s") != start || was.optLong("e") != end;
            if (!room && !time) continue;
            if (abbr == null) abbr = Abbr.table(c);
            String what = abbr.subjects(l.subjects);
            if (what.isEmpty()) what = l.subject;
            String[] n = changeNote(what, room, time, start, end, l.location, was.optString("l"), was.optLong("s"));
            post(c, CH_CHANGES, ("ch" + id).hashCode(), n[0], n[1], "Agenda");
        }
        Store.write(c, file, next);
    }

    /** Title and text of a "lesson moved" notification. */
    static String[] changeNote(String what, boolean room, boolean time, long start, long end, String location, String oldLocation, long oldStart) {
        return new String[] { (room && time ? "Gewijzigd: " : room ? "Ander lokaal: " : "Andere tijd: ") + what,
            Checker.day(start) + " · " + Checker.hm(start) + "–" + Checker.hm(end)
                + (location.isEmpty() ? "" : " · " + location)
                + (room && !oldLocation.isEmpty() ? " (was " + oldLocation + ")" : "")
                + (time && !room ? " (was " + Checker.hm(oldStart) + ")" : "") };
    }

    // ---------------------------------------------------------------- opdrachten

    static String[] opdrachtNewNote(String vak, String titel, long voor) {
        return new String[] { "Nieuwe opdracht" + (vak.isEmpty() ? "" : " · " + vak),
            titel + (voor > 0 ? " — inleveren " + Checker.day(voor).toLowerCase(java.util.Locale.ROOT) + " " + Checker.hm(voor) : "") };
    }

    static String[] opdrachtDeadlineNote(String vak, String titel, long voor, long now) {
        return new String[] { "Inleveren vóór " + Checker.hm(voor) + tomorrow(voor, now),
            titel + (vak.isEmpty() ? "" : " · " + vak) };
    }

    /** " morgen" when t is on the day after now. */
    static String tomorrow(long t, long now) {
        java.time.ZoneId z = java.time.ZoneId.systemDefault();
        return java.time.Instant.ofEpochMilli(t).atZone(z).toLocalDate().equals(java.time.Instant.ofEpochMilli(now).atZone(z).toLocalDate().plusDays(1)) ? " morgen" : "";
    }

    static String[] opdrachtGradedNote(String titel, String beoordeling) {
        return new String[] { "Beoordeeld: " + titel, beoordeling.isEmpty() ? "Je docent heeft feedback gegeven"
            : "Beoordeling: " + beoordeling.replace('.', ',') };
    }

    /** These lists don't change by the minute: once an hour is enough for them (also counting what the app fetched). */
    private static final long HOURLY = 50 * 60_000L;

    private static void opdrachten(Context c, boolean asked) throws Exception {
        Opdrachten.Data d = asked ? null : Opdrachten.cached(c);
        if (d == null || Math.abs(System.currentTimeMillis() - d.fetched) > HOURLY) d = Opdrachten.fetch(c);
        String file = "seen_opdrachten.json";
        boolean first = !Store.exists(c, file);
        JSONObject seen = Store.read(c, file);
        long now = System.currentTimeMillis();
        for (Opdrachten.O o : d.items) {
            String id = String.valueOf(o.id);
            JSONObject was = seen.optJSONObject(id);
            JSONObject is = new JSONObject().put("b", o.beoordeling).put("bo", o.beoordeeld)
                .put("dl", was != null && was.optBoolean("dl") && o.voor == was.optLong("v")).put("v", o.voor);
            String vak = o.vak.isEmpty() ? "" : StudiewijzerNames.subjectName(o.vak);
            int nid = ("op" + id).hashCode();
            if (!first && was == null && o.isOpen()) {
                String[] n = opdrachtNewNote(vak, o.titel, o.voor);
                post(c, CH_OPDRACHTEN, nid, n[0], n[1], "Opdrachten");
            }
            // the deadline within 24 hours, not handed in yet (once per deadline)
            if (!first && o.isOpen() && o.mag && o.ingeleverd == 0 && o.voor > now && o.voor - now < 86_400_000L && !is.optBoolean("dl")) {
                is.put("dl", true);
                String[] n = opdrachtDeadlineNote(vak, o.titel, o.voor, now);
                post(c, CH_OPDRACHTEN, nid + 1, n[0], n[1], "Opdrachten");
            }
            // feedback or a grade came in
            if (!first && was != null && (o.beoordeeld != was.optLong("bo") && o.beoordeeld > 0 || !o.beoordeling.equals(was.optString("b")) && !o.beoordeling.isEmpty())) {
                String[] n = opdrachtGradedNote(o.titel, o.beoordeling);
                post(c, CH_OPDRACHTEN, nid + 2, n[0], n[1], "Opdrachten");
            }
            seen.put(id, is);
        }
        Store.write(c, file, seen);
    }

    // ---------------------------------------------------------------- activiteiten

    private static void activiteiten(Context c, boolean asked) throws Exception {
        java.util.List<Activiteiten.A> l = asked || Math.abs(System.currentTimeMillis() - Activiteiten.fetchedAt(c)) > HOURLY ? null : Activiteiten.cached(c);
        if (l == null) l = Activiteiten.fetch(c);
        String file = "seen_activiteiten.json";
        boolean first = !Store.exists(c, file);
        JSONObject seen = Store.read(c, file);
        long now = System.currentTimeMillis();
        for (Activiteiten.A a : l) {
            String id = String.valueOf(a.id);
            JSONObject was = seen.optJSONObject(id);
            JSONObject is = was != null ? was : new JSONObject();
            int nid = ("ac" + id).hashCode();
            if (a.inPeriod() && !is.optBoolean("open")) {
                is.put("open", true);
                if (!first) { String[] n = activiteitOpenNote(a.titel, a.einde); post(c, CH_ACTIVITEITEN, nid, n[0], n[1], "Activiteiten"); }
            }
            if (a.needsChoice() && a.einde > now && a.einde - now < 86_400_000L && !is.optBoolean("closing")) {
                is.put("closing", true);
                if (!first) { String[] n = activiteitClosingNote(a.titel, a.einde, now); post(c, CH_ACTIVITEITEN, nid + 1, n[0], n[1], "Activiteiten"); }
            }
            seen.put(id, is);
        }
        Store.write(c, file, seen);
    }

    static String[] activiteitOpenNote(String titel, long einde) {
        return new String[] { "Inschrijven geopend",
            titel + (einde > 0 ? " — tot " + Checker.day(einde).toLowerCase(java.util.Locale.ROOT) + " " + Checker.hm(einde) : "") };
    }

    static String[] activiteitClosingNote(String titel, long einde, long now) {
        return new String[] { "Inschrijven sluit" + tomorrow(einde, now) + " om " + Checker.hm(einde), titel + " — je hebt nog niets gekozen" };
    }

    // ---------------------------------------------------------------- afwezigheid

    static String[] absenceNote(int type, long start, int uur, String les, boolean geoorloofd) {
        return new String[] { type(type) + " geregistreerd",
            (start > 0 ? Checker.day(start) : "") + (uur > 0 ? " · " + uur + "e uur" : "") + (les.isEmpty() ? "" : " · " + les)
                + (geoorloofd ? " · geoorloofd" : "") };
    }

    private static final String[] TYPES = { "", "Afwezig", "Te laat", "Ziek", "Uitgestuurd", "Aanwezig", "Vrijstelling",
        "Materiaal vergeten", "Huiswerk vergeten" };

    static String type(int t) { return t > 0 && t < TYPES.length ? TYPES[t] : "Afwezigheid"; }

    private static final String[] TYPE_NAMES = { "none", "absent", "telaat", "ziek", "uitgestuurd", "present", "vrijstelling",
        "materiaalvergeten", "huiswerkvergeten" };

    /** VerantwoordingType of an absence: a number, or its name ("Telaat"), in any spelling of the key. */
    static int absenceType(JSONObject a) {
        Object v = Opdrachten.any(a, "VerantwoordingType");
        if (v instanceof Number) return ((Number) v).intValue();
        String s = v == null ? "" : String.valueOf(v).trim().toLowerCase(java.util.Locale.ROOT).replace(" ", "");
        for (int i = 0; i < TYPE_NAMES.length; i++) if (TYPE_NAMES[i].equals(s)) return i;
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return 0; }
    }

    static JSONArray absences(Context c, Accounts.Session s, LocalDate from, LocalDate to) throws Exception {
        JSONArray items = s.get("/personen/" + s.personId + "/absenties?van=" + from + "&tot=" + to).optJSONArray("Items");
        return items == null ? new JSONArray() : items;
    }

    private static void absences(Context c, Accounts.Session s) throws Exception {
        LocalDate today = LocalDate.now();
        JSONArray items = absences(c, s, today.minusDays(21), today.plusDays(1));
        String file = "seen_absences.json";
        boolean first = !Store.exists(c, file);
        JSONObject seen = Store.read(c, file);
        JSONArray ids = seen.optJSONArray("ids");
        if (ids == null) ids = new JSONArray();
        java.util.HashSet<Integer> known = new java.util.HashSet<>();
        for (int i = 0; i < ids.length(); i++) known.add(ids.optInt(i));
        for (int i = 0; i < items.length(); i++) {
            JSONObject a = items.optJSONObject(i);
            if (a == null || known.contains(a.optInt("Id"))) continue;
            known.add(a.optInt("Id"));
            ids.put(a.optInt("Id"));
            if (first) continue;
            int t = absenceType(a);
            if (t == 5) continue;                                          // "present": nothing to report
            long start = Accounts.parseDate(Opdrachten.str(a, "Start"));
            JSONObject af = a.optJSONObject("Afspraak");
            String les = af == null ? "" : af.optString("Omschrijving", "");
            int uur = Opdrachten.integer(a, "Lesuur");
            String[] n = absenceNote(t, start, uur, les, Opdrachten.bool(a, "Geoorloofd"));
            post(c, CH_ABSENCES, ("ab" + a.optInt("Id")).hashCode(), n[0], n[1], "Afwezigheid");
        }
        while (ids.length() > 400) ids.remove(0);
        Store.write(c, file, seen.put("ids", ids));
    }

    // ---------------------------------------------------------------- posting

    static void post(Context c, String channel, int id, String title, String text, String open, Notification.Action... actions) {
        if (!allowed(c)) return;
        channels(c);
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("mmplus://open/" + open))
            .setClass(c, ShortcutActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, id, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(c, channel)
            .setSmallIcon(Checker.icon(c))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setColor(Theme.accentFor(c))
            .setAutoCancel(true)
            .setContentIntent(pi);
        for (Notification.Action a : actions) if (a != null) b.addAction(a);
        c.getSystemService(NotificationManager.class).notify(channel, id, b.build());
        Log.i(TAG, "notified: " + title);
    }

    private Notify() { }
}

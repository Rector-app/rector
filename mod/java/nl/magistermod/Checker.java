package nl.magistermod;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Background check (runs in the ":mmbg" process, see Bg): cancelled lessons and new
 * grades -> notifications, and the timetable for the widget. One job at a time,
 * re-planned after every run: often on school mornings, rarely at night.
 */
public final class Checker extends JobService {
    private static final String TAG = "Rector";
    static final int JOB_ID = 0x6d6d0001, JOB_NOW = 0x6d6d0002;
    static final String CH_CANCELLED = "mm_cancelled", CH_GRADES = "mm_grades";

    @Override public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            try { run(getApplicationContext(), params.getJobId() == JOB_NOW); }
            catch (Throwable t) { Log.w(TAG, "check failed: " + t, t); }
            finally {
                schedule(getApplicationContext());
                jobFinished(params, false);
            }
        }, "mm-check").start();
        return true;
    }

    /** Android stops a check (network gone, …): try again later, or the chain of checks would end here. */
    @Override public boolean onStopJob(JobParameters params) { return true; }

    // ---------------------------------------------------------------- planning

    /** Minutes until the next check, from the local time. */
    static long nextDelayMinutes(LocalDateTime now) { return nextDelayMinutes(now, true); }

    /** school: are there lessons today? In a holiday there is little to miss: like the weekend. */
    static long nextDelayMinutes(LocalDateTime now, boolean school) {
        DayOfWeek d = now.getDayOfWeek();
        LocalTime t = now.toLocalTime();
        boolean weekend = d == DayOfWeek.SATURDAY || d == DayOfWeek.SUNDAY;
        if (!weekend) {
            if (t.isBefore(LocalTime.of(6, 0))) return untilNext(now, 6, 0);
            if (!school && t.isBefore(LocalTime.of(22, 0))) return 120;
            if (t.isBefore(LocalTime.of(8, 30))) return 15;      // before school: cancellations
            if (t.isBefore(LocalTime.of(16, 30))) return 30;
            if (t.isBefore(LocalTime.of(22, 0))) return 60;
            return d == DayOfWeek.FRIDAY ? untilNext(now, 9, 0) : untilNext(now, 6, 0);
        }
        if (t.isBefore(LocalTime.of(9, 0))) return untilNext(now, 9, 0);
        if (t.isBefore(LocalTime.of(22, 0))) return d == DayOfWeek.SUNDAY && !t.isBefore(LocalTime.of(18, 0)) ? 60 : 120;
        return d == DayOfWeek.SUNDAY ? untilNext(now, 6, 0) : untilNext(now, 9, 0);
    }

    private static long untilNext(LocalDateTime now, int h, int m) {
        LocalDateTime at = now.toLocalDate().atTime(h, m);
        if (!at.isAfter(now)) at = at.plusDays(1);
        return Math.max(1, java.time.Duration.between(now, at).toMinutes());
    }

    static boolean wanted(Context c) {
        if (Store.notifyCancelled(c) || Store.gradeMode(c) != Store.GRADES_OFF || Notify.anyOn(c)) return true;
        return NextLessonWidget.placed(c) || DayWidget.placed(c);
    }

    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        if (!wanted(c)) { js.cancel(JOB_ID); return; }
        long min = nextDelayMinutes(LocalDateTime.now(), Lessons.maybeToday(c));
        long ms = min * 60_000L;
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(c, Checker.class))
            .setMinimumLatency(ms)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build();
        js.schedule(job);
        Log.i(TAG, "next check in " + min + " min");
    }

    /** App start: make sure a check is planned. */
    static void ensure(Context c) {
        try {
            JobScheduler js = c.getSystemService(JobScheduler.class);
            if (js != null && js.getPendingJob(JOB_ID) == null) schedule(c);
        } catch (Throwable t) { Log.w(TAG, "check schedule", t); }
    }

    /** "Nu controleren" in the settings. */
    static void now(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        js.schedule(new JobInfo.Builder(JOB_NOW, new ComponentName(c, Checker.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build());
    }

    // ---------------------------------------------------------------- the check

    /** asked: "Nu controleren", so everything fresh. */
    static void run(Context c, boolean asked) throws Exception {
        if (!wanted(c)) return;
        if (Accounts.follow(c)) { NextLessonWidget.refresh(c); DayWidget.refresh(c); }
        forgetWhatIsOff(c);
        Accounts.Session s = Accounts.obtain(c);
        if (s == null) { status(c, "geen sessie"); return; }
        // every part on its own: one that fails doesn't stop the rest
        String problem = null;
        LocalDate today = LocalDate.now();
        JSONArray items = null;
        boolean lessons = Store.notifyCancelled(c) || Notify.on(c, "changes") || NextLessonWidget.placed(c) || DayWidget.placed(c);
        if (lessons) try {
            items = s.get("/personen/" + s.personId + "/afspraken?van=" + today + "&tot=" + today.plusDays(15)).optJSONArray("Items");
            if (items != null && same(c, s)) {
                Lessons.store(c, items, startOfDay(today), startOfDay(today.plusDays(15)));
                NextLessonWidget.refresh(c);
                DayWidget.refresh(c);
                if (Store.notifyCancelled(c)) cancelled(c, items);
            }
        } catch (Throwable t) {
            problem = Accounts.problem(t);
            Log.w(TAG, "check: lessons: " + t);
        }
        int nc = 0;
        for (int i = 0; items != null && i < items.length(); i++) { int st = items.getJSONObject(i).optInt("Status"); if (st == 4 || st == 5) nc++; }
        String g = "-";
        if (Store.gradeMode(c) != Store.GRADES_OFF) try {
            JSONObject res = s.get("/personen/" + s.personId + "/cijfers/laatste?top=50&skip=0");
            JSONArray gi = res.optJSONArray("items") != null ? res.optJSONArray("items") : res.optJSONArray("Items");
            g = gi == null ? "? keys=" + res.names() : gi.length() + (gi.length() > 0 ? " e.g. keys=" + gi.getJSONObject(0).names() : "");
            if (same(c, s)) grades(c, res);
        } catch (Throwable t) {
            problem = Accounts.problem(t);
            Log.w(TAG, "check: grades: " + t);
        }
        if (!same(c, s)) { Log.i(TAG, "check: another account chosen, stopped"); return; }
        Notify.run(c, s, items, asked);
        status(c, problem == null ? "ok" : problem);
        Log.i(TAG, "check ok: " + (items == null ? 0 : items.length()) + " appointments, " + nc + " cancelled, grades " + g);
    }

    /** Another account chosen while we were asking: these answers must not end up in its files. */
    private static boolean same(Context c, Accounts.Session s) {
        String now = Accounts.chosenId(c);
        return now == null || now.equalsIgnoreCase(s.account);
    }

    /**
     * What is switched off forgets what it has seen: switching it on again starts over (the first
     * check only remembers), instead of reporting everything of the time in between.
     */
    static void forgetWhatIsOff(Context c) {
        if (!Store.notifyCancelled(c)) Store.delete(c, Store.SEEN_CANCELLED);
        if (Store.gradeMode(c) == Store.GRADES_OFF) Store.delete(c, Store.SEEN_GRADES);
        for (String[] k : Notify.KINDS) if (!Notify.on(c, k[0])) Store.delete(c, Notify.seenFile(k[0]));
    }

    static long startOfDay(LocalDate d) { return d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(); }

    private static void status(Context c, String what) {
        try {
            JSONObject st = new JSONObject();
            st.put("at", System.currentTimeMillis());
            st.put("result", what);
            Store.write(c, Store.STATUS, st);
        } catch (Throwable ignored) { }
    }

    // ---------------------------------------------------------------- cancelled lessons

    private static void cancelled(Context c, JSONArray items) throws Exception {
        boolean first = !Store.exists(c, Store.SEEN_CANCELLED);
        JSONObject seen = Store.read(c, Store.SEEN_CANCELLED);
        long now = System.currentTimeMillis();
        Abbr.Table abbr = null;
        for (int i = 0; i < items.length(); i++) {
            JSONObject e = items.getJSONObject(i);
            int st = e.optInt("Status");
            if (st != 4 && st != 5) continue;
            long start = Accounts.parseDate(e.optString("Start")), end = Accounts.parseDate(e.optString("Einde"));
            if (end < now) continue;
            String id = String.valueOf(e.optLong("Id"));
            if (seen.has(id)) continue;
            seen.put(id, end);
            if (!first) {
                Lessons.L l = Lessons.from(e);
                if (abbr == null) abbr = Abbr.table(c);
                String what = abbr.subjects(l.subjects), who = abbr.teachers(l.teachers);
                if (what.isEmpty()) what = l.subject;
                String[] n = cancelledNote(what, who, start, end, l.hours, l.location);
                post(c, CH_CANCELLED, (int) (e.optLong("Id") & 0x7fffffff), n[0], n[1], start);
            }
        }
        for (Iterator<String> it = seen.keys(); it.hasNext(); ) {
            String k = it.next();
            if (seen.optLong(k) < now - 86_400_000L) it.remove();
        }
        Store.write(c, Store.SEEN_CANCELLED, seen);
    }

    /** Title and text of a "lesson cancelled" notification. */
    static String[] cancelledNote(String what, String who, long start, long end, String hours, String location) {
        return new String[] { "Les vervalt: " + what + (who.isEmpty() ? "" : " (" + who + ")"),
            day(start) + " · " + hm(start) + "–" + hm(end) + (hours.isEmpty() ? "" : " · " + hours) + (location.isEmpty() ? "" : " · " + location) };
    }

    /** Title and text of a "new grade" notification. */
    static String[] gradeNote(String subject, String value, String what, String weight) {
        return new String[] { (subject.isEmpty() ? "Nieuw cijfer" : subject) + ": " + value,
            what + (weight.isEmpty() || weight.equals("0") ? "" : (what.isEmpty() ? "" : " · ") + "weging " + weight) };
    }

    // ---------------------------------------------------------------- grades

    private static void grades(Context c, JSONObject res) throws Exception {
        JSONArray items = res.optJSONArray("items");
        if (items == null) items = res.optJSONArray("Items");
        if (items == null) return;
        boolean first = !Store.exists(c, Store.SEEN_GRADES);
        JSONObject seenObj = Store.read(c, Store.SEEN_GRADES);
        JSONArray seen = seenObj.optJSONArray("keys");
        if (seen == null) seen = new JSONArray();
        java.util.HashSet<String> known = new java.util.HashSet<>();
        for (int i = 0; i < seen.length(); i++) known.add(seen.optString(i));
        boolean fresh = false;
        int mode = Store.gradeMode(c);
        double min = Store.gradeMin(c);
        for (int i = items.length() - 1; i >= 0; i--) {
            JSONObject g = items.getJSONObject(i);
            String value = first(g, "waarde", "Waarde");
            String key = first(g, "kolomId", "KolomId", "id", "Id") + "|" + value;
            if (value.isEmpty() || known.contains(key)) continue;
            known.add(key);
            seen.put(key);
            fresh = true;
            if (first) continue;
            if (mode == Store.GRADES_ABOVE) {
                double v;
                try { v = Double.parseDouble(value.replace(',', '.').trim()); } catch (Throwable t) { continue; }
                if (v < min) continue;
            }
            JSONObject vak = g.optJSONObject("vak");
            if (vak == null) vak = g.optJSONObject("Vak");
            String subject = vak == null ? "" : cap(first(vak, "omschrijving", "Omschrijving", "code", "Code"));
            if (!subject.isEmpty()) {
                Abbr.see(c, java.util.Collections.singleton(subject), null);
                subject = Abbr.table(c).subjectOne(subject);
            }
            String what = first(g, "omschrijving", "Omschrijving");
            String w = first(g, "weegfactor", "Weegfactor");
            String[] n = gradeNote(subject, value, what, w);
            post(c, CH_GRADES, key.hashCode(), n[0], n[1], 0);
        }
        if (fresh) Store.write(c, Grades.NEW, new JSONObject().put("t", System.currentTimeMillis()));   // Cijfers: ask again
        while (seen.length() > 400) seen.remove(0);
        seenObj.put("keys", seen);
        Store.write(c, Store.SEEN_GRADES, seenObj);
    }

    private static String first(JSONObject o, String... keys) {
        for (String k : keys) if (o.has(k) && !o.isNull(k)) return o.opt(k).toString().trim();
        return "";
    }

    // ---------------------------------------------------------------- notifications

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CH_CANCELLED, "Uitgevallen lessen", NotificationManager.IMPORTANCE_DEFAULT));
        nm.createNotificationChannel(new NotificationChannel(CH_GRADES, "Nieuwe cijfers", NotificationManager.IMPORTANCE_DEFAULT));
    }

    static void post(Context c, String channel, int id, String title, String text, long when) {
        if (!Notify.allowed(c)) return;
        channels(c);
        String open = CH_GRADES.equals(channel) ? "Cijfers" : "Agenda";
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("mmplus://open/" + open))
            .setClass(c, ShortcutActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, id, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(c, channel)
            .setSmallIcon(icon(c))
            .setContentTitle(title)
            .setContentText(text)
            .setColor(Theme.accentFor(c))
            .setAutoCancel(true)
            .setContentIntent(pi);
        if (when > 0) b.setWhen(when).setShowWhen(false);
        c.getSystemService(NotificationManager.class).notify(channel, id, b.build());
        Log.i(TAG, "notified: " + title);
    }

    static int icon(Context c) {
        int r = Store.res(c, "drawable", "mm_notif");
        return r != 0 ? r : android.R.drawable.stat_notify_more;
    }

    // ---------------------------------------------------------------- text

    private static final Locale NL = new Locale("nl", "NL");

    static String hm(long t) {
        return DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()));
    }

    static String day(long t) {
        LocalDate d = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate(), today = LocalDate.now();
        if (d.equals(today)) return "Vandaag";
        if (d.equals(today.plusDays(1))) return "Morgen";
        return cap(DateTimeFormatter.ofPattern("EEEE d MMMM", NL).format(d));
    }

    static String cap(String s) { return s == null || s.isEmpty() ? "" : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
}

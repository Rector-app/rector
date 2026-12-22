package nl.magistermod;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.RemoteViews;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Home screen widget "Dag": the whole day's timetable on a card, one row per lesson
 * (hour, time, subject, room). Past lessons fade, the current one is bold, cancelled ones
 * are struck through in red. After the last lesson it shows the next school day.
 * Runs in ":mmbg"; the data is Lessons (from the background check).
 */
public final class DayWidget extends AppWidgetProvider {
    static final String ACTION_TICK = "nl.magistermod.DAY_TICK";

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { draw(c); }
    @Override public void onEnabled(Context c) { Checker.ensure(c); Checker.now(c); }
    @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, android.os.Bundle o) { draw(c); }

    @Override public void onReceive(Context c, Intent i) {
        super.onReceive(c, i);
        if (ACTION_TICK.equals(i.getAction())) draw(c);
    }

    static void refresh(Context c) { c.sendBroadcast(new Intent(ACTION_TICK).setClass(c, DayWidget.class)); }

    static boolean placed(Context c) {
        int[] ids = AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c, DayWidget.class));
        return ids != null && ids.length > 0;
    }

    private static int id(Context c, String type, String name) { return Store.res(c, type, name); }

    static void draw(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, DayWidget.class));
        if (ids == null || ids.length == 0) return;
        long now = System.currentTimeMillis();
        List<Lessons.L> all = Lessons.load(c);
        // today, or (after the last lesson) the next day with lessons
        LocalDate day = LocalDate.now();
        List<Lessons.L> lessons = new ArrayList<>();
        boolean found = false;                 // (the background check knows 15 days ahead: over a holiday this is the first day back)
        for (int tries = 0; tries < 15 && all != null; tries++) {
            lessons.clear();
            long from = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                to = day.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
            boolean later = false;
            for (Lessons.L l : all) {
                if (l.start < from || l.start >= to || l.end <= l.start) continue;
                lessons.add(l);
                if (l.end > now && !l.cancelled) later = true;
            }
            if (!lessons.isEmpty() && (later || !day.equals(LocalDate.now()))) { found = true; break; }
            day = day.plusDays(1);
        }
        if (!found) lessons.clear();
        lessons.sort((a, b) -> Long.compare(a.start, b.start));
        LocalDate today = LocalDate.now();
        String head = day.equals(today) ? "VANDAAG" : day.equals(today.plusDays(1)) ? "MORGEN"
            : Checker.day(day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()).toUpperCase(java.util.Locale.ROOT);

        Abbr.Table abbr = Abbr.table(c);
        long change = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        for (Lessons.L l : lessons) for (long t : new long[] { l.start, l.end }) if (t > now && t < change) change = t;

        for (int wid : ids) {
            RemoteViews v = new RemoteViews(c.getPackageName(), id(c, "layout", "mm_day"));
            v.setTextViewText(id(c, "id", "mm_d_head"), found ? head : "ROOSTER");
            int rowsId = id(c, "id", "mm_d_rows");
            v.removeAllViews(rowsId);
            android.os.Bundle o = m.getAppWidgetOptions(wid);
            int h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 180);
            int fits = Math.max(2, (h - 34) / 26);
            int shown = 0;
            // when it doesn't all fit: start at the current / next lesson
            int first = 0;
            if (lessons.size() > fits) {
                for (int i = 0; i < lessons.size(); i++) if (lessons.get(i).end > now) { first = Math.min(i, lessons.size() - fits); break; }
            }
            for (int i = first; i < lessons.size() && shown < fits; i++, shown++) {
                Lessons.L l = lessons.get(i);
                RemoteViews r = new RemoteViews(c.getPackageName(), id(c, "layout", "mm_day_row"));
                String subj = abbr.subjects(l.subjects);
                if (subj.isEmpty()) subj = l.subject;
                String hour = l.hours.isEmpty() ? "" : l.hours.replaceAll("[^0-9].*$", "");
                r.setTextViewText(id(c, "id", "mm_dr_hour"), hour);
                r.setTextViewText(id(c, "id", "mm_dr_time"), Checker.hm(l.start));
                CharSequence s = subj;
                if (l.cancelled) {
                    android.text.SpannableString sp = new android.text.SpannableString(subj);
                    sp.setSpan(new android.text.style.StrikethroughSpan(), 0, sp.length(), 0);
                    sp.setSpan(new android.text.style.ForegroundColorSpan(0xFFE5534B), 0, sp.length(), 0);
                    s = sp;
                } else if (l.start <= now && now < l.end) {
                    android.text.SpannableString sp = new android.text.SpannableString(subj);
                    sp.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, sp.length(), 0);
                    sp.setSpan(new android.text.style.ForegroundColorSpan(Theme.accentFor(c)), 0, sp.length(), 0);
                    s = sp;
                }
                r.setTextViewText(id(c, "id", "mm_dr_subj"), s);
                r.setTextViewText(id(c, "id", "mm_dr_room"), l.cancelled ? "vervalt" : l.location);
                if (l.end <= now) {
                    if (android.os.Build.VERSION.SDK_INT >= 31) r.setFloat(id(c, "id", "mm_dr_root"), "setAlpha", 0.45f);
                    else for (String t : new String[] { "hour", "time", "subj", "room" }) {       // (a widget can't call setAlpha there)
                        int col = c.getColor(id(c, "color", t.equals("hour") || t.equals("time") ? "mm_d_sub" : "mm_d_text"));
                        r.setTextColor(id(c, "id", "mm_dr_" + t), MenuViews.withAlpha(col, 0.45f));
                    }
                }
                v.addView(rowsId, r);
            }
            v.setViewVisibility(id(c, "id", "mm_d_empty"), lessons.isEmpty() ? View.VISIBLE : View.GONE);
            v.setTextViewText(id(c, "id", "mm_d_empty"), all == null ? "Open Rector één keer" : "Geen lessen de komende twee weken");
            Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse("mmplus://open/Agenda")).setClass(c, ShortcutActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            v.setOnClickPendingIntent(id(c, "id", "mm_d_root"),
                PendingIntent.getActivity(c, 2, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            m.updateAppWidget(wid, v);
        }
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent tick = PendingIntent.getBroadcast(c, 0, new Intent(ACTION_TICK).setClass(c, DayWidget.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        if (am != null) { am.cancel(tick); am.setWindow(AlarmManager.RTC, change, 60_000, tick); }
    }
}

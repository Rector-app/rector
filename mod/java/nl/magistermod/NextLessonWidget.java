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
import java.util.List;

/**
 * Home screen widget "Volgende les": during a lesson, its classroom for the first half
 * ("JE HEBT NU LES") and the next lesson for the second half; otherwise today's next lesson. Text only (no card): the classroom big, with the time and
 * subject/teacher next to it; a cancelled lesson that would have been next is shown
 * above it, struck through in red. Runs in the ":mmbg" process; the
 * data comes from Lessons. Redrawn at the moments the answer changes (alarms).
 */
public final class NextLessonWidget extends AppWidgetProvider {
    static final String ACTION_TICK = "nl.magistermod.WIDGET_TICK";

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { draw(c); }

    @Override public void onEnabled(Context c) { Checker.ensure(c); Checker.now(c); }

    @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, android.os.Bundle o) { draw(c); }

    @Override public void onReceive(Context c, Intent i) {
        super.onReceive(c, i);
        if (ACTION_TICK.equals(i.getAction())) draw(c);
    }

    static boolean placed(Context c) {
        int[] ids = AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c, NextLessonWidget.class));
        return ids != null && ids.length > 0;
    }

    /** Ask the widget (in its own process) to redraw. */
    static void refresh(Context c) {
        if (!placed(c)) return;                     // (a broadcast would start the background process for nothing)
        c.sendBroadcast(new Intent(ACTION_TICK).setClass(c, NextLessonWidget.class));
    }

    private static int id(Context c, String type, String name) { return Store.res(c, type, name); }

    private static final android.graphics.Typeface BOLD = android.graphics.Typeface.DEFAULT_BOLD,
        MEDIUM = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL);

    /** Text sizes that fit a width: the design size, or smaller until the text fits (not below 55%). */
    private static final class Fit {
        final android.text.TextPaint p = new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        final float spPx;
        Fit(float avail, float spPx) { this.spPx = spPx; }

        float width(String s, float px, android.graphics.Typeface tf, float letter) {
            p.setTypeface(tf);
            p.setTextSize(px);
            p.setLetterSpacing(letter);
            return p.measureText(s) + px * 0.15f;            // a little for the shadow and rounding
        }

        /** Sets the text size (px) of view id for text s; returns it. */
        float size(RemoteViews v, int id, String s, float sp, android.graphics.Typeface tf, float letter, float maxW) {
            float px = sp * spPx;
            if (s != null && !s.isEmpty() && maxW > 0) {
                float wd = width(s, px, tf, letter);
                if (wd > maxW) px = Math.max(px * 0.55f, px * maxW / wd);
            }
            v.setTextViewTextSize(id, android.util.TypedValue.COMPLEX_UNIT_PX, px);
            return px;
        }
    }

    static void draw(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, NextLessonWidget.class));
        if (ids == null || ids.length == 0) return;
        long now = System.currentTimeMillis();
        List<Lessons.L> all = Lessons.load(c);
        Lessons.L current = null, next = null, dropped = null;
        // midnight: a new day, so maybe a next lesson again
        long midnight = java.time.LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        long change = midnight;                         // when this picture stops being right
        if (all != null) {
            for (Lessons.L l : all) {
                if (l.end <= l.start) continue;
                if (l.cancelled) {
                    // a cancelled lesson that would have been the next one: shown struck through
                    if (l.start > now && l.start < midnight && next == null && dropped == null) dropped = l;
                    if (l.start > now && l.start < change) change = l.start;
                    continue;
                }
                if (l.start <= now && now < l.end) current = l;
                if (l.start > now && next == null) next = l;
                for (long t : new long[] { l.start, l.end }) if (t > now && t < change) change = t;
            }
        }
        // during a lesson: its classroom for the first half, then the next lesson's (lessons
        // straight after each other: you see where to go before this one ends)
        boolean nextToday = next != null && next.start < midnight, nowMode = false;
        if (current != null) {
            long mid = current.start + (current.end - current.start) / 2;
            if (mid > now && mid < change) change = mid;
            nowMode = now < mid || !nextToday;
        }
        if (nowMode) dropped = null;
        Lessons.L shown = nowMode ? current : nextToday ? next : null;

        int label = id(c, "id", "mm_w_label"), title = id(c, "id", "mm_w_title"), detail = id(c, "id", "mm_w_detail"),
            room = id(c, "id", "mm_w_room");
        Abbr.Table abbr = Abbr.table(c);
        for (int wid : ids) {
        RemoteViews v = new RemoteViews(c.getPackageName(), id(c, "layout", "mm_widget"));
        // smaller widget, smaller text: the design is for about 3 x 1 cells (230 x 84 dp)
        android.os.Bundle o = m.getAppWidgetOptions(wid);
        int w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 230), h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 84);
        float k = Math.max(0.62f, Math.min(1f, Math.min(w / 230f, h / 84f)));
        boolean roomForDetail = h >= 56;
        float dp = c.getResources().getDisplayMetrics().density;
        float spPx = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 1, c.getResources().getDisplayMetrics());
        int padX = Math.round(12 * k * dp);
        v.setViewPadding(id(c, "id", "mm_w_root"), padX, Math.round(6 * k * dp), padX, Math.round(6 * k * dp));
        // every text is made to fit the widget's width (smaller text rather than "…")
        float avail = w * dp - 2 * padX - 4 * dp;
        Fit f = new Fit(avail, spPx);
        // top line: a cancelled lesson in red, struck through, or "VOLGENDE LES"
        if (dropped != null) {
            String what = abbr.subjects(dropped.subjects);
            if (what.isEmpty()) what = dropped.subject;
            String lesson = what + " · " + Checker.hm(dropped.start);
            android.text.SpannableString sp = new android.text.SpannableString(lesson + "  vervalt");
            sp.setSpan(new android.text.style.StrikethroughSpan(), 0, lesson.length(), 0);
            sp.setSpan(new android.text.style.ForegroundColorSpan(0xFFFF8A80), 0, sp.length(), 0);
            v.setTextViewText(label, sp);
            f.size(v, label, lesson + "  vervalt", Math.max(9f, 11 * k), MEDIUM, 0.06f, avail);
        } else {
            String top = nowMode ? "JE HEBT NU LES" : "VOLGENDE LES";
            v.setTextViewText(label, top);
            f.size(v, label, top, Math.max(9f, 11 * k), MEDIUM, 0.06f, avail);
        }

        if (shown != null) {
            // the classroom big; time, subject and teacher (abbreviated, Abbr) next to it
            String subj = abbr.subjects(shown.subjects), who = abbr.teachers(shown.teachers);
            if (subj.isEmpty()) subj = shown.subject;
            String big = shown.location.isEmpty() ? subj : shown.location;
            String sub = shown.location.isEmpty() ? who : (subj + (who.isEmpty() ? "" : " · " + who));
            String when = nowMode ? "tot " + Checker.hm(shown.end) : Checker.hm(shown.start);
            v.setTextViewText(room, big);
            v.setViewVisibility(room, big.isEmpty() ? View.GONE : View.VISIBLE);
            float rest = avail;
            if (!big.isEmpty()) {
                float roomPx = f.size(v, room, big, 34 * k, BOLD, 0, avail * 0.55f);
                rest -= f.width(big, roomPx, BOLD, 0) + 14 * dp;
            }
            v.setTextViewText(title, when);
            f.size(v, title, when, 18 * k, BOLD, 0, rest);
            v.setTextViewText(detail, sub);
            f.size(v, detail, sub, Math.max(10f, 14 * k), MEDIUM, 0, rest);
            v.setViewVisibility(detail, !sub.isEmpty() && roomForDetail ? View.VISIBLE : View.GONE);
        } else {
            v.setViewVisibility(room, View.GONE);
            String t = all == null ? "Open Rector één keer" : "Geen lessen meer vandaag";
            v.setTextViewText(title, t);
            f.size(v, title, t, 18 * k, BOLD, 0, avail);
            v.setViewVisibility(detail, View.GONE);
        }
        Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse("mmplus://open/Agenda")).setClass(c, ShortcutActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        v.setOnClickPendingIntent(id(c, "id", "mm_w_root"),
            PendingIntent.getActivity(c, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        m.updateAppWidget(wid, v);
        }

        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent tick = PendingIntent.getBroadcast(c, 0, new Intent(ACTION_TICK).setClass(c, NextLessonWidget.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        if (am != null) {
            am.cancel(tick);
            am.setWindow(AlarmManager.RTC, change, 60_000, tick);
        }
    }
}

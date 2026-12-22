package nl.magistermod;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.drawerlayout.widget.DrawerLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Afwezigheid, as the app's own page (the attendance web module) divides it:
 *  - Meldingen: what you / your parents reported (attendance …/student/{id}/absence-notices),
 *    a Ziek one with "Actieve melding" or, once it has an end, "Beter gemeld"
 *  - Lesregistraties: what was registered per lesson (/api/personen/{id}/absenties), by month,
 *    each with its code (green: geoorloofd, red: not), with a summary on top
 *  - Maatregelen: attendance …/measures/student/{id}
 * {id} for attendance is the person's ExterneId (/api/account Persoon.ExterneId).
 * Kept in absences.json, so it works offline too. The app's own page is one tap away.
 */
final class AfwezigheidPage extends ExtraPage {
    private static final String TAG = "Rector", FILE = "absences.json";
    private static final int NOTICES = 0, LESSONS = 1, MEASURES = 2;
    private static int tab = NOTICES;

    /** A lesson registration. */
    private static final class A {
        int type, uurVan, uurTot;
        long start;
        boolean ok;                 // geoorloofd
        String code = "", what = "", les = "", vak = "";
    }

    /** A melding (absence notice). */
    private static final class N {
        String code = "", desc = "", by = "";
        long start, end;
        boolean hasEnd;
    }

    /** A maatregel. */
    private static final class M {
        String title = "", status = "";
        long start, end;
    }

    private final List<A> regs = new ArrayList<>();
    private final List<N> notices = new ArrayList<>();
    private final List<M> measures = new ArrayList<>();
    private boolean noticesKnown, measuresKnown;
    private long fetched;
    private boolean loading, failed;
    private ListView list;
    private View skel;
    private TextView[] chips;
    private final List<Object> rows = new ArrayList<>();
    private Adapter adapter;

    AfwezigheidPage(Activity a, DrawerLayout d) { super(a, d); }

    @Override String label() { return AFWEZIGHEID; }
    @Override CharSequence title() { return AFWEZIGHEID; }

    @Override void onShow() {
        if (fetched == 0) parse(Store.read(ctx, FILE));
        render();
        load();
    }

    @Override void onInsets(int bottom) { if (list != null) list.setPadding(0, 0, 0, bottom + px(16)); }

    // ---------------------------------------------------------------- data

    private void parse(JSONObject o) {
        fetched = o.optLong("t");
        JSONArray a = o.optJSONArray("items");
        if (a != null) {
            regs.clear();
            for (int i = 0; i < a.length(); i++) {
                JSONObject j = a.optJSONObject(i);
                if (j == null) continue;
                A x = new A();
                x.type = Notify.absenceType(j);
                x.ok = Opdrachten.bool(j, "Geoorloofd");
                x.code = Opdrachten.str(j, "Code").trim();
                x.what = Opdrachten.str(j, "Omschrijving").trim();
                x.start = Accounts.parseDate(Opdrachten.str(j, "Start"));
                x.uurVan = x.uurTot = Opdrachten.integer(j, "Lesuur");
                Object afo = Opdrachten.any(j, "Afspraak");
                if (afo instanceof JSONObject) {
                    JSONObject af = (JSONObject) afo;
                    long s = Accounts.parseDate(Opdrachten.str(af, "Start"));
                    if (s > 0) x.start = s;
                    x.les = Opdrachten.str(af, "Omschrijving").trim();
                    x.uurVan = Opdrachten.integer(af, "LesuurVan");
                    x.uurTot = Opdrachten.integer(af, "LesuurTotMet");
                    x.vak = x.les.isEmpty() ? "" : StudiewijzerNames.subjectName(x.les.split(" - ")[0]);
                }
                regs.add(x);
            }
            regs.sort((p, q) -> Long.compare(q.start, p.start));
        }
        JSONArray n = o.optJSONArray("notices");
        noticesKnown = n != null;
        if (n != null) {
            notices.clear();
            for (int i = 0; i < n.length(); i++) {
                JSONObject j = n.optJSONObject(i);
                if (j == null) continue;
                N x = new N();
                x.code = j.optString("attendanceTypeCode", "");
                x.desc = j.optString("attendanceTypeDesc", "");
                x.start = Accounts.parseDate(j.optString("startDateTime", ""));
                x.hasEnd = !j.isNull("endDateTime") && !j.optString("endDateTime", "").isEmpty();
                x.end = x.hasEnd ? Accounts.parseDate(j.optString("endDateTime")) : 0;
                JSONObject cr = j.optJSONObject("creator");
                if (cr != null) {
                    String role = cr.optString("role", "");
                    x.by = "Parent".equals(role) ? "ouder" : "TeachingStaff".equals(role) || "SupportingStaff".equals(role) ? "school"
                        : "AdultStudent".equals(role) || "Student".equals(role) ? "jezelf" : "";
                }
                notices.add(x);
            }
            notices.sort((p, q) -> Long.compare(q.start, p.start));
        }
        JSONArray m = o.optJSONArray("measures");
        measuresKnown = m != null;
        if (m != null) {
            measures.clear();
            for (int i = 0; i < m.length(); i++) {
                JSONObject j = m.optJSONObject(i);
                if (j == null) continue;
                M x = new M();
                x.title = j.optString("title", "");
                x.status = j.optString("status", "");
                x.start = Accounts.parseDate(j.optString("appointmentStartDateTime", ""));
                x.end = Accounts.parseDate(j.optString("appointmentEndDateTime", ""));
                measures.add(x);
            }
            measures.sort((p, q) -> Long.compare(q.start, p.start));
        }
    }

    private void load() {
        if (loading) return;
        loading = true;
        final Context app = ctx.getApplicationContext();
        ExtraPage.IO.execute(() -> {
            JSONObject res = null;
            try {
                Accounts.Session s = Accounts.require(app);
                JSONObject old = Store.read(app, FILE);
                // the attendance service: by the person's external id. Known: ask it at the same time as the rest
                final String known = s.externeId.isEmpty() ? old.optString("sid", "") : s.externeId;
                java.util.concurrent.FutureTask<JSONArray> notices = null, measures = null;
                if (!known.isEmpty()) {
                    notices = new java.util.concurrent.FutureTask<>(() -> new JSONArray(s.attendance("/student/" + known + "/absence-notices?orderColumn=startDateTime&orderBy=desc")));
                    measures = new java.util.concurrent.FutureTask<>(() -> new JSONArray(s.attendance("/measures/student/" + known)));
                    new Thread(notices, "mm-notices").start();
                    new Thread(measures, "mm-measures").start();
                }
                LocalDate now = LocalDate.now();
                int y = now.getMonthValue() >= 8 ? now.getYear() : now.getYear() - 1;
                JSONArray a = s.get("/personen/" + s.personId + "/absenties?tot=" + LocalDate.of(y + 1, 7, 31) + "&van=" + LocalDate.of(y, 8, 1))
                    .optJSONArray("Items");
                res = new JSONObject().put("t", System.currentTimeMillis()).put("items", a == null ? new JSONArray() : a);
                String sid = known;
                try {
                    if (sid.isEmpty()) {
                        JSONObject p = s.get("/account").optJSONObject("Persoon");
                        sid = p == null ? "" : Opdrachten.str(p, "ExterneId");
                    }
                    if (!sid.isEmpty()) {
                        res.put("sid", sid);
                        res.put("notices", notices != null ? notices.get() : new JSONArray(s.attendance("/student/" + sid + "/absence-notices?orderColumn=startDateTime&orderBy=desc")));
                        try { res.put("measures", measures != null ? measures.get() : new JSONArray(s.attendance("/measures/student/" + sid))); }
                        catch (Throwable t) { Log.i(TAG, "maatregelen: " + t.getMessage()); if (old.has("measures")) res.put("measures", old.optJSONArray("measures")); }
                    }
                } catch (Throwable t) {
                    Log.i(TAG, "meldingen: " + t.getMessage());
                    if (old.has("notices")) res.put("notices", old.optJSONArray("notices"));
                    if (old.has("measures")) res.put("measures", old.optJSONArray("measures"));
                }
                Store.write(app, FILE, res);
            } catch (Throwable t) { failed("afwezigheid", t); }
            final JSONObject fr = res;
            main.post(() -> {
                loading = false;
                failed = fr == null;
                if (fr != null) parse(fr);
                render();
                refreshDone(fr != null);
            });
        });
    }

    // ---------------------------------------------------------------- views

    @Override void build() {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(cBg);
        LinearLayout tabs = new LinearLayout(ctx);
        tabs.setPadding(px(12), px(10), px(12), px(8));
        String[] names = { "Meldingen", "Lesregistraties", "Maatregelen" };
        chips = new TextView[names.length];
        for (int i = 0; i < names.length; i++) {
            final int t = i;
            chips[i] = chip(names[i]);
            chips[i].setMinHeight(px(38));
            Scale.text(chips[i], 13);
            chips[i].setPadding(px(6), px(7), px(6), px(7));
            chips[i].setSingleLine(true);
            chips[i].setEllipsize(TextUtils.TruncateAt.END);
            chips[i].setOnClickListener(v -> { if (tab != t) { tab = t; MenuViews.tick(v); render(); list.setSelection(0); } });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, i == 1 ? 1.25f : 1f);
            if (i < names.length - 1) lp.rightMargin = px(6);
            tabs.addView(chips[i], lp);
        }
        col.addView(tabs);
        FrameLayout body = new FrameLayout(ctx);
        list = new ListView(ctx);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setClipToPadding(false);
        adapter = new Adapter();
        list.setAdapter(adapter);
        body.addView(refreshable(list, this::load), new FrameLayout.LayoutParams(-1, -1));
        skel = skeleton(8);
        body.addView(skel, new FrameLayout.LayoutParams(-1, -1));
        col.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));
        cover.addView(col, new FrameLayout.LayoutParams(-1, -1));
        if (bottomInset >= 0) onInsets(bottomInset);
        render();
    }

    private static final class Section { final String text; Section(String t) { text = t; } }
    private static final class Summary { }

    private static final String[] MONTHS = { "Januari", "Februari", "Maart", "April", "Mei", "Juni", "Juli", "Augustus", "September", "Oktober", "November", "December" };
    private static final String[] MN = { "jan", "feb", "mrt", "apr", "mei", "jun", "jul", "aug", "sep", "okt", "nov", "dec" };

    private void render() {
        if (adapter == null) return;
        boolean empty = fetched == 0;
        skel.setVisibility(loading && empty ? View.VISIBLE : View.GONE);
        setOffline(failed && !empty, fetched);
        for (int i = 0; i < chips.length; i++) setChip(chips[i], i == tab);
        rows.clear();
        if (tab == NOTICES) {
            rows.addAll(notices);
            if (notices.isEmpty() && !(loading && empty)) rows.add(new Section(!noticesKnown ? (failed ? problem : "Meldingen konden niet worden geladen") : "Geen meldingen"));
        } else if (tab == LESSONS) {
            if (!regs.isEmpty()) {
                rows.add(new Summary());
                rows.add(new Section(regs.size() + (regs.size() == 1 ? " lesregistratie" : " lesregistraties")));
            }
            String cur = null;
            for (A a : regs) {
                LocalDate d = Instant.ofEpochMilli(a.start).atZone(ZoneId.systemDefault()).toLocalDate();
                String m = MONTHS[d.getMonthValue() - 1] + (d.getYear() != LocalDate.now().getYear() ? " " + d.getYear() : "");
                if (!m.equals(cur)) { rows.add(new Section(m)); cur = m; }
                rows.add(a);
            }
            if (regs.isEmpty() && !(loading && empty)) rows.add(new Section(failed && empty ? problem : "Nog geen lesregistraties"));
        } else {
            rows.addAll(measures);
            if (measures.isEmpty() && !(loading && empty)) rows.add(new Section(!measuresKnown && failed ? problem : "Geen maatregelen"));
        }
        rows.add("link");
        adapter.notifyDataSetChanged();
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 6; }
        @Override public int getItemViewType(int i) {
            Object o = rows.get(i);
            return o instanceof Section ? 0 : o instanceof A ? 1 : o instanceof N || o instanceof M ? 2 : o instanceof Summary ? 3 : 4;
        }
        @Override public boolean isEnabled(int i) { return false; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Object o = rows.get(i);
            if (o instanceof Section) {
                TextView t = v instanceof TextView ? (TextView) v : sectionTitle("");
                t.setText(((Section) o).text.toUpperCase(Locale.ROOT));
                return t;
            }
            if (o instanceof Summary) return summary();
            if (o instanceof A) { RegRow r = v instanceof RegRow ? (RegRow) v : new RegRow(ctx); r.set((A) o); return r; }
            if (o instanceof N) { CardRow r = v instanceof CardRow ? (CardRow) v : new CardRow(ctx); r.set((N) o); return r; }
            if (o instanceof M) { CardRow r = v instanceof CardRow ? (CardRow) v : new CardRow(ctx); r.set((M) o); return r; }
            TextView t = v instanceof TextView ? (TextView) v : text("Pagina van Magister openen (ook voor ziekmelden)", 14, sansSemi, cAccent);
            t.setGravity(Gravity.CENTER);
            t.setPadding(px(16), px(22), px(16), px(22));
            t.setOnClickListener(x -> openAppPage());
            return t;
        }
    }

    /** "12 nov 2026 15:00 - 17:00", or over more days "10 sep t/m 14 sep 2026" (as the app's own page). */
    private static String period(long s, long e) {
        if (s <= 0) return "";
        ZonedDateTime a = Instant.ofEpochMilli(s).atZone(ZoneId.systemDefault());
        String sd = a.getDayOfMonth() + " " + MN[a.getMonthValue() - 1];
        if (e <= 0) return sd + " " + a.getYear() + " " + Checker.hm(s);
        ZonedDateTime b = Instant.ofEpochMilli(e).atZone(ZoneId.systemDefault());
        if (a.toLocalDate().equals(b.toLocalDate())) return sd + " " + a.getYear() + " " + Checker.hm(s) + " - " + Checker.hm(e);
        return sd + (a.getYear() != b.getYear() ? " " + a.getYear() : "") + " t/m " + b.getDayOfMonth() + " " + MN[b.getMonthValue() - 1] + " " + b.getYear();
    }

    /** A melding or maatregel: a card with a title (and badge) and its time. */
    private final class CardRow extends FrameLayout {
        final TextView title, badge, sub;

        CardRow(Context c) {
            super(c);
            setPadding(px(12), px(4), px(12), px(4));
            LinearLayout card = new LinearLayout(c);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(px(16), px(12), px(16), px(12));
            GradientDrawable g = new GradientDrawable();
            g.setColor(cCard);
            g.setCornerRadius(px(12));
            card.setBackground(g);
            LinearLayout top = new LinearLayout(c);
            top.setGravity(Gravity.CENTER_VERTICAL);
            title = text("", 16, sansSemi, cText);
            title.setIncludeFontPadding(true);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
            badge = pill("", cAccent);
            badge.setSingleLine(true);
            badge.setIncludeFontPadding(true);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2);
            bl.leftMargin = px(8);
            top.addView(badge, bl);
            card.addView(top, new LinearLayout.LayoutParams(-1, -2));
            sub = text("", 14, sans, cSub);
            sub.setIncludeFontPadding(true);
            sub.setPadding(0, px(4), 0, 0);
            card.addView(sub);
            addView(card, new FrameLayout.LayoutParams(-1, -2));
        }

        void set(N n) {
            title.setText(n.desc.isEmpty() ? n.code : n.desc);
            String b = "ZK".equalsIgnoreCase(n.code) ? (n.hasEnd ? "Beter gemeld" : "Actieve melding") : "";
            badge.setText(b);
            badge.setVisibility(b.isEmpty() ? GONE : VISIBLE);
            sub.setText(period(n.start, n.end) + (n.by.isEmpty() ? "" : " · gemeld door " + n.by));
            sub.setVisibility(VISIBLE);
            setContentDescription(title.getText() + (b.isEmpty() ? "" : ", " + b) + ", " + sub.getText());
        }

        void set(M m) {
            title.setText(m.title.isEmpty() ? "Maatregel" : m.title);
            badge.setText(m.status);
            badge.setVisibility(m.status.isEmpty() ? GONE : VISIBLE);
            sub.setText(period(m.start, m.end));
            sub.setVisibility(m.start > 0 ? VISIBLE : GONE);
            setContentDescription(title.getText() + ", " + sub.getText());
        }
    }

    /** A lesson registration: its code (green: geoorloofd, red: not), what and which lesson, day and hour. */
    private final class RegRow extends LinearLayout {
        final TextView code, what, les, day, hour;
        final GradientDrawable codeBg = new GradientDrawable();

        RegRow(Context c) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(px(16), px(10), px(16), px(10));
            code = text("", 13, sansSemi, cText);
            code.setGravity(Gravity.CENTER);
            code.setSingleLine(true);
            code.setIncludeFontPadding(true);
            code.setMinWidth(px(40));
            code.setPadding(px(8), px(4), px(8), px(4));
            codeBg.setCornerRadius(px(14));
            code.setBackground(codeBg);
            LayoutParams cl = new LayoutParams(-2, -2);
            cl.rightMargin = px(12);
            addView(code, cl);
            LinearLayout mid = new LinearLayout(c);
            mid.setOrientation(VERTICAL);
            what = text("", 15, sansSemi, cText);
            what.setIncludeFontPadding(true);
            what.setSingleLine(true);
            what.setEllipsize(TextUtils.TruncateAt.END);
            les = text("", 13, sans, cSub);
            les.setIncludeFontPadding(true);
            les.setSingleLine(true);
            les.setEllipsize(TextUtils.TruncateAt.END);
            mid.addView(what);
            mid.addView(les);
            addView(mid, new LayoutParams(0, -2, 1f));
            LinearLayout right = new LinearLayout(c);
            right.setOrientation(VERTICAL);
            right.setGravity(Gravity.END);
            day = text("", 13, sans, cSub);
            day.setIncludeFontPadding(true);
            day.setSingleLine(true);
            hour = pill("", cAccent);
            hour.setIncludeFontPadding(true);
            hour.setSingleLine(true);
            right.addView(day, new LayoutParams(-2, -2));
            LayoutParams hl = new LayoutParams(-2, -2);
            hl.topMargin = px(4);
            right.addView(hour, hl);
            LayoutParams rl = new LayoutParams(-2, -2);
            rl.leftMargin = px(10);
            addView(right, rl);
        }

        void set(A a) {
            int col = a.ok ? green() : red();
            code.setText(a.code.isEmpty() ? Notify.type(a.type) : a.code.toUpperCase(Locale.ROOT));
            code.setTextColor(col);
            codeBg.setColor(MenuViews.withAlpha(col, dark ? 0.22f : 0.13f));
            what.setText(a.what.isEmpty() ? Notify.type(a.type) : a.what);
            les.setText(a.vak.isEmpty() ? a.les : a.vak + (a.les.isEmpty() ? "" : " · " + a.les));
            les.setVisibility(a.les.isEmpty() ? GONE : VISIBLE);
            String[] wd = { "ma", "di", "wo", "do", "vr", "za", "zo" };
            LocalDate d = Instant.ofEpochMilli(a.start).atZone(ZoneId.systemDefault()).toLocalDate();
            day.setText(wd[d.getDayOfWeek().getValue() - 1] + " " + d.getDayOfMonth() + " " + MN[d.getMonthValue() - 1]);
            String h = a.uurVan <= 0 ? "" : a.uurTot > a.uurVan ? a.uurVan + "e - " + a.uurTot + "e uur" : a.uurVan + "e uur";
            hour.setText(h);
            hour.setVisibility(h.isEmpty() ? GONE : VISIBLE);
            setContentDescription(what.getText() + ", " + (a.ok ? "geoorloofd" : "ongeoorloofd") + ", " + les.getText() + ", " + day.getText() + ", " + h);
        }
    }

    private static boolean counts(int type) { return type == 1 || type == 2 || type == 4; }

    /** Counts per kind, geoorloofd / ongeoorloofd, and the subjects it happened most. */
    private View summary() {
        LinkedHashMap<Integer, Integer> per = new LinkedHashMap<>();
        int ok = 0, notOk = 0;
        Map<String, Integer> byVak = new HashMap<>();
        for (A a : regs) {
            per.merge(a.type, 1, Integer::sum);
            if (counts(a.type)) { if (a.ok) ok++; else notOk++; }
            if (!a.vak.isEmpty() && (a.type == 1 || a.type == 2)) byVak.merge(a.vak, 1, Integer::sum);
        }
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(px(16), px(14), px(16), px(14));
        GradientDrawable g = new GradientDrawable();
        g.setColor(cCard);
        g.setCornerRadius(px(14));
        card.setBackground(g);
        TextView head = text("DIT SCHOOLJAAR", 11, sansSemi, cSub);
        head.setIncludeFontPadding(true);
        head.setLetterSpacing(0.06f);
        card.addView(head);
        StudiewijzerOwn.Flow flow = new StudiewijzerOwn.Flow(ctx, px(18));
        flow.setPadding(0, px(10), 0, px(4));
        int[] order = { 1, 2, 3, 4, 7, 8, 6 };
        for (int t : order) {
            Integer n = per.get(t);
            if (n == null) continue;
            LinearLayout b = new LinearLayout(ctx);
            b.setOrientation(LinearLayout.VERTICAL);
            TextView num = text(String.valueOf(n), 24, sansSemi, t == 1 || t == 4 ? red() : t == 2 ? orange() : cText);
            num.setFontFeatureSettings("tnum");
            num.setIncludeFontPadding(true);
            b.addView(num, new LinearLayout.LayoutParams(-2, -2));
            TextView lab = text(Notify.type(t).toLowerCase(Locale.ROOT), 12, sans, cSub);
            lab.setIncludeFontPadding(true);
            b.addView(lab, new LinearLayout.LayoutParams(-2, -2));
            flow.addView(b, new ViewGroup.LayoutParams(-2, -2));
        }
        card.addView(flow, new LinearLayout.LayoutParams(-1, -2));
        if (ok + notOk > 0) {
            TextView o = text(ok + " geoorloofd · " + notOk + " ongeoorloofd", 13, sansSemi, notOk > 0 ? red() : green());
            o.setIncludeFontPadding(true);
            o.setPadding(0, px(8), 0, 0);
            card.addView(o);
        }
        if (!byVak.isEmpty()) {
            List<Map.Entry<String, Integer>> top = new ArrayList<>(byVak.entrySet());
            top.sort((x, y) -> y.getValue() - x.getValue());
            StringBuilder sb = new StringBuilder("Meest bij: ");
            for (int i = 0; i < Math.min(3, top.size()); i++) sb.append(i == 0 ? "" : ", ").append(top.get(i).getKey()).append(" (").append(top.get(i).getValue()).append(")");
            TextView t = text(sb, 13, sans, cSub);
            t.setIncludeFontPadding(true);
            t.setPadding(0, px(6), 0, 0);
            card.addView(t);
        }
        FrameLayout f = new FrameLayout(ctx);
        f.setPadding(px(12), px(10), px(12), px(4));
        f.addView(card, new FrameLayout.LayoutParams(-1, -2));
        return f;
    }
}

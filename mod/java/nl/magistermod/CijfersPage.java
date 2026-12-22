package nl.magistermod;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.drawerlayout.widget.DrawerLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cijfers: our own page over the app's (LaatsteCijfersPage and what it leads to).
 *  - "Laatste": the latest grades, grouped (Deze week, Deze maand, Eerder)
 *  - "Per vak": per period (tabs EIND · ED4 · …), every subject with its average and a bar;
 *    sorted by name or by average
 *  - a subject: the grade tools card (GradeCard), then all its grades by period; tap a
 *    grade for its details
 * Subjects get their proper names (StudiewijzerNames.subjectName). Everything is cached,
 * so the page works offline too.
 */
final class CijfersPage extends CoverPage {
    private static final String TAG = "Rector";
    private static final String LATEST = "grades_latest.json";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final WeakHashMap<DrawerLayout, CijfersPage> pages = new WeakHashMap<>();

    static void follow(Activity a, DrawerLayout d, View mauiContent) {
        CijfersPage p = pages.get(d);
        if (p == null) {
            if (!d.isAttachedToWindow() || byId(mauiContent, "LaatsteCijfersListView") == null) return;
            p = new CijfersPage(a, d);
            pages.put(d, p);
        }
        p.update(mauiContent);
    }

    private static final class Latest {
        String vak, what, value;
        int kolomId;
        double weight;
        long date;
        boolean counts;
    }

    // what you look at stays between visits
    private static boolean perVak;
    private static String period;
    private static boolean byAverage = true;          // highest average first

    private String subject;                 // a subject's page (raw name as in the data), or null
    private Grades.Data data;
    private final List<Latest> latest = new ArrayList<>();
    private long latestAt;
    private boolean loading, failed;
    private Map<Integer, Double> weights = new HashMap<>();
    private final Set<Integer> open = new HashSet<>();     // expanded grades (kolom id)

    private LinearLayout tabs, periodRow;
    private TextView tLatest, tPerVak;
    private HorizontalScrollView periodScroll;
    private FrameLayout periodBar;
    private TextView sortBtn;
    private View sortShade;
    private FrameLayout body;
    private ListView main_, subjectList;
    private View subjectWrap, skel;
    private final List<Object> rows = new ArrayList<>();
    private Adapter adapter;

    private CijfersPage(Activity a, DrawerLayout d) { super(a, d); }

    @Override boolean covers(View m) { return byId(m, "LaatsteCijfersListView") != null; }

    @Override CharSequence title() { return subject != null ? StudiewijzerNames.subjectName(subject) : "Cijfers"; }

    @Override boolean navBack() { return subject != null; }

    @Override boolean onBack() {
        if (subject != null) { showSubject(null); return true; }
        return false;
    }

    @Override void onShow() {
        if (data == null) data = Grades.cached(ctx);
        weights = Grades.weights(ctx);
        readLatest();
        render();
        // back within ten minutes and no new grade: what we have is good (pull down asks again)
        if (data != null && failed || data == null || !Grades.recent(ctx, Math.min(latestAt, data.fetched))) load(false);
    }

    static void forget() { pages.clear(); period = null; }

    @Override void onInsets(int bottom) {
        if (main_ != null) main_.setPadding(0, 0, 0, bottom + px(16));
        if (subjectList != null) subjectList.setPadding(0, 0, 0, bottom + px(16));
    }

    // ---------------------------------------------------------------- data

    private void readLatest() {
        JSONObject o = Store.read(ctx, LATEST);
        latestAt = o.optLong("t");
        parseLatest(o.optJSONArray("items"));
    }

    private void parseLatest(JSONArray a) {
        if (a == null) return;
        latest.clear();
        for (int i = 0; i < a.length(); i++) {
            JSONObject j = a.optJSONObject(i);
            if (j == null) continue;
            Latest l = new Latest();
            JSONObject vak = j.has("vak") ? j.optJSONObject("vak") : j.optJSONObject("Vak");
            l.vak = vak == null ? "" : vak.has("omschrijving") ? vak.optString("omschrijving") : vak.optString("Omschrijving", vak.optString("code", ""));
            l.what = j.has("omschrijving") ? j.optString("omschrijving") : j.optString("Omschrijving", "");
            l.kolomId = j.has("kolomId") ? j.optInt("kolomId") : j.optInt("KolomId");
            l.value = j.has("waarde") ? j.optString("waarde") : j.optString("Waarde", "");
            l.weight = j.has("weegfactor") ? j.optDouble("weegfactor", 0) : j.optDouble("Weegfactor", 0);
            l.date = Accounts.parseDate(j.has("ingevoerdOp") ? j.optString("ingevoerdOp") : j.optString("IngevoerdOp", ""));
            l.counts = (j.has("teltMee") ? j.optBoolean("teltMee", true) : j.optBoolean("TeltMee", true))
                && !j.optBoolean("heeftVrijstelling", j.optBoolean("HeeftVrijstelling")) && !j.optBoolean("moetInhalen", j.optBoolean("MoetInhalen"));
            latest.add(l);
        }
    }

    /** Fresh grades; force: also the weights behind every average, even if nothing changed. */
    private void load(boolean force) {
        if (loading) return;
        loading = true;
        attemptsLoading.clear();
        attemptsFailed.clear();
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            Grades.Data d = null;
            JSONArray li = null;
            boolean bad = false;
            try {
                Accounts.Session s = Accounts.require(app);
                JSONObject r = s.get("/personen/" + s.personId + "/cijfers/laatste?top=50&skip=0");
                li = r.has("items") ? r.optJSONArray("items") : r.optJSONArray("Items");
                Store.write(app, LATEST, new JSONObject().put("t", System.currentTimeMillis()).put("items", li == null ? new JSONArray() : li));
                d = Grades.fetch(app);
                // these can be seen now; the weights below are a request per subject whose grades changed
                final Grades.Data first = d;
                final JSONArray firstLatest = li;
                main.post(() -> show(first, firstLatest, force));
                // the weights behind each subject's overall average (for period averages and subject pages)
                for (Grades.G avg : mainAverages(d).values()) Grades.relatedFresh(app, avg, d, force);
            } catch (Throwable t) {
                bad = true;
                failed("cijfers", t);
            }
            final Grades.Data fd = d;
            final JSONArray fli = li;
            final boolean fb = bad;
            main.post(() -> {
                loading = false;
                failed = fb;
                show(fd, fli, force);
                refreshDone(!fb);
            });
        });
    }

    private String shownSubject = "";

    private void show(Grades.Data d, JSONArray l, boolean force) {
        if (d != null) data = d;
        if (l != null) { parseLatest(l); latestAt = System.currentTimeMillis(); }
        relWeights = null;
        render();
        // an open subject too: its grades changed, or you pulled down
        if (d != null && subject != null && subjectList != null && (force || !subjectState().equals(shownSubject))) fillSubject();
    }

    /** What the open subject's list shows: its grades and their weights. */
    private String subjectState() {
        StringBuilder b = new StringBuilder();
        if (data != null) for (Grades.G g : data.items) if (g.vak.equals(subject)) b.append(g.kolomId).append('=').append(g.str).append(g.telt).append(weightOf(g)).append(';');
        return b.toString();
    }

    /** The open subject's rows (again), where you were in the list. */
    private void fillSubject() {
        int at = subjectList.getFirstVisiblePosition(), top = subjectList.getChildCount() > 0 ? subjectList.getChildAt(0).getTop() - subjectList.getPaddingTop() : 0;
        boolean again = subjectList.getAdapter() != null;
        SubjectAdapter sa = new SubjectAdapter(subject);
        subjectList.setAdapter(sa);
        subjectList.setOnItemClickListener((p, v, pos, id) -> sa.tap(pos - subjectList.getHeaderViewsCount()));
        if (again) subjectList.setSelectionFromTop(at, top);
        shownSubject = subjectState();
    }

    // ---------------------------------------------------------------- views

    @Override void build() {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(cBg);

        tabs = new LinearLayout(ctx);
        tabs.setPadding(px(12), px(10), px(12), px(6));
        tLatest = chip("Laatste");
        tPerVak = chip("Per vak");
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
        tLatest.setMinHeight(px(38));
        tPerVak.setMinHeight(px(38));
        tlp.rightMargin = px(8);
        tabs.addView(tLatest, tlp);
        tabs.addView(tPerVak, new LinearLayout.LayoutParams(0, -2, 1f));
        tLatest.setOnClickListener(v -> { if (perVak) { perVak = false; MenuViews.tick(v); render(); } });
        tPerVak.setOnClickListener(v -> { if (!perVak) { perVak = true; MenuViews.tick(v); render(); } });
        col.addView(tabs);

        // the periods scroll; the sort button stays on the right, over them (with a shadow
        // when there are periods under it)
        periodBar = new FrameLayout(ctx);
        periodScroll = new HorizontalScrollView(ctx);
        periodScroll.setHorizontalScrollBarEnabled(false);
        periodScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        periodRow = new LinearLayout(ctx);
        periodRow.setGravity(Gravity.CENTER_VERTICAL);
        periodScroll.addView(periodRow);
        periodBar.addView(periodScroll, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout sortWrap = new LinearLayout(ctx);
        sortWrap.setGravity(Gravity.CENTER_VERTICAL);
        sortShade = new View(ctx);
        sortShade.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
            new int[] { 0, MenuViews.withAlpha(0xFF000000, dark ? 0.45f : 0.10f) }));
        sortWrap.addView(sortShade, new LinearLayout.LayoutParams(px(10), -1));
        sortBtn = text("", 13, sansSemi, cSub);
        sortBtn.setGravity(Gravity.CENTER);
        sortBtn.setSingleLine(true);
        sortBtn.setPadding(px(6), px(8), px(10), px(8));
        sortBtn.setBackgroundColor(cBg);
        sortBtn.setForeground(ripple());
        sortBtn.setOnClickListener(v -> { byAverage = !byAverage; MenuViews.tick(v); render(); });
        // always as wide as the wider of its two labels
        int sw = 0;
        sortBtn.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        sortBtn.setMinHeight(px(38));     // (setText after measure needs them)
        for (boolean b : new boolean[] { true, false }) {
            sortBtn.setText(sortLabel(b));
            sortBtn.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            sw = Math.max(sw, sortBtn.getMeasuredWidth());
        }
        sortWrap.addView(sortBtn, new LinearLayout.LayoutParams(sw, -2));
        // as tall as the chips (the row has 2dp padding on top, 8dp under)
        FrameLayout.LayoutParams swl = new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.CENTER_VERTICAL);
        swl.topMargin = px(2);
        swl.bottomMargin = px(8);
        periodBar.addView(sortWrap, swl);
        periodRow.setPadding(px(12), px(2), sw + px(4), px(8));
        periodScroll.setOnScrollChangeListener((v, x, y, ox, oy) -> shadeSort());
        periodScroll.addOnLayoutChangeListener((v, a, b, c2, d, e, f, g, h) -> shadeSort());
        col.addView(periodBar);
        View line = new View(ctx);
        line.setBackgroundColor(cLine);
        col.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, px(0.7f))));

        body = new FrameLayout(ctx);
        main_ = list();
        adapter = new Adapter();
        main_.setAdapter(adapter);
        main_.setOnItemClickListener((p, v, pos, id) -> tap(pos < rows.size() ? rows.get(pos) : null));
        body.addView(refreshable(main_, () -> load(true)), new FrameLayout.LayoutParams(-1, -1));
        skel = skeleton(8);
        body.addView(skel, new FrameLayout.LayoutParams(-1, -1));
        col.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));
        cover.addView(col, new FrameLayout.LayoutParams(-1, -1));
        if (subject != null) { String s = subject; subject = null; showSubject(s); }
        if (bottomInset >= 0) onInsets(bottomInset);
        render();
    }

    private ListView list() {
        ListView l = new ListView(ctx);
        l.setDivider(null);
        l.setSelector(new android.graphics.drawable.ColorDrawable(0));
        l.setClipToPadding(false);
        return l;
    }

    /** A subject's page (null: back to the lists). */
    private void showSubject(String vak) {
        subject = vak;
        if (subjectWrap != null) { body.removeView(subjectWrap); subjectWrap = null; subjectList = null; }
        if (vak != null) {
            subjectList = list();
            GradeCard.forList(subjectList, vak);
            fillSubject();
            subjectWrap = refreshable(subjectList, () -> load(true));
            body.addView(subjectWrap, new FrameLayout.LayoutParams(-1, -1));
            if (bottomInset >= 0) onInsets(bottomInset);
        }
        tabs.setVisibility(vak == null ? View.VISIBLE : View.GONE);
        periodBar.setVisibility(vak == null && perVak ? View.VISIBLE : View.GONE);
        ((View) main_.getParent()).setVisibility(vak == null ? View.VISIBLE : View.GONE);
        refreshToolbar();
        if (vak != null && levelAnim) levelIn(true);
    }

    // ---------------------------------------------------------------- the lists

    private static final class Section { final String text; Section(String t) { text = t; } }

    private static final class SubjectRow {
        String vak, name, value, note;
        double num;
    }

    private CharSequence sortLabel(boolean avg) { return withIcon(avg ? "\uf160" : "\uf15d", avg ? "Gem." : "A–Z"); }

    /** The sort button's shadow: only when periods are scrolled under it. */
    private void shadeSort() {
        if (sortShade == null) return;
        boolean under = periodScroll.canScrollHorizontally(1);
        sortShade.setVisibility(under ? View.VISIBLE : View.INVISIBLE);
    }

    private void render() {
        if (adapter == null) return;
        setChip(tLatest, !perVak);
        setChip(tPerVak, perVak);
        periodBar.setVisibility(subject == null && perVak ? View.VISIBLE : View.GONE);
        rows.clear();
        if (perVak) renderPerVak(); else renderLatest();
        boolean empty = rows.isEmpty();
        if (empty && !loading) rows.add(new Section(failed ? problem : "Nog geen cijfers"));
        if (skel != null) skel.setVisibility(empty && loading ? View.VISIBLE : View.GONE);
        setOffline(failed && latestAt > 0, latestAt);
        adapter.notifyDataSetChanged();
    }

    private void renderLatest() {
        LocalDate today = LocalDate.now();
        String cur = null;
        for (Latest l : latest) {
            LocalDate d = l.date > 0 ? Instant.ofEpochMilli(l.date).atZone(ZoneId.systemDefault()).toLocalDate() : null;
            String group = d == null ? "Eerder"
                : d.get(IsoFields.WEEK_BASED_YEAR) == today.get(IsoFields.WEEK_BASED_YEAR) && d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) == today.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) ? "Deze week"
                : d.getYear() == today.getYear() && d.getMonth() == today.getMonth() ? "Deze maand"
                : d.getYear() * 12 + d.getMonthValue() == today.getYear() * 12 + today.getMonthValue() - 1 ? "Vorige maand" : "Eerder";
            if (!group.equals(cur)) { rows.add(new Section(group)); cur = group; }
            rows.add(l);
        }
    }

    /** Periods as the data has them; EIND (or the like) first, then the latest first. */
    private List<String> periods() {
        TreeSet<String> set = new TreeSet<>();
        if (data != null) for (Grades.G g : data.items) if (g.periode != null && !g.periode.isEmpty()) set.add(g.periode);
        List<String> out = new ArrayList<>(set);
        out.sort((a, b) -> {
            boolean ea = a.toUpperCase(Locale.ROOT).startsWith("EIND"), eb = b.toUpperCase(Locale.ROOT).startsWith("EIND");
            if (ea != eb) return ea ? -1 : 1;
            return b.compareTo(a);
        });
        return out;
    }

    private void renderPerVak() {
        List<String> ps = periods();
        if (period == null || !ps.contains(period)) period = ps.isEmpty() ? null : ps.get(0);
        periodRow.removeAllViews();
        for (String p : ps) {
            TextView c = chip(p);
            setChip(c, p.equals(period));
            c.setOnClickListener(v -> { period = p; MenuViews.tick(v); render(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = px(8);
            periodRow.addView(c, lp);
        }
        sortBtn.setText(sortLabel(byAverage));
        sortBtn.setContentDescription(byAverage ? "Gesorteerd op gemiddelde, hoogste eerst. Tik voor A tot Z" : "Gesorteerd van A tot Z. Tik voor gemiddelde");
        periodScroll.post(this::shadeSort);
        if (data == null || period == null) return;

        // per subject in this period: its average column, else what its grades make
        LinkedHashMap<String, List<Grades.G>> bySubject = new LinkedHashMap<>();
        for (Grades.G g : data.items) if (period.equals(g.periode)) bySubject.computeIfAbsent(g.vak, k -> new ArrayList<>()).add(g);
        List<SubjectRow> out = new ArrayList<>();
        for (Map.Entry<String, List<Grades.G>> e : bySubject.entrySet()) {
            SubjectRow r = new SubjectRow();
            r.vak = e.getKey();
            r.name = StudiewijzerNames.subjectName(r.vak);
            Grades.G avg = null;
            boolean unknown = false;
            int n = 0;
            double sum = 0, w = 0;
            for (Grades.G g : e.getValue()) {
                if (g.isAverage() && !Double.isNaN(g.value) && (avg == null || (g.soort == 2) != (avg.soort == 2) ? (avg == null || g.soort == 2) : g.volg > avg.volg)) avg = g;
                if (g.counts()) {
                    n++;
                    Double wt = weightOf(g);
                    if (wt == null) { unknown = true; wt = 1.0; }
                    if (wt > 0) { sum += wt * g.value; w += wt; }
                }
            }
            if (avg != null) { r.num = avg.value; r.value = avg.str.trim().replace('.', ','); }
            else if (w > 0) { r.num = sum / w; r.value = GradeCard.fmt(r.num, 1); }
            else { r.num = Double.NaN; r.value = "–"; }
            r.note = n == 0 ? "" : n + (n == 1 ? " cijfer" : " cijfers") + (avg == null && w > 0 ? (unknown ? " · weging onbekend" : " · berekend") : "");
            out.add(r);
        }
        java.text.Collator col = java.text.Collator.getInstance(new Locale("nl", "NL"));
        out.sort((a, b) -> {
            if (byAverage) {
                if (Double.isNaN(a.num) != Double.isNaN(b.num)) return Double.isNaN(a.num) ? 1 : -1;
                if (!Double.isNaN(a.num) && a.num != b.num) return Double.compare(b.num, a.num);
            }
            return col.compare(a.name, b.name);
        });
        Summary sum = summary(out);
        if (sum != null) rows.add(sum);
        rows.addAll(out);
    }

    // ---------------------------------------------------------------- all subjects together

    private static final class Summary {
        double avg = Double.NaN;
        int n;
        final List<String> fails = new ArrayList<>();
        final List<double[]> trend = new ArrayList<>();      // {time, average of all subjects}
    }

    /** The average over all subjects, the failing ones, and how that average went over time. */
    private Summary summary(List<SubjectRow> subjects) {
        Summary s = new Summary();
        double total = 0;
        for (SubjectRow r : subjects) {
            double v = GradeColors.value(r.value);
            if (Double.isNaN(v)) continue;
            total += v;
            s.n++;
            if (v < 5.5) s.fails.add(r.name);
        }
        if (s.n == 0) return null;
        s.avg = total / s.n;
        // over time: each subject's (weighted) average after every grade, then the mean of those
        boolean all = period == null || period.toUpperCase(Locale.ROOT).startsWith("EIND");
        List<Grades.G> gs = new ArrayList<>();
        for (Grades.G g : data.items) if (g.counts() && (all || period.equals(g.periode))) gs.add(g);
        gs.sort((a, b) -> Long.compare(a.date, b.date));
        Map<String, double[]> per = new HashMap<>();       // subject -> {sum, weight}
        for (Grades.G g : gs) {
            Double w = weightOf(g);
            if (w == null) w = 1.0;
            if (w <= 0 || g.date <= 0) continue;
            double[] a = per.computeIfAbsent(g.vak, k -> new double[2]);
            a[0] += w * g.value;
            a[1] += w;
            double t = 0;
            int k = 0;
            for (double[] x : per.values()) if (x[1] > 0) { t += x[0] / x[1]; k++; }
            if (k > 0) {
                double[] pt = { g.date, t / k };
                if (!s.trend.isEmpty() && s.trend.get(s.trend.size() - 1)[0] == g.date) s.trend.set(s.trend.size() - 1, pt);
                else s.trend.add(pt);
            }
        }
        return s;
    }

    private final class SummaryView extends LinearLayout {
        final TextView value, label, fails;
        final Trend trend;

        SummaryView(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setPadding(px(16), px(14), px(16), px(12));
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(cCard);
            g.setCornerRadius(px(14));
            LinearLayout card = this;
            card.setBackground(g);
            LinearLayout top = new LinearLayout(c);
            top.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout left = new LinearLayout(c);
            left.setOrientation(VERTICAL);
            label = text("GEMIDDELD OVER ALLE VAKKEN", 11, sansSemi, cSub);
            label.setLetterSpacing(0.06f);
            value = text("", 30, sansSemi, cText);
            value.setFontFeatureSettings("tnum");
            value.setPadding(0, px(4), 0, 0);
            left.addView(label);
            left.addView(value);
            top.addView(left, new LayoutParams(-2, -2));
            trend = new Trend(c);
            LayoutParams tl = new LayoutParams(0, px(64), 1f);
            tl.leftMargin = px(16);
            top.addView(trend, tl);
            addView(top);
            fails = text("", 13, sans, cSub);
            fails.setPadding(0, px(8), 0, 0);
            fails.setLineSpacing(0, 1.2f);
            addView(fails);
        }

        void set(Summary s) {
            value.setText(GradeCard.fmt(s.avg, 1));
            Integer col = GradeColors.colorFor(GradeCard.fmt(s.avg, 1), dark);
            value.setTextColor(col != null ? col : cText);
            if (s.fails.isEmpty()) {
                fails.setText(s.n + (s.n == 1 ? " vak" : " vakken") + " · geen onvoldoendes");
                fails.setTextColor(cSub);
            } else {
                fails.setText(s.fails.size() + (s.fails.size() == 1 ? " onvoldoende: " : " onvoldoendes: ") + String.join(", ", s.fails));
                fails.setTextColor(dark ? GradeColors.RED_DARK : GradeColors.RED);
            }
            trend.set(s.trend);
            setContentDescription("Gemiddeld over alle vakken " + GradeCard.fmt(s.avg, 1) + ". " + fails.getText());
        }
    }

    /** The average of all subjects over time: a line, with 5,5 dashed. */
    private final class Trend extends View {
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), pass = new Paint(Paint.ANTI_ALIAS_FLAG), lbl = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();
        private List<double[]> pts = new ArrayList<>();

        Trend(Context c) {
            super(c);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(px(2));
            line.setStrokeJoin(Paint.Join.ROUND);
            line.setColor(cAccent);
            pass.setStyle(Paint.Style.STROKE);
            pass.setStrokeWidth(px(1));
            pass.setColor(MenuViews.withAlpha(cSub, 0.6f));
            pass.setPathEffect(new android.graphics.DashPathEffect(new float[] { px(4), px(4) }, 0));
            lbl.setColor(cSub);
            lbl.setTextSize(px(10));
            lbl.setTypeface(sans);
        }

        void set(List<double[]> p) { pts = p; setVisibility(p.size() >= 2 ? VISIBLE : INVISIBLE); invalidate(); }

        @Override protected void onDraw(Canvas c) {
            if (pts.size() < 2) return;
            float l = px(2), r = getWidth() - px(22), t = px(4), b = getHeight() - px(4);
            double lo = 10, hi = 1, t0 = pts.get(0)[0], t1 = pts.get(pts.size() - 1)[0];
            for (double[] p : pts) { lo = Math.min(lo, p[1]); hi = Math.max(hi, p[1]); }
            lo = Math.max(1, Math.min(lo, 5.5) - 0.3);
            hi = Math.min(10, Math.max(hi, 5.5) + 0.3);
            final double flo = lo, fhi = hi;
            java.util.function.DoubleUnaryOperator y = v -> b - (v - flo) / (fhi - flo) * (b - t);
            float y55 = (float) y.applyAsDouble(5.5);
            c.drawLine(l, y55, r, y55, pass);
            c.drawText("5,5", r + px(4), y55 + px(3.5f), lbl);
            path.reset();
            for (int i = 0; i < pts.size(); i++) {
                double[] p = pts.get(i);
                float x = (float) (t1 == t0 ? (l + r) / 2 : l + (p[0] - t0) / (t1 - t0) * (r - l));
                float yy = (float) y.applyAsDouble(p[1]);
                if (i == 0) path.moveTo(x, yy); else path.lineTo(x, yy);
            }
            c.drawPath(path, line);
        }
    }

    /** Each subject's overall average column (the one the grade card works from). */
    static Map<String, Grades.G> mainAverages(Grades.Data d) {
        Map<String, Grades.G> m = new HashMap<>();
        if (d == null) return m;
        for (Grades.G g : d.items) {
            if (!g.isAverage()) continue;
            Grades.G have = m.get(g.vak);
            if (have == null || (g.soort == 2) != (have.soort == 2) ? (have == null || g.soort == 2) : g.volg > have.volg) m.put(g.vak, g);
        }
        return m;
    }

    /** subject -> (column name -> weight), from the grades behind each subject's average. */
    private Map<String, Map<String, Double>> relWeights;

    private Double weightOf(Grades.G g) {
        if (relWeights == null) {
            relWeights = new HashMap<>();
            org.json.JSONObject rel = Grades.relatedAll(ctx);
            for (Map.Entry<String, Grades.G> e : mainAverages(data).entrySet()) {
                List<Grades.R> rs = Grades.related(rel, ctx, e.getValue().kolomId, false);
                if (rs == null) continue;
                Map<String, Double> m = new HashMap<>();
                for (Grades.R r : rs) m.put(r.naam, r.weight);
                relWeights.put(e.getKey(), m);
            }
        }
        Map<String, Double> m = relWeights.get(g.vak);
        Double w = m == null ? null : m.get(g.naam);
        return w != null ? w : weights.get(g.kolomId);
    }

    /** What the test was about, as the latest-grades list says it ("t611 Stofwisseling"). */
    private String describe(Grades.G g) {
        for (Latest l : latest) if (l.kolomId == g.kolomId && l.what != null && !l.what.isEmpty() && !l.what.equalsIgnoreCase(g.naam)) return l.what;
        return null;
    }

    private CharSequence withIcon(String icon, String label) {
        android.text.SpannableString s = new android.text.SpannableString(icon + "  " + label);
        s.setSpan(new FaSpan(faSolid), 0, icon.length(), 0);
        return s;
    }

    private static final class FaSpan extends android.text.style.MetricAffectingSpan {
        private final android.graphics.Typeface tf;
        FaSpan(android.graphics.Typeface tf) { this.tf = tf; }
        @Override public void updateDrawState(android.text.TextPaint p) { p.setTypeface(tf); }
        @Override public void updateMeasureState(android.text.TextPaint p) { p.setTypeface(tf); }
    }

    private boolean levelAnim;

    private void tap(Object row) {
        levelAnim = true;
        try { tap0(row); } finally { levelAnim = false; }
    }

    private void tap0(Object row) {
        if (row instanceof SubjectRow) { MenuViews.tick(main_); showSubject(((SubjectRow) row).vak); }
        else if (row instanceof Latest) { MenuViews.tick(main_); showSubject(((Latest) row).vak); }
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 4; }
        @Override public int getItemViewType(int i) { Object o = rows.get(i); return o instanceof Section ? 0 : o instanceof Latest ? 1 : o instanceof Summary ? 3 : 2; }
        @Override public boolean isEnabled(int i) { Object o = rows.get(i); return !(o instanceof Section) && !(o instanceof Summary); }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Object o = rows.get(i);
            if (o instanceof Section) return section(v, ((Section) o).text);
            if (o instanceof Summary) {
                FrameLayout f;
                SummaryView sv;
                if (v instanceof FrameLayout && ((FrameLayout) v).getChildAt(0) instanceof SummaryView) { f = (FrameLayout) v; sv = (SummaryView) f.getChildAt(0); }
                else {
                    f = new FrameLayout(ctx);
                    f.setPadding(px(12), px(10), px(12), px(4));
                    sv = new SummaryView(ctx);
                    f.addView(sv);
                }
                sv.set((Summary) o);
                return f;
            }
            if (o instanceof Latest) {
                GradeRow r = v instanceof GradeRow ? (GradeRow) v : new GradeRow(ctx);
                Latest l = (Latest) o;
                r.set(StudiewijzerNames.subjectName(l.vak), l.what, l.value, l.counts, l.weight, l.date, null);
                return r;
            }
            SubjectView r = v instanceof SubjectView ? (SubjectView) v : new SubjectView(ctx);
            r.set((SubjectRow) o);
            return r;
        }
    }

    private TextView section(View v, String s) {
        TextView t = v instanceof TextView ? (TextView) v : text("", 13, sansSemi, cSub);
        t.setText(s.toUpperCase(Locale.ROOT));
        t.setLetterSpacing(0.05f);
        t.setPadding(px(16), px(18), px(16), px(6));
        return t;
    }

    /** A grade: what, when, weight; the grade on the right in its colour. */
    private final class GradeRow extends LinearLayout {
        final TextView title, sub, value, weight, chev;
        final TextView details;

        GradeRow(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setBackground(ripple());
            setPadding(px(16), px(11), px(16), px(11));
            LinearLayout top = new LinearLayout(c);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.setBaselineAligned(false);
            LinearLayout left = new LinearLayout(c);
            left.setOrientation(VERTICAL);
            title = text("", 15, sansSemi, cText);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            sub = text("", 13, sans, cSub);
            sub.setPadding(0, px(3), 0, 0);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            left.addView(title);
            left.addView(sub);
            top.addView(left, new LayoutParams(0, -2, 1f));
            weight = text("", 12, sans, cSub);
            weight.setPadding(px(10), 0, px(12), 0);
            top.addView(weight);
            value = text("", 22, sansSemi, cText);
            value.setFontFeatureSettings("tnum");
            value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            value.setMinWidth(px(44));
            value.setMaxWidth(px(110));
            value.setSingleLine(true);
            value.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(value, new LayoutParams(-2, -2));
            // expandable (a subject's grades): an arrow that turns when it opens
            chev = text("\uf078", 12, faSolid, cSub);
            chev.setGravity(Gravity.CENTER);
            chev.setVisibility(GONE);
            LayoutParams clp = new LayoutParams(px(22), px(22));
            clp.leftMargin = px(8);
            top.addView(chev, clp);
            addView(top);
            details = text("", 13, sans, cSub);
            details.setPadding(0, px(8), 0, 0);
            details.setLineSpacing(0, 1.2f);
            details.setVisibility(GONE);
            addView(details);
        }

        void set(String t, String s, String v, boolean counts, double w, long date, String more) {
            title.setText(t);
            StringBuilder b = new StringBuilder();
            if (s != null && !s.isEmpty()) b.append(s);
            if (date > 0) b.append(b.length() > 0 ? " · " : "").append(BerichtenPage.when(date));
            sub.setText(b);
            sub.setVisibility(b.length() == 0 ? GONE : VISIBLE);
            weight.setText(w > 0 ? fmtW(w) + "×" : "");
            String vs = v == null ? "" : v.replaceAll("\\s+", " ").trim();
            value.setText(vs.isEmpty() ? "–" : vs.replace('.', ','));
            // words ("Inh", "V", "Vrij"), not a number: smaller, so they never push the row around
            value.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(Double.isNaN(GradeColors.value(vs)) && vs.length() > 2 ? 16 : 22));
            Integer col = counts ? GradeColors.colorFor(v, dark) : null;
            value.setTextColor(!counts ? 0xFF8E8E93 : col != null ? col : cText);
            details.setText(more == null ? "" : more);
            details.setVisibility(more == null ? GONE : VISIBLE);
            chev.setVisibility(GONE);
        }

        /** The arrow: down when closed, up when open; turning if it just changed. */
        void arrow(boolean open, boolean turn) {
            chev.setVisibility(VISIBLE);
            chev.animate().cancel();
            float to = open ? 180f : 0f;
            if (turn) {
                chev.setRotation(open ? 0f : 180f);
                chev.animate().rotation(to).setDuration(220).setInterpolator(new android.view.animation.OvershootInterpolator(1.6f)).start();
            } else chev.setRotation(to);
            chev.setTextColor(open ? cAccent : cSub);
        }
    }

    private static String fmtW(double w) { return w == Math.rint(w) ? String.valueOf((long) w) : GradeCard.fmt(w, 1); }

    /** A subject in "Per vak": name, a bar for its average, the average. */
    private final class SubjectView extends LinearLayout {
        final TextView name, note, value;
        final Bar bar;

        SubjectView(Context c) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(ripple());
            setPadding(px(16), px(12), px(16), px(12));
            LinearLayout left = new LinearLayout(c);
            left.setOrientation(VERTICAL);
            name = text("", 15, sansSemi, cText);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            left.addView(name);
            bar = new Bar(c);
            LayoutParams blp = new LayoutParams(-1, px(6));
            blp.topMargin = px(7);
            blp.bottomMargin = px(5);
            left.addView(bar, blp);
            note = text("", 12, sans, cSub);
            left.addView(note);
            addView(left, new LayoutParams(0, -2, 1f));
            value = text("", 22, sansSemi, cText);
            value.setFontFeatureSettings("tnum");
            value.setGravity(Gravity.END);
            value.setMinWidth(px(56));
            addView(value);
        }

        void set(SubjectRow r) {
            name.setText(r.name);
            note.setText(r.note);
            note.setVisibility(r.note.isEmpty() ? GONE : VISIBLE);
            value.setText(r.value);
            Integer col = Double.isNaN(r.num) ? null : GradeColors.colorFor(GradeCard.fmt(r.num, 1), dark);
            value.setTextColor(col != null ? col : cText);
            bar.set(r.num, col != null ? col : cAccent);
            setContentDescription(r.name + ", gemiddelde " + r.value + (r.note.isEmpty() ? "" : ", " + r.note));
            bar.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
    }

    private final class Bar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private double v = Double.NaN;
        private int color;
        Bar(Context c) { super(c); }
        void set(double v, int color) { this.v = v; this.color = color; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float h = getHeight(), rad = h / 2f;
            p.setColor(cLine);
            r.set(0, 0, getWidth(), h);
            c.drawRoundRect(r, rad, rad, p);
            if (Double.isNaN(v)) return;
            p.setColor(color);
            r.set(0, 0, (float) (getWidth() * Math.max(0.04, Math.min(1, v / 10))), h);
            c.drawRoundRect(r, rad, rad, p);
            p.setColor(MenuViews.withAlpha(cSub, 0.6f));
            float x55 = getWidth() * 0.55f;                     // 5,5
            c.drawRect(x55 - px(0.75f), -px(2), x55 + px(0.75f), h + px(2), p);
        }
    }

    // ---------------------------------------------------------------- retakes

    private final Set<Integer> attemptsLoading = new HashSet<>(), attemptsFailed = new HashSet<>();     // asked since the last refresh

    /** "Pogingen: T5.1.1  5,2 · T5.1.1H  6,8 (telt)" for a retake column (asked again when its grades changed). */
    private String attempts(Grades.G g) {
        List<Grades.R> rel = Grades.related(ctx, g.kolomId, false);
        {
            final Grades.Data d = data;
            if (d != null && attemptsLoading.add(g.kolomId)) {
                final Context app = ctx.getApplicationContext();
                IO.execute(() -> {
                    boolean ok = true;
                    try { Grades.relatedFresh(app, g, d, false); } catch (Throwable t) { ok = false; Log.i("Rector", "pogingen: " + t); }
                    final boolean fok = ok;
                    main.post(() -> { if (!fok) attemptsFailed.add(g.kolomId); if (subjectList != null && subjectList.getAdapter() instanceof android.widget.HeaderViewListAdapter)
                        ((BaseAdapter) ((android.widget.HeaderViewListAdapter) subjectList.getAdapter()).getWrappedAdapter()).notifyDataSetChanged(); });
                });
            }
            if (rel == null) return attemptsFailed.contains(g.kolomId) ? "Pogingen konden niet worden geladen" : "Pogingen laden…";
        }
        StringBuilder b = new StringBuilder("Pogingen:");
        double best = Double.NaN;
        for (Grades.R r : rel) if (!Double.isNaN(r.value) && (Double.isNaN(best) || r.value > best)) best = r.value;
        boolean marked = false;
        for (Grades.R r : rel) {
            if (Double.isNaN(r.value)) continue;
            b.append("\n  ").append(r.naam).append("  ").append(GradeCard.fmt(r.value, 1));
            if (!marked && (Math.abs(r.value - g.value) < 0.05 || r.value == best)) { b.append("  (telt)"); marked = true; }
        }
        return b.toString();
    }

    // ---------------------------------------------------------------- a subject

    /** All grades of one subject, by period (latest period first); tap one for its details. */
    private final class SubjectAdapter extends BaseAdapter {
        final List<Object> items = new ArrayList<>();
        int turned = -1;                     // the grade just opened/closed: its arrow turns

        SubjectAdapter(String vak) {
            if (data == null) return;
            // weights: the ones behind the subject's average, else the ones we know per column
            Map<String, Double> relW = new HashMap<>();
            Grades.G avgCol = mainAverages(data).get(vak);          // (the column whose weights load() asks for)
            if (avgCol != null) {
                List<Grades.R> rel = Grades.related(ctx, avgCol.kolomId, false);
                if (rel != null) for (Grades.R r : rel) relW.put(r.naam, r.weight);
            }
            LinkedHashMap<String, List<Grades.G>> byPeriod = new LinkedHashMap<>();
            for (String p : periods()) byPeriod.put(p, new ArrayList<>());
            for (Grades.G g : data.items) if (vak.equals(g.vak)) byPeriod.computeIfAbsent(g.periode, k -> new ArrayList<>()).add(g);
            List<String> order = new ArrayList<>(byPeriod.keySet());
            // grades periods newest first, the overall (EIND) last here
            order.sort((a, b) -> {
                boolean ea = a.toUpperCase(Locale.ROOT).startsWith("EIND"), eb = b.toUpperCase(Locale.ROOT).startsWith("EIND");
                if (ea != eb) return ea ? 1 : -1;
                return b.compareTo(a);
            });
            for (String p : order) {
                List<Grades.G> gs = byPeriod.get(p);
                if (gs == null || gs.isEmpty()) continue;
                gs.sort((a, b) -> a.isAverage() != b.isAverage() ? (a.isAverage() ? 1 : -1) : Long.compare(b.date, a.date));
                items.add(new Section(p.toUpperCase(Locale.ROOT).startsWith("EIND") ? "Eindgemiddelde" : "Periode " + p));
                for (Grades.G g : gs) {
                    Double w = relW.get(g.naam);
                    if (w == null) w = weights.get(g.kolomId);
                    items.add(new Object[] { g, w, describe(g) });
                }
            }
        }

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return items.get(i) instanceof Section ? 0 : 1; }
        @Override public boolean isEnabled(int i) { return !(items.get(i) instanceof Section); }

        void tap(int i) {
            if (i < 0 || i >= items.size() || !(items.get(i) instanceof Object[])) return;
            Grades.G g = (Grades.G) ((Object[]) items.get(i))[0];
            if (!open.remove(g.kolomId)) open.add(g.kolomId);
            turned = g.kolomId;
            MenuViews.tick(subjectList);
            notifyDataSetChanged();
        }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Object o = items.get(i);
            if (o instanceof Section) return section(v, ((Section) o).text);
            Object[] a = (Object[]) o;
            Grades.G g = (Grades.G) a[0];
            Double w = (Double) a[1];
            GradeRow r = v instanceof GradeRow ? (GradeRow) v : new GradeRow(ctx);
            String more = null;
            if (open.contains(g.kolomId)) {
                StringBuilder b = new StringBuilder();
                b.append(g.isAverage() ? "Gemiddelde" : "Toets").append(" · kolom ").append(g.naam);
                if (w != null) b.append("\nWeging: ").append(fmtW(w)).append("×");
                b.append("\nTelt mee: ").append(g.telt ? "ja" : "nee");
                if (g.date > 0) b.append("\nIngevoerd: ").append(BerichtenPage.when(g.date));
                more = b.toString();
            }
            if (open.contains(g.kolomId) && g.isRetake()) more = (more == null ? "" : more + "\n") + attempts(g);
            String sub = (String) a[2];
            if (g.isRetake()) sub = sub == null || sub.isEmpty() ? "herkansing · hoogste telt" : sub + " · herkansing";
            r.set(g.isAverage() ? "Gemiddelde" : g.naam, sub, g.str, g.telt || g.isAverage(), g.isAverage() ? 0 : w == null ? 0 : w, g.date, more);
            r.arrow(open.contains(g.kolomId), turned == g.kolomId);
            if (turned == g.kolomId) turned = -1;
            return r;
        }
    }
}

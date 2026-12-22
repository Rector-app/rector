package nl.magistermod;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Grade tools at the top of a subject's grades (the app's Cijfers page of one subject
 * and period): the average, a graph of the grades and "wat moet ik halen?".
 *
 * The card is a second header of MAUI's ListView. MAUI's item click assumes exactly one
 * header (ListViewAdapter.HandleItemClick: position--), so clicks are passed on one
 * position lower; long clicks already subtract HeaderViewsCount.
 */
final class GradeCard {
    private static final String TAG = "Rector";
    static final String LIST_ID = "CijfersPerVakListView";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final WeakHashMap<ListView, GradeCard> cards = new WeakHashMap<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    /** After every layout pass of the page (Sidebar.Hook): add the card where it belongs. */
    static void attach(View content, String title) {
        if (content == null || title == null) return;
        ListView lv = find(content);
        if (lv == null || lv.getAdapter() == null) return;
        GradeCard card = cards.get(lv);
        String periode = periode(content);
        if (card != null) {
            card.keepClicks();
            if (periode != null && !periode.equals(card.periode)) card.show(title, periode);
            return;
        }
        if (periode == null) return;
        try {
            card = new GradeCard(lv);
            cards.put(lv, card);
            lv.addHeaderView(card.root, null, false);
            card.keepClicks();
            card.show(title, periode);
        } catch (Throwable t) {
            Log.w(TAG, "grade card", t);
        }
    }

    /** The card at the top of one of our own lists (CijfersPage): this subject's overall average. */
    static GradeCard forList(ListView lv, String vak) {
        GradeCard c = new GradeCard(lv);
        lv.addHeaderView(c.root, null, false);
        c.show(vak, null);
        return c;
    }

    private static ListView find(View v) {
        if (v.getVisibility() != View.VISIBLE) return null;
        CharSequence d = v.getContentDescription();
        if (d != null && LIST_ID.contentEquals(d)) {
            ListView lv = first(v);
            if (lv != null) return lv;
        }
        if (v instanceof ViewGroup && !(v instanceof ListView)) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ListView r = find(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private static ListView first(View v) {
        if (v instanceof ListView) return (ListView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { ListView r = first(g.getChildAt(i)); if (r != null) return r; }
        }
        return null;
    }

    /** "Periode 1" (the page's PeriodeNaamLabel) -> "1". */
    private static String periode(View v) {
        if (v.getVisibility() != View.VISIBLE) return null;
        CharSequence d = v.getContentDescription();
        if (v instanceof TextView && d != null && "PeriodeNaamLabel".contentEquals(d)) {
            String t = ((TextView) v).getText().toString().trim();
            return t.regionMatches(true, 0, "Periode ", 0, 8) ? t.substring(8).trim() : t;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { String r = periode(g.getChildAt(i)); if (r != null) return r; }
        }
        return null;
    }

    // ---------------------------------------------------------------- the card

    private final ListView list;
    private final Context ctx;
    private final float dp;
    private final boolean dark;
    private final int cText, cSub, cCard, cLine, cAccent;
    private final Typeface sans, sansSemi, faSolid;

    final FrameLayout root;
    private final TextView avgLabel, avg, avgSub, calcTitle, targetValue, weightValue, result;
    private final LinearLayout calc;
    private final Graph graph;

    private String vak, periode;
    private Grades.Data data;
    private Map<Integer, Double> weights = new HashMap<>();
    private boolean fetchFailed;
    private int loadId;

    private TextView graphMode;
    /** The graph shows the running average instead of the grades (tap the graph). */
    private static boolean showAverage;

    private void setGraphMode() {
        graphMode.setText(showAverage ? "gemiddelde door de tijd · tik voor cijfers" : "cijfers · tik voor gemiddelde");
    }

    // calculator state
    /** More tests after the next one (their weights): "Nog een toets". */
    private final ArrayList<Double> moreTests = new ArrayList<>();
    private LinearLayout moreRows;
    private double target = Double.NaN;
    private double weight = Double.NaN;
    private ArrayList<Double> weightSteps = new ArrayList<>();
    // what the calculator works from
    private double curAvg = Double.NaN, curWeight;

    private GradeCard(ListView lv) {
        list = lv;
        ctx = lv.getContext();
        dp = Scale.dp(ctx);
        dark = (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        cText = dark ? 0xFFFFFFFF : 0xFF011423;
        cSub = dark ? 0xFFACACAF : 0xFF6E6E71;
        cCard = dark ? 0xFF1F2026 : 0xFFF2F5F9;
        cLine = dark ? 0xFF2E2F36 : 0xFFDDE3EA;
        cAccent = dark ? MenuViews.ACCENT_DARK : MenuViews.ACCENT;
        sans = font("OpenSans-Regular.ttf", Typeface.DEFAULT);
        sansSemi = font("OpenSans-Semibold.ttf", Typeface.DEFAULT_BOLD);
        faSolid = font("fa-solid-900.ttf", Typeface.DEFAULT);

        root = new FrameLayout(ctx);
        root.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.setPadding(px(12), px(10), px(12), px(6));
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(px(16), px(14), px(16), px(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cCard);
        bg.setCornerRadius(px(14));
        card.setBackground(bg);
        root.addView(card);

        LinearLayout top = new LinearLayout(ctx);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        avgLabel = text("GEMIDDELDE", 11, sansSemi, cSub);
        avgLabel.setLetterSpacing(0.06f);
        avg = text("–", 32, sansSemi, cText);
        avg.setFontFeatureSettings("tnum");
        avg.setPadding(0, px(4), 0, px(4));
        avgSub = text("", 12, sans, cSub);
        left.addView(avgLabel);
        left.addView(avg);
        left.addView(avgSub);
        top.addView(left, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        graph = new Graph(ctx);
        LinearLayout gcol = new LinearLayout(ctx);
        gcol.setOrientation(LinearLayout.VERTICAL);
        gcol.addView(graph, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(84)));
        graphMode = text("", 11, sans, cSub);
        graphMode.setGravity(Gravity.END);
        graphMode.setPadding(0, px(2), px(22), 0);
        gcol.addView(graphMode);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        glp.leftMargin = px(18);
        top.addView(gcol, glp);
        gcol.setOnClickListener(v -> { showAverage = !showAverage; MenuViews.tick(v); graph.invalidate(); setGraphMode(); });
        setGraphMode();
        card.addView(top);

        calc = new LinearLayout(ctx);
        calc.setOrientation(LinearLayout.VERTICAL);
        View line = new View(ctx);
        line.setBackgroundColor(cLine);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, px(0.8f)));
        llp.topMargin = px(14);
        llp.bottomMargin = px(12);
        calc.addView(line, llp);
        calcTitle = text("Wat moet ik halen?", 14, sansSemi, cText);
        calc.addView(calcTitle);
        targetValue = text("", 15, sansSemi, cText);
        weightValue = text("", 15, sansSemi, cText);
        calc.addView(stepRow("Gewenst gemiddelde", targetValue, this::stepTarget));
        calc.addView(stepRow("Weging volgende toets", weightValue, this::stepWeight));
        moreRows = new LinearLayout(ctx);
        moreRows.setOrientation(LinearLayout.VERTICAL);
        calc.addView(moreRows);
        TextView addTest = text("+  Nog een toets", 13, sansSemi, cAccent);
        addTest.setPadding(0, px(10), 0, px(2));
        addTest.setOnClickListener(v -> {
            if (moreTests.size() >= 8) return;
            MenuViews.tick(v);
            moreTests.add(Double.isNaN(weight) ? 1 : weight);
            buildMoreRows();
            updateCalc();
        });
        calc.addView(addTest);
        // tap the number to type it
        targetValue.setOnClickListener(v -> typeValue(false));
        weightValue.setOnClickListener(v -> typeValue(true));
        for (TextView tv : new TextView[] { targetValue, weightValue }) {
            GradientDrawable ug = new GradientDrawable();
            ug.setCornerRadius(px(8));
            ug.setColor(MenuViews.withAlpha(cAccent, dark ? 0.16f : 0.08f));
            tv.setBackground(new RippleDrawable(ColorStateList.valueOf(MenuViews.withAlpha(cAccent, 0.25f)), ug, null));
            tv.setPadding(0, px(5), 0, px(5));
        }
        result = text("", 14, sans, cText);
        result.setPadding(0, px(10), 0, 0);
        result.setLineSpacing(0, 1.15f);
        calc.addView(result);
        card.addView(calc);
        calc.setVisibility(View.GONE);
    }

    /**
     * Show or hide the card. Not by hiding root: ListView still makes room for a header
     * that's GONE (an empty block above the grades). So the card goes and root has no padding.
     */
    private void visible(int vis) {
        boolean on = vis == View.VISIBLE;
        View card = root.getChildAt(0);
        if (card != null) card.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) root.setPadding(px(12), px(10), px(12), px(6)); else root.setPadding(0, 0, 0, 0);
        root.setVisibility(View.VISIBLE);
    }

    /** Clicks on MAUI's rows: one header more than MAUI counts on. */
    private void keepClicks() {
        AdapterView.OnItemClickListener l = list.getOnItemClickListener();
        if (l == null || l instanceof Shift) return;
        list.setOnItemClickListener(new Shift(l));
    }

    private static final class Shift implements AdapterView.OnItemClickListener {
        final AdapterView.OnItemClickListener inner;
        Shift(AdapterView.OnItemClickListener inner) { this.inner = inner; }
        @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) { inner.onItemClick(p, v, pos - 1, id); }
    }

    private void show(String vak, String periode) {
        this.vak = vak;
        this.periode = periode;
        target = Double.NaN;
        weight = Double.NaN;
        data = Grades.cached(ctx);
        weights = Grades.weights(ctx);
        averageCol = data == null ? null : average(data);
        related = averageCol == null ? null : Grades.related(ctx, averageCol.kolomId, false);
        fetchFailed = false;
        render();
        final int id = ++loadId;
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> load(app, id, 0));
    }

    /** Fresh grades (unless just fetched), then the weights of this subject's grades. */
    private void load(Context app, int id, int attempt) {
        Grades.Data d = null;
        boolean failed = false;
        Grades.Data have = Grades.cached(app);
        if (have != null && Grades.recent(app, have.fetched)) d = have;
        else {
            try { d = Grades.fetch(app); } catch (Throwable t) {
                failed = true;
                Log.i(TAG, "grades: " + t.getMessage());
                // the app may be refreshing its token right now: try once more shortly
                if (attempt == 0 && "no session".equals(t.getMessage())) {
                    main.postDelayed(() -> IO.execute(() -> load(app, id, 1)), 4000);
                }
            }
        }
        Grades.Data use = d != null ? d : have;
        Map<Integer, Double> w = Grades.weights(app);
        List<Grades.R> rel = null;
        Grades.G col = null;
        if (use != null) {
            col = average(use);
            if (col != null) try { rel = failed ? Grades.related(app, col.kolomId, false) : Grades.relatedFresh(app, col, use, false); }
            catch (Throwable t) { Log.i(TAG, "grades: " + t.getMessage()); rel = Grades.related(app, col.kolomId, false); }
            if (col == null || rel == null) {
                // no average column: this period's own grades, with their weights one by one
                HashSet<Integer> cols = new HashSet<>();
                for (Grades.G g : use.items) if (matches(g) && g.counts()) cols.add(g.kolomId);
                if (!failed) w = Grades.fetchWeights(app, cols);
            }
        }
        final Grades.Data fd = use;
        final Map<Integer, Double> fw = w;
        final boolean ff = failed;
        final List<Grades.R> frel = rel;
        final Grades.G fcol = col;
        main.post(() -> {
            if (id != loadId) return;
            data = fd;
            weights = fw;
            fetchFailed = ff;
            related = frel;
            averageCol = fcol;
            render();
        });
    }

    private boolean matches(Grades.G g) {
        return sameSubject(g) && periode != null && periode.equalsIgnoreCase(g.periode);
    }

    private boolean sameSubject(Grades.G g) {
        return vak != null && g.vak != null && key(vak).equals(key(g.vak));
    }

    private static String key(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "")
            .toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private List<Grades.R> related;
    private Grades.G averageCol;

    /**
     * The subject's average to work from: an average column on this page's period, else
     * the subject's overall one (e.g. "EIND": the school exam average over all periods).
     */
    private Grades.G average(Grades.Data d) {
        Grades.G here = null, any = null;
        for (Grades.G g : d.items) {
            if (!sameSubject(g) || !g.isAverage()) continue;
            if (periode != null && periode.equalsIgnoreCase(g.periode) && better(g, here)) here = g;
            if (better(g, any)) any = g;
        }
        return here != null ? here : any;
    }

    /** A plain average (Gemiddelden) before other computed columns; later ones before earlier. */
    private static boolean better(Grades.G g, Grades.G than) {
        if (than == null) return true;
        if ((g.soort == 2) != (than.soort == 2)) return g.soort == 2;
        return g.volg > than.volg;
    }

    // ---------------------------------------------------------------- numbers

    private void render() {
        if (data != null && averageCol != null && related != null) { renderAverage(); return; }
        List<Grades.G> mine = new ArrayList<>();
        if (data != null) for (Grades.G g : data.items) if (matches(g)) mine.add(g);
        if (data == null || mine.isEmpty()) {
            visible(data == null && !fetchFailed ? View.VISIBLE : View.GONE);
            avg.setText("–");
            avgSub.setText(data == null && !fetchFailed ? "Cijfers laden…" : "");
            graph.set(Collections.emptyList());
            calc.setVisibility(View.GONE);
            return;
        }
        visible(View.VISIBLE);

        // this subject's grades that count, oldest first, with their weights
        ArrayList<Grades.G> counting = new ArrayList<>();
        for (Grades.G g : mine) if (g.counts()) counting.add(g);
        Collections.sort(counting, (a, b) -> a.date != b.date ? Long.compare(a.date, b.date) : Integer.compare(a.volg, b.volg));
        double sum = 0, wsum = 0;
        boolean allWeights = true;
        ArrayList<double[]> points = new ArrayList<>();      // value, weight, running average
        TreeSet<Double> seen = new TreeSet<>();
        HashMap<Double, Integer> freq = new HashMap<>();
        for (Grades.G g : counting) {
            Double w = weights.get(g.kolomId);
            if (w == null) { allWeights = false; continue; }
            if (w <= 0) continue;                           // weight 0: doesn't count
            sum += w * g.value;
            wsum += w;
            points.add(new double[] { g.value, w, sum / wsum });
            seen.add(w);
            freq.put(w, freq.getOrDefault(w, 0) + 1);
        }
        double ours = wsum > 0 ? sum / wsum : Double.NaN;

        // the school's own average column of this period, if it has one
        Grades.G school = null;
        for (Grades.G g : mine) {
            if (!g.isAverage() || Double.isNaN(g.value)) continue;
            if (school == null || (g.soort == 2 && school.soort != 2)
                || (g.soort == 2) == (school.soort == 2) && g.volg > school.volg) school = g;
        }

        double shown = school != null ? school.value : (allWeights ? ours : Double.NaN);
        if (Double.isNaN(shown)) {
            avg.setText("–");
            avg.setTextColor(cText);
        } else {
            avg.setText(school != null ? school.str.trim().replace('.', ',') : fmt(shown, 2));
            Integer col = GradeColors.colorFor(fmt(shown, 2), dark);
            avg.setTextColor(col != null ? col : cText);
        }
        StringBuilder sub = new StringBuilder();
        int n = counting.size();
        sub.append(n).append(n == 1 ? " cijfer" : " cijfers");
        if (allWeights && wsum > 0) sub.append(" · weging ").append(fmtWeight(wsum));
        if (school != null && allWeights && !Double.isNaN(ours) && Math.abs(ours - school.value) >= 0.05) {
            sub.append("\nberekend: ").append(fmt(ours, 2));
        }
        if (fetchFailed && data != null && data.fetched > 0) sub.append("\n").append(Ago.updated(data.fetched));
        else if (!allWeights && fetchFailed) sub.append("\nweging onbekend (offline)");
        avgSub.setText(sub);
        avgLabel.setText(school != null ? "GEMIDDELDE" : "GEMIDDELDE (BEREKEND)");

        graph.set(points);

        // calculator: from the average shown and the weight of the grades so far
        if (!allWeights || Double.isNaN(shown) && !counting.isEmpty()) {
            calc.setVisibility(View.GONE);
            return;
        }
        curAvg = Double.isNaN(shown) ? 0 : shown;
        curWeight = wsum;
        weightSteps = new ArrayList<>(seen);
        for (double d : new double[] { 1, 2, 3, 4, 5 }) if (!weightSteps.contains(d) && (seen.isEmpty() || seen.last() < 10)) weightSteps.add(d);
        Collections.sort(weightSteps);
        if (Double.isNaN(weight)) {
            double best = 1;
            int bestN = -1;
            for (Map.Entry<Double, Integer> e : freq.entrySet()) {
                if (e.getValue() > bestN || e.getValue() == bestN && e.getKey() > best) { best = e.getKey(); bestN = e.getValue(); }
            }
            weight = best;
        }
        if (Double.isNaN(target)) {
            target = curWeight == 0 || curAvg < 5.5 ? 5.5 : Math.min(10, Math.ceil((curAvg + 0.05) * 2) / 2);
        }
        calc.setVisibility(View.VISIBLE);
        updateCalc();
    }

    /** From the school's average column and the grades it is made of (same weights as Magister). */
    private void renderAverage() {
        visible(View.VISIBLE);
        List<Grades.R> counting = new ArrayList<>();
        for (Grades.R r : related) if (r.counts) counting.add(r);
        Collections.sort(counting, (a, b) -> Integer.compare(a.volg, b.volg));
        double sum = 0, wsum = 0;
        ArrayList<double[]> points = new ArrayList<>();
        TreeSet<Double> seen = new TreeSet<>();
        HashMap<Double, Integer> freq = new HashMap<>();
        for (Grades.R r : counting) {
            sum += r.weight * r.value;
            wsum += r.weight;
            points.add(new double[] { r.value, r.weight, sum / wsum });
            seen.add(r.weight);
            freq.put(r.weight, freq.getOrDefault(r.weight, 0) + 1);
        }
        double ours = wsum > 0 ? sum / wsum : Double.NaN;
        double shown = !Double.isNaN(averageCol.value) ? averageCol.value : ours;
        if (Double.isNaN(shown)) {
            avg.setText("–");
            avg.setTextColor(cText);
        } else {
            avg.setText(!Double.isNaN(averageCol.value) ? averageCol.str.trim().replace('.', ',') : fmt(shown, 2));
            Integer c = GradeColors.colorFor(fmt(shown, 2), dark);
            avg.setTextColor(c != null ? c : cText);
        }
        avgLabel.setText("GEMIDDELDE");
        StringBuilder sub = new StringBuilder();
        int n = counting.size();
        sub.append(n).append(n == 1 ? " cijfer" : " cijfers");
        if (wsum > 0) sub.append(" · weging ").append(fmtWeight(wsum));
        if (!Double.isNaN(ours) && !Double.isNaN(averageCol.value) && Math.abs(ours - averageCol.value) >= 0.06) {
            sub.append("\nprecies: ").append(fmt(ours, 2));
        } else if (!Double.isNaN(ours) && n > 0) {
            sub.append("\nprecies: ").append(fmt(ours, 2));
        }
        if (fetchFailed && data.fetched > 0) sub.append("\n").append(Ago.updated(data.fetched));
        avgSub.setText(sub);
        graph.set(points);

        // calculator: from the exact average (unrounded) and the weight so far
        curAvg = Double.isNaN(ours) ? 0 : ours;
        curWeight = wsum;
        weightSteps = new ArrayList<>(seen);
        for (double d : new double[] { 1, 2, 3, 4, 5 }) if (!weightSteps.contains(d) && (seen.isEmpty() || seen.last() < 10)) weightSteps.add(d);
        Collections.sort(weightSteps);
        if (Double.isNaN(weight)) {
            double best = 1;
            int bestN = -1;
            for (Map.Entry<Double, Integer> e : freq.entrySet()) {
                if (e.getValue() > bestN || e.getValue() == bestN && e.getKey() > best) { best = e.getKey(); bestN = e.getValue(); }
            }
            weight = best;
        }
        if (Double.isNaN(target)) {
            target = curWeight == 0 || curAvg < 5.5 ? 5.5 : Math.min(10, Math.ceil((curAvg + 0.05) * 2) / 2);
        }
        calc.setVisibility(View.VISIBLE);
        updateCalc();
    }

    /** The extra tests' rows: "x  Weging toets 2  [-] 10x [+]". */
    private void buildMoreRows() {
        moreRows.removeAllViews();
        for (int i = 0; i < moreTests.size(); i++) {
            final int k = i;
            TextView val = text(fmtWeight(moreTests.get(k)) + "x", 15, sansSemi, cText);
            LinearLayout r = stepRow("Weging toets " + (k + 2), val, dir -> {
                double w = moreTests.get(k);
                double nw = w == Math.rint(w) ? w + dir : dir > 0 ? Math.floor(w) + 1 : Math.ceil(w) - 1;
                nw = Math.max(1, Math.min(MAX_WEIGHT, nw));
                if (nw == w) return;
                moreTests.set(k, nw);
                val.setText(fmtWeight(nw) + "x");
                MenuViews.tick(val);
                updateCalc();
            });
            TextView x = text("\uf00d", 13, faSolid, cSub);
            x.setGravity(Gravity.CENTER);
            x.setContentDescription("Toets " + (k + 2) + " weghalen");
            x.setOnClickListener(v -> { moreTests.remove(k); buildMoreRows(); updateCalc(); });
            // before the label, so the - and + line up with the rows above
            x.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            r.addView(x, 0, new LinearLayout.LayoutParams(px(22), px(34)));
            moreRows.addView(r);
        }
    }

    /** What you need (on average) on tests weighing {@code next} together, to reach target; rounded up to one decimal. */
    static double need(double target, double avg, double weight, double next) {
        double n = weight == 0 ? target : (target * (weight + next) - avg * weight) / next;
        return Math.ceil(n * 10 - 1e-9) / 10;
    }

    private void updateCalc() {
        targetValue.setText(fmt(target, 1));
        weightValue.setText(fmtWeight(weight) + "x");
        double sumW = weight;
        for (double w : moreTests) sumW += w;
        double need = need(target, curAvg, curWeight, sumW);
        SpannableStringBuilder b = new SpannableStringBuilder();
        if (need <= 1.0) {
            b.append("Dat haal je met elk cijfer, zelfs een ");
            bold(b, "1,0", null);
        } else if (need > 10.0) {
            b.append(moreTests.isEmpty() ? "Niet haalbaar met één toets: je zou een " : "Niet haalbaar met deze toetsen: je zou gemiddeld een ");
            bold(b, fmt(need, 1), dark ? GradeColors.RED_DARK : GradeColors.RED);
            b.append(" nodig hebben");
        } else {
            b.append(moreTests.isEmpty() ? "Je hebt minimaal een " : "Je hebt gemiddeld minimaal een ");
            Integer c = GradeColors.colorFor(fmt(need, 1), dark);
            bold(b, fmt(need, 1), c != null && need < 5.5 ? c : (Integer) cAccent);
            b.append(moreTests.isEmpty() ? " nodig" : " nodig op deze " + (moreTests.size() + 1) + " toetsen");
        }
        result.setText(b);
    }

    private void bold(SpannableStringBuilder b, String s, Integer color) {
        int st = b.length();
        b.append(s);
        b.setSpan(new StyleSpan(Typeface.BOLD), st, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (color != null) b.setSpan(new ForegroundColorSpan(color), st, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void stepTarget(int dir) {
        double t = Math.round((target + dir * 0.1) * 10) / 10.0;
        t = Math.max(1.0, Math.min(10.0, t));
        if (t == target) return;
        target = t;
        MenuViews.tick(targetValue);
        updateCalc();
    }

    /** Any weight: −/+ go by whole steps (from a fraction to the next whole one); tap the number to type one. */
    private void stepWeight(int dir) {
        double w = weight == Math.rint(weight) ? weight + dir : dir > 0 ? Math.floor(weight) + 1 : Math.ceil(weight) - 1;
        w = Math.max(1, Math.min(MAX_WEIGHT, w));
        if (w == weight) return;
        weight = w;
        MenuViews.tick(weightValue);
        updateCalc();
    }

    private static final double MAX_WEIGHT = 999;

    /** Type a value (weight or target) instead of stepping to it. */
    private void typeValue(boolean isWeight) {
        android.app.Activity a = BackHandler.activityOf(ctx);
        if (a == null) return;
        android.widget.EditText in = new android.widget.EditText(a);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        in.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789.,"));
        in.setText(isWeight ? fmtWeight(weight) : fmt(target, 1));
        in.setSelectAllOnFocus(true);
        in.setSingleLine(true);
        android.widget.FrameLayout box = new android.widget.FrameLayout(a);
        box.setPadding(px(22), px(8), px(22), 0);
        box.addView(in);
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(a)
            .setTitle(isWeight ? "Weging volgende toets" : "Gewenst gemiddelde")
            .setMessage(isWeight ? "Bijvoorbeeld 1, 2, 15 of 2,5" : "Tussen 1,0 en 10,0")
            .setView(box)
            .setNegativeButton("Annuleren", null)
            .setPositiveButton("OK", (dlg, b) -> {
                double v;
                try { v = Double.parseDouble(in.getText().toString().trim().replace(',', '.')); }
                catch (NumberFormatException e) { return; }
                if (Double.isNaN(v) || Double.isInfinite(v)) return;
                if (isWeight) {
                    if (v <= 0) return;
                    weight = Math.min(MAX_WEIGHT, Math.round(v * 100) / 100.0);
                } else {
                    target = Math.max(1.0, Math.min(10.0, Math.round(v * 10) / 10.0));
                }
                updateCalc();
            })
            .create();
        in.setOnEditorActionListener((v, id, ev) -> { d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); return true; });
        d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
        in.requestFocus();
    }

    static String fmt(double v, int decimals) {
        return String.format(Locale.ROOT, "%." + decimals + "f", v).replace('.', ',');
    }

    private static String fmtWeight(double w) {
        return w == Math.rint(w) ? String.valueOf((long) w) : fmt(w, w * 10 == Math.rint(w * 10) ? 1 : 2);
    }

    // ---------------------------------------------------------------- views

    private interface Step { void step(int dir); }

    private LinearLayout stepRow(String label, TextView value, Step step) {
        LinearLayout r = new LinearLayout(ctx);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, px(8), 0, 0);
        r.addView(text(label, 14, sans, cSub), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        value.setGravity(Gravity.CENTER);
        value.setFontFeatureSettings("tnum");
        TextView minus = stepButton("\uf068"), plus = stepButton("\uf067");
        minus.setContentDescription(label + " lager");
        plus.setContentDescription(label + " hoger");
        value.setContentDescription(null);
        r.addView(minus, new LinearLayout.LayoutParams(px(34), px(34)));
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(px(58), ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = px(5);
        vlp.rightMargin = px(5);
        r.addView(value, vlp);
        r.addView(plus, new LinearLayout.LayoutParams(px(34), px(34)));
        repeat(minus, () -> step.step(-1));
        repeat(plus, () -> step.step(1));
        return r;
    }

    private TextView stepButton(String glyph) {
        TextView t = text(glyph, 13, faSolid, cAccent);
        t.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setStroke(px(1.2f), MenuViews.withAlpha(cAccent, 0.6f));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(MenuViews.withAlpha(cAccent, 0.2f)), g, null));
        return t;
    }

    /** Tap = one step; hold = repeat. Keeps the list from scrolling while held. */
    private void repeat(View v, Runnable step) {
        final Runnable[] loop = new Runnable[1];
        loop[0] = () -> { step.run(); main.postDelayed(loop[0], 90); };
        v.setOnTouchListener((x, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    x.setPressed(true);
                    if (x.getParent() != null) x.getParent().requestDisallowInterceptTouchEvent(true);
                    step.run();
                    main.postDelayed(loop[0], 450);
                    return true;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                    x.setPressed(false);
                    main.removeCallbacks(loop[0]);
                    return true;
                default: return true;
            }
        });
    }

    private TextView text(String s, float sp, Typeface tf, int color) {
        TextView t = new TextView(ctx);
        t.setText(s);
        Scale.text(t, sp);
        t.setTypeface(tf);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    private Typeface font(String asset, Typeface fallback) {
        try { return Typeface.createFromAsset(ctx.getAssets(), asset); } catch (Throwable t) { return fallback; }
    }

    private int px(float v) { return Math.round(v * dp); }

    /** Grades over time (dots, bigger = heavier), joined by a line; 5,5 dashed. */
    private final class Graph extends View {
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG),
            pass = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private List<double[]> pts = Collections.emptyList();

        Graph(Context c) {
            super(c);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(px(2));
            line.setStrokeJoin(Paint.Join.ROUND);
            line.setColor(MenuViews.withAlpha(cAccent, 0.75f));
            pass.setStyle(Paint.Style.STROKE);
            pass.setStrokeWidth(px(1));
            pass.setColor(MenuViews.withAlpha(cSub, 0.6f));
            pass.setPathEffect(new DashPathEffect(new float[] { px(4), px(4) }, 0));
            label.setColor(cSub);
            label.setTextSize(px(10));
            label.setTypeface(sans);
        }

        void set(List<double[]> p) {
            pts = p;
            StringBuilder d = new StringBuilder(p.isEmpty() ? "" : "Grafiek van je cijfers: ");
            for (int i = 0; i < p.size(); i++) d.append(i == 0 ? "" : ", ").append(fmt(p.get(i)[0], 1));
            setContentDescription(d);
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            if (pts.isEmpty()) return;
            // inset by the biggest dot, so no dot is cut off at the edges
            float maxRad = 0;
            for (double[] p : pts) maxRad = Math.max(maxRad, radius(p[1]));
            float l = maxRad + px(1), r = getWidth() - px(22) - maxRad, t = maxRad + px(1), b = getHeight() - maxRad - px(1);
            // y: 1..10, but zoomed in on where the grades are (keeping 5,5 in view)
            double lo = 10, hi = 1;
            for (double[] p : pts) { double v = p[showAverage ? 2 : 0]; lo = Math.min(lo, v); hi = Math.max(hi, v); }
            lo = Math.max(1, Math.min(lo, 5.5) - 0.5);
            hi = Math.min(10, Math.max(hi, 5.5) + 0.5);
            final double flo = lo, fhi = hi;
            java.util.function.DoubleUnaryOperator y = v -> b - (v - flo) / (fhi - flo) * (b - t);
            float y55 = (float) y.applyAsDouble(5.5);
            c.drawLine(l - maxRad, y55, r + maxRad, y55, pass);
            c.drawText("5,5", r + maxRad + px(4), y55 + px(3.5f), label);
            int n = pts.size();
            float step = n > 1 ? (r - l) / (n - 1) : 0;
            path.reset();
            for (int i = 0; i < n; i++) {
                float x = n > 1 ? l + i * step : (l + r) / 2;
                float yy = (float) y.applyAsDouble(pts.get(i)[showAverage ? 2 : 0]);
                if (i == 0) path.moveTo(x, yy); else path.lineTo(x, yy);
            }
            if (n > 1) c.drawPath(path, line);
            for (int i = 0; i < n; i++) {
                double[] p = pts.get(i);
                float x = n > 1 ? l + i * step : (l + r) / 2;
                Integer col = GradeColors.colorFor(fmt(p[0], 1), dark);
                dot.setColor(col != null ? col : cText);
                double v = p[showAverage ? 2 : 0];
                Integer ac = showAverage ? GradeColors.colorFor(fmt(v, 1), dark) : col;
                dot.setColor(ac != null ? ac : cText);
                c.drawCircle(x, (float) y.applyAsDouble(v), showAverage ? px(2.6f) : radius(p[1]), dot);
            }
        }

        /** Dot size by weight. */
        private float radius(double w) { return px(2.6f) + px(0.7f) * (float) Math.min(4, Math.max(0, w - 1)); }
    }

    // ---------------------------------------------------------------- "bijgewerkt … geleden"

    static final class Ago {
        static String updated(long t) {
            long min = (System.currentTimeMillis() - t) / 60000;
            if (min < 1) return "bijgewerkt zojuist";
            if (min < 60) return "bijgewerkt " + min + " min geleden";
            if (min < 24 * 60) return "bijgewerkt " + (min / 60) + " uur geleden";
            long d = min / (24 * 60);
            return "bijgewerkt " + (d == 1 ? "gisteren" : d + " dagen geleden");
        }
    }
}

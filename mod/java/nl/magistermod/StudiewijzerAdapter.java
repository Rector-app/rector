package nl.magistermod;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.DataSetObserver;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.HeaderViewListAdapter;
import android.widget.LinearLayout;
import android.widget.ListAdapter;
import android.widget.ListView;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * The Studiewijzers page: one row per subject with its periods as buttons
 * ("Biologie   [Periode 1] [Periode 2]") instead of a long list of titles.
 *
 * Wraps MAUI's ListViewAdapter of that page (found by the toolbar title, see Sidebar).
 * The titles are read from MAUI's own rows (the C# items can't be read from Java) and
 * taken apart by {@link StudiewijzerNames}. A button "taps" MAUI's row of that
 * studiewijzer, so it opens as before; a tap on the subject opens its latest one.
 * Pull to refresh stays MAUI's.
 */
final class StudiewijzerAdapter extends BaseAdapter {
    static final String PAGE = "Studiewijzers";
    // (weak both ways: the adapter holds its list, and every visit to the page makes a new one)
    private static final WeakHashMap<ListView, WeakReference<StudiewijzerAdapter>> byList = new WeakHashMap<>();

    private final ListView lv;
    private final ListAdapter inner;
    private final AdapterView.OnItemClickListener click;
    private final HashMap<Integer, String> titles = new HashMap<>();              // item identity -> title
    private final HashMap<Integer, WeakReference<View>> rows = new HashMap<>();   // item identity -> MAUI row
    private List<StudiewijzerNames.Group> groups = new ArrayList<>();
    private int builtFor = -1;
    private int nameWidth;
    private boolean dark;
    private int cText, cLine, cAccent;
    private Typeface semi;

    /** MAUI's AutomationId of the list, as Android sees it (content description or tag). */
    private static final String LIST_ID = "StudiewijzersListView";

    /**
     * Take over the Studiewijzers list (once): the one with its AutomationId, or the list
     * on screen when the toolbar says Studiewijzers. Called after every layout pass,
     * before drawing, so MAUI's own list is never shown.
     */
    static void attach(View content, boolean byTitle) {
        if (content == null) return;
        ListView lv = marked(content);
        if (lv == null && byTitle) lv = findList(content);
        WeakReference<StudiewijzerAdapter> known = lv == null ? null : byList.get(lv);
        if (known != null && known.get() != null) {
            StudiewijzerAdapter sa = known.get();
            sa.guardEmpty();
            if (sa.builtFor != StudiewijzerOwn.version) { sa.rebuild(); sa.notifyDataSetChanged(); }   // changed in Instellingen
            return;
        }
        if (lv == null || lv.getAdapter() == null) return;
        ListAdapter a = lv.getAdapter();
        if (a instanceof HeaderViewListAdapter) a = ((HeaderViewListAdapter) a).getWrappedAdapter();
        if (a == null || a instanceof StudiewijzerAdapter || a instanceof MenuAdapter) return;
        try {
            StudiewijzerAdapter sa = new StudiewijzerAdapter(lv, a);
            byList.put(lv, new WeakReference<>(sa));
            sa.rebuild();
            sa.shownAt = android.os.SystemClock.uptimeMillis();
            sa.guardEmpty();
            a.registerDataSetObserver(sa.observer);
            lv.setAdapter(sa);
            lv.setOnItemClickListener(sa::onRowClick);
            lv.setOnItemLongClickListener(null);
            lv.setDivider(null);
            lv.setDividerHeight(0);
            lv.setSelector(new ColorDrawable(Color.TRANSPARENT));
            // this layout pass was for MAUI's rows: skip drawing it, the next one has ours
            final ListView list = lv;
            lv.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    list.getViewTreeObserver().removeOnPreDrawListener(this);
                    return false;
                }
            });
            Log.i("Rector", "studiewijzers: " + a.getCount() + " in " + sa.groups.size() + " subjects (list "
                + lv.getContentDescription() + ", by title " + byTitle + ")");
        } catch (Throwable t) {
            Log.w("Rector", "studiewijzers", t);
        }
    }

    private static ListView marked(View v) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof ListView) {
            CharSequence d = v.getContentDescription();
            Object t = v.getTag();
            if ((d != null && LIST_ID.contentEquals(d)) || LIST_ID.equals(t)) return (ListView) v;
            return null;
        }
        // MAUI's renderer around the list may carry it
        CharSequence d = v.getContentDescription();
        if (d != null && LIST_ID.contentEquals(d)) { ListView l = findList(v); if (l != null) return l; }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ListView r = marked(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private static ListView findList(View v) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof ListView && v.isShown()) return (ListView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ListView r = findList(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private StudiewijzerAdapter(ListView lv, ListAdapter inner) {
        this.lv = lv;
        this.inner = inner;
        this.click = lv.getOnItemClickListener();
        try { semi = Typeface.createFromAsset(lv.getContext().getAssets(), "OpenSans-Semibold.ttf"); }
        catch (Throwable t) { semi = Typeface.DEFAULT_BOLD; }
        lv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (r - l != or - ol) measureNames(); });
    }

    private final DataSetObserver observer = new DataSetObserver() {
        @Override public void onChanged() { rebuild(); notifyDataSetChanged(); }
        @Override public void onInvalidated() { rebuild(); notifyDataSetInvalidated(); }
    };

    private static int keyAt(ListAdapter a, int i) {
        try {
            Object o = a.getItem(i);
            return o == null ? -1 - i : o.hashCode();
        } catch (Throwable t) {
            return -1 - i;
        }
    }

    // ---------------------------------------------------------------- "Geen gegevens gevonden"

    private static final String NO_DATA = "Geen gegevens gevonden";
    private static final long NO_DATA_GRACE = 1500;
    private long shownAt;
    private WeakReference<View> noData = new WeakReference<>(null);

    /**
     * The page is shown before its list is filled (from the cache, a moment later), so
     * MAUI's "Geen gegevens gevonden" flashes. Keep it invisible for a moment; if the
     * list is really empty it shows after that.
     */
    void guardEmpty() {
        View nd = noData.get();
        if (nd == null || !nd.isAttachedToWindow()) {
            nd = null;
            View page = lv;
            for (int up = 0; up < 6 && nd == null && page.getParent() instanceof View; up++) {
                page = (View) page.getParent();
                TextView t = findText(page, NO_DATA);
                if (t != null) nd = t.getParent() instanceof View ? (View) t.getParent() : t;
            }
            if (nd == null) return;
            noData = new WeakReference<>(nd);
        }
        long left = NO_DATA_GRACE - (android.os.SystemClock.uptimeMillis() - shownAt);
        boolean hide = left > 0 && inner.getCount() == 0;
        if (hide && nd.getAlpha() != 0f) {
            nd.setAlpha(0f);
            final View v = nd;
            v.postDelayed(() -> { if (v.getAlpha() == 0f) v.animate().alpha(1f).setDuration(150); }, left);
        } else if (!hide && nd.getAlpha() == 0f && left <= 0) {
            nd.setAlpha(1f);
        }
    }

    private static TextView findText(View v, String text) {
        if (v instanceof TextView) return text.contentEquals(((TextView) v).getText()) ? (TextView) v : null;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView r = findText(g.getChildAt(i), text);
                if (r != null) return r;
            }
        }
        return null;
    }

    private void rebuild() {
        int n = inner.getCount();
        List<String> ts = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int k = keyAt(inner, i);
            String t = titles.get(k);
            if (t == null) {
                try {
                    View row = inner.getView(i, null, lv);           // MAUI's row; its text is the title
                    TextView tv = Sidebar.labelView(row);
                    t = tv == null ? "" : tv.getText().toString().trim();
                    titles.put(k, t);
                    rows.put(k, new WeakReference<>(row));
                } catch (Throwable e) {
                    Log.w("Rector", "studiewijzer row " + i, e);
                    t = "";
                }
            }
            ts.add(t);
        }
        Context c = lv.getContext();
        builtFor = StudiewijzerOwn.version;
        groups = StudiewijzerOwn.group(c, ts);
        StudiewijzerOwn.see(c, ts);
        measureNames();
    }

    // ---------------------------------------------------------------- looks

    private void style() {
        Context c = lv.getContext();
        dark = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        cText = dark ? 0xFFFFFFFF : 0xFF011423;
        cLine = dark ? 0xFF2A2A30 : 0xFFE0E0E0;
        cAccent = dark ? MenuViews.ACCENT_DARK : MenuViews.ACCENT;
    }

    /** The subjects form a column: as wide as the longest name, at most 45% of the list. */
    private void measureNames() {
        float dp = Scale.dp(lv.getContext());
        Paint p = new Paint();
        p.setTypeface(semi);
        p.setTextSize(15 * Scale.sp(lv.getContext()));
        float w = 0;
        for (StudiewijzerNames.Group g : groups) w = Math.max(w, p.measureText(g.name));
        int max = lv.getWidth() > 0 ? Math.round(lv.getWidth() * 0.45f) : Math.round(180 * dp);
        int want = Math.min(max, Math.round(w + 20 * dp));
        if (want != nameWidth) { nameWidth = want; notifyDataSetChanged(); }
    }

    private int px(float v) { return Math.round(v * Scale.dp(lv.getContext())); }

    // ---------------------------------------------------------------- adapter

    @Override public int getCount() { return groups.size(); }
    @Override public Object getItem(int p) { return groups.get(p); }
    @Override public long getItemId(int p) { return p; }
    @Override public boolean hasStableIds() { return false; }

    @Override public View getView(int p, View convert, ViewGroup parent) {
        style();
        Row row = convert instanceof Row && ((Row) convert).dark == dark ? (Row) convert : new Row(lv.getContext(), dark);
        row.bind(groups.get(p));
        return row;
    }

    private void onRowClick(AdapterView<?> parent, View view, int pos, long id) {
        int p = pos - lv.getHeaderViewsCount();
        if (p < 0 || p >= groups.size()) return;
        List<StudiewijzerNames.Entry> es = groups.get(p).entries;
        if (!es.isEmpty()) open(es.get(es.size() - 1));                 // the latest period
    }

    /** Let MAUI open this studiewijzer, as if its own row was tapped. */
    private void open(StudiewijzerNames.Entry e) {
        if (click == null || e.index >= inner.getCount()) return;
        WeakReference<View> r = rows.get(keyAt(inner, e.index));
        View v = r == null ? null : r.get();
        MenuViews.tick(lv);
        // MAUI takes one off for its header (as for the side menu)
        click.onItemClick(lv, v != null ? v : new View(lv.getContext()), e.index + 1, e.index);
    }

    /** Subject name | period buttons (wrapping onto more lines); a line underneath. */
    private final class Row extends LinearLayout {
        final boolean dark;
        final TextView name;
        final Flow chips;
        private final Paint line = new Paint();

        Row(Context c, boolean dark) {
            super(c);
            this.dark = dark;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(px(56));
            setPadding(px(16), px(9), px(12), px(9));
            setWillNotDraw(false);
            line.setColor(cLine);
            setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x22FFFFFF : 0x14000000), null, new ColorDrawable(Color.WHITE)));
            name = new TextView(c);
            name.setTypeface(semi);
            Scale.text(name, 15);
            name.setTextColor(cText);
            name.setMaxLines(2);
            name.setPadding(0, 0, px(8), 0);
            addView(name, new LayoutParams(nameWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
            chips = new Flow(c);
            addView(chips, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        void bind(StudiewijzerNames.Group g) {
            name.setText(g.name);
            if (name.getLayoutParams().width != nameWidth) { name.getLayoutParams().width = nameWidth; name.requestLayout(); }
            chips.removeAllViews();
            for (StudiewijzerNames.Entry e : g.entries) chips.addView(chip(e));
        }

        private TextView chip(StudiewijzerNames.Entry e) {
            TextView t = new TextView(getContext());
            t.setText(e.label);
            t.setTypeface(semi);
            Scale.text(t, 14);
            t.setTextColor(cText);
            t.setSingleLine(true);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(px(36));
            int pad = Scale.big(getContext()) ? 10 : 15;            // tighter with a large display size: two still fit
            t.setPadding(px(pad), px(6), px(pad), px(6));
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(px(7));
            g.setStroke(Math.max(1, px(1.2f)), MenuViews.withAlpha(cAccent, dark ? 0.75f : 0.9f));
            GradientDrawable mask = new GradientDrawable();
            mask.setCornerRadius(px(7));
            mask.setColor(Color.WHITE);
            t.setBackground(new RippleDrawable(ColorStateList.valueOf(MenuViews.withAlpha(cAccent, 0.25f)), g, mask));
            t.setContentDescription(e.title);
            t.setOnClickListener(v -> open(e));
            return t;
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float h = Math.max(1, px(0.7f));
            c.drawRect(px(16), getHeight() - h, getWidth(), getHeight(), line);
        }
    }

    /** Children left to right, on the next line when full. */
    private final class Flow extends ViewGroup {
        Flow(Context c) { super(c); }

        @Override protected void onMeasure(int ws, int hs) {
            int max = MeasureSpec.getSize(ws), gap = px(8);
            int x = 0, y = 0, lineH = 0, widest = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                v.measure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int w = v.getMeasuredWidth(), h = v.getMeasuredHeight();
                if (x > 0 && x + w > max) { x = 0; y += lineH + gap; lineH = 0; }
                x += w + gap;
                lineH = Math.max(lineH, h);
                widest = Math.max(widest, x - gap);
            }
            setMeasuredDimension(MeasureSpec.getMode(ws) == MeasureSpec.EXACTLY ? max : widest, y + lineH);
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int max = r - l, gap = px(8);
            int x = 0, y = 0, lineH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                int w = v.getMeasuredWidth(), h = v.getMeasuredHeight();
                if (x > 0 && x + w > max) { x = 0; y += lineH + gap; lineH = 0; }
                v.layout(x, y, x + w, y + h);
                x += w + gap;
                lineH = Math.max(lineH, h);
            }
        }
    }
}

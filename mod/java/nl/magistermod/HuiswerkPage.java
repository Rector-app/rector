package nl.magistermod;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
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
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.drawerlayout.widget.DrawerLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Locale;

/**
 * Huiswerk: homework and tests from the timetable (afspraken with InfoType or Inhoud), by day.
 *  - "Te doen" (from today; done ones stay, ticked) · "Alles" (also the past week)
 *  - tick a row to mark it done (or not) in Magister: PUT the afspraak with Afgerond
 *  - tap for the whole text and attachments
 * Kept in files/mmplus/huiswerk.json, so it works offline too.
 */
final class HuiswerkPage extends ExtraPage {
    private static final String TAG = "Rector", FILE = "huiswerk.json";
    private static final String[] TYPES = { "", "Huiswerk", "Proefwerk", "Tentamen", "SO", "Mondeling", "Informatie", "Aantekening" };
    private static boolean all;

    private static final class Item {
        int id, info, uur, status;
        String vak = "", text = "", lokatie = "";
        long start;
        boolean done;
        JSONObject raw;
        JSONArray files;                    // null: not asked yet
        boolean asked;
        boolean isTest() { return info >= 2 && info <= 5; }
    }

    private final List<Item> items = new ArrayList<>();
    private long fetched;
    private boolean loading, failed;
    private Item current;
    private final java.util.Set<Integer> busy = new java.util.HashSet<>();

    /** Ticks you set: id -> {done, when Magister had it (0: on its way)}. A list asked for before that still has the old one. */
    private final Map<Integer, long[]> ticked = new java.util.concurrent.ConcurrentHashMap<>();

    private FrameLayout body;
    private LinearLayout tabs;
    private TextView tTodo, tAll;
    private ListView list;
    private ScrollView scroll;
    private View listWrap, skel;
    private final List<Object> rows = new ArrayList<>();
    private Adapter adapter;

    HuiswerkPage(Activity a, DrawerLayout d) { super(a, d); }

    @Override String label() { return HUISWERK; }
    @Override CharSequence title() { return current != null ? (current.vak.isEmpty() ? HUISWERK : current.vak) : HUISWERK; }
    @Override boolean navBack() { return current != null; }
    @Override void onOpen() { current = null; if (body != null) render(); }
    @Override boolean back() { if (current != null) { current = null; render(); return true; } return false; }

    @Override void onShow() {
        if (items.isEmpty()) parse(Store.read(ctx, FILE));
        render();
        load();
    }

    @Override void onInsets(int bottom) {
        if (list != null) list.setPadding(0, 0, 0, bottom + px(16));
        if (scroll != null) scroll.setPadding(0, 0, 0, bottom + px(16));
    }

    // ---------------------------------------------------------------- data

    private void parse(JSONObject o) {
        fetched = o.optLong("t");
        JSONArray a = o.optJSONArray("items");
        if (a == null) return;
        items.clear();
        Abbr.Table abbr = null;
        try { abbr = Abbr.table(ctx); } catch (Throwable ignored) { }
        for (int i = 0; i < a.length(); i++) {
            JSONObject j = a.optJSONObject(i);
            if (j == null) continue;
            int info = j.optInt("InfoType");
            String inh = Opdrachten.str(j, "Inhoud");
            boolean files = j.optBoolean("HeeftBijlagen");
            if (info == 0 && emptyHtml(inh) && !files) continue;
            Item it = new Item();
            it.raw = j;
            it.id = j.optInt("Id");
            it.info = info;
            it.text = inh;
            it.done = j.optBoolean("Afgerond");
            it.status = j.optInt("Status");
            it.uur = j.optInt("LesuurVan", j.optInt("Lesuur"));
            it.start = Accounts.parseDate(Opdrachten.str(j, "Start").isEmpty() ? Opdrachten.str(j, "Begin") : Opdrachten.str(j, "Start"));
            JSONArray vakken = j.optJSONArray("Vakken");
            String vak = vakken != null && vakken.length() > 0 && vakken.optJSONObject(0) != null ? vakken.optJSONObject(0).optString("Naam", "") : "";
            if (vak.isEmpty()) vak = Opdrachten.str(j, "Omschrijving");
            if (vak.isEmpty()) vak = Opdrachten.str(j, "Onderwerp");
            it.vak = StudiewijzerNames.subjectName(vak);
            it.lokatie = Opdrachten.str(j, "Lokatie");
            items.add(it);
        }
        items.sort((x, y) -> Long.compare(x.start, y.start));
    }

    private void load() {
        if (loading) return;
        loading = true;
        final Context app = ctx.getApplicationContext();
        final long started = android.os.SystemClock.uptimeMillis();
        ExtraPage.IO.execute(() -> {
            JSONObject res = null;
            try {
                Accounts.Session s = Accounts.require(app);
                LocalDate today = LocalDate.now();
                JSONArray a = s.get("/personen/" + s.personId + "/afspraken?van=" + today.minusDays(7) + "&tot=" + today.plusDays(28)).optJSONArray("Items");
                for (int i = 0; a != null && i < a.length(); i++) {
                    long[] t = a.optJSONObject(i) == null ? null : ticked.get(a.optJSONObject(i).optInt("Id"));
                    if (t != null && (t[1] == 0 || t[1] > started)) a.optJSONObject(i).put("Afgerond", t[0] == 1);
                }
                res = new JSONObject().put("t", System.currentTimeMillis()).put("items", a == null ? new JSONArray() : a);
                Store.write(app, FILE, res);
            } catch (Throwable t) { failed("huiswerk", t); }
            final JSONObject fr = res;
            main.post(() -> {
                loading = false;
                failed = fr == null;
                if (fr != null) {
                    int keep = current != null ? current.id : 0;
                    parse(fr);
                    if (keep != 0) for (Item it : items) if (it.id == keep) current = it;
                }
                render();
                refreshDone(fr != null);
            });
        });
    }

    /** Done / not done, in Magister. */
    private void toggle(Item it) {
        if (busy.contains(it.id) || it.raw == null) return;
        busy.add(it.id);
        boolean to = !it.done;
        ticked.put(it.id, new long[] { to ? 1 : 0, 0 });
        it.done = to;                                   // at once; back if it fails
        render();
        final Context app = ctx.getApplicationContext();
        ExtraPage.IO.execute(() -> {
            boolean ok = false;
            try {
                Accounts.Session s = Accounts.require(app);
                JSONObject body = new JSONObject(it.raw.toString()).put("Afgerond", to);
                s.call("PUT", "/api/personen/" + s.personId + "/afspraken/" + it.id, body.toString());
                it.raw.put("Afgerond", to);
                ticked.put(it.id, new long[] { to ? 1 : 0, android.os.SystemClock.uptimeMillis() });
                ok = true;
                JSONObject kept = Store.read(app, FILE);              // what you see offline
                JSONArray a = kept.optJSONArray("items");
                for (int i = 0; a != null && i < a.length(); i++) {
                    JSONObject j = a.optJSONObject(i);
                    if (j != null && j.optInt("Id") == it.id) { j.put("Afgerond", to); Store.write(app, FILE, kept); break; }
                }
            } catch (Throwable t) { failed("afgerond", t); }
            final boolean fok = ok;
            main.post(() -> {
                busy.remove(it.id);
                if (!fok) {
                    ticked.remove(it.id);
                    it.done = !to;
                    for (Item x : items) if (x.id == it.id) x.done = !to;       // (refreshed meanwhile: another object)
                    toast("Dat lukte niet: " + problem);
                }
                render();
            });
        });
    }

    // ---------------------------------------------------------------- views

    @Override void build() {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(cBg);
        tabs = new LinearLayout(ctx);
        tabs.setPadding(px(12), px(10), px(12), px(8));
        tTodo = chip("Te doen");
        tAll = chip("Alles");
        tTodo.setMinHeight(px(38));
        tAll.setMinHeight(px(38));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.rightMargin = px(8);
        tabs.addView(tTodo, lp);
        tabs.addView(tAll, new LinearLayout.LayoutParams(0, -2, 1f));
        tTodo.setOnClickListener(v -> { if (all) { all = false; MenuViews.tick(v); render(); } });
        tAll.setOnClickListener(v -> { if (!all) { all = true; MenuViews.tick(v); render(); } });
        col.addView(tabs);
        body = new FrameLayout(ctx);
        list = new ListView(ctx);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setClipToPadding(false);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            Object o = pos < rows.size() ? rows.get(pos) : null;
            if (o instanceof Item) { MenuViews.tick(v); current = (Item) o; render(); scroll.scrollTo(0, 0); levelIn(true); }
        });
        listWrap = refreshable(list, this::load);
        body.addView(listWrap, new FrameLayout.LayoutParams(-1, -1));
        scroll = new ScrollView(ctx);
        scroll.setClipToPadding(false);
        body.addView(refreshable(scroll, this::load), new FrameLayout.LayoutParams(-1, -1));
        skel = skeleton(8);
        body.addView(skel, new FrameLayout.LayoutParams(-1, -1));
        col.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));
        cover.addView(col, new FrameLayout.LayoutParams(-1, -1));
        if (bottomInset >= 0) onInsets(bottomInset);
        render();
    }

    private void render() {
        if (body == null) return;
        boolean isList = current == null;
        tabs.setVisibility(isList ? View.VISIBLE : View.GONE);
        listWrap.setVisibility(isList ? View.VISIBLE : View.GONE);
        ((View) scroll.getParent()).setVisibility(isList ? View.GONE : View.VISIBLE);
        skel.setVisibility(isList && loading && items.isEmpty() && fetched == 0 ? View.VISIBLE : View.GONE);
        setOffline(failed && fetched > 0, fetched);
        setChip(tTodo, !all);
        setChip(tAll, all);
        if (isList) renderList();
        else { scroll.removeAllViews(); scroll.addView(detail(current)); }
        refreshToolbar();
    }

    private static final class Section { final String text; Section(String t) { text = t; } }

    private void renderList() {
        rows.clear();
        LocalDate today = LocalDate.now(), cur = null;
        for (Item it : items) {
            LocalDate d = Instant.ofEpochMilli(it.start).atZone(ZoneId.systemDefault()).toLocalDate();
            if (!all && d.isBefore(today)) continue;          // done ones stay, with a filled circle
            if (!d.equals(cur)) {
                cur = d;
                String day = fmtDate(it.start, false);
                rows.add(new Section(Character.toUpperCase(day.charAt(0)) + day.substring(1)));
            }
            rows.add(it);
        }
        if (rows.isEmpty() && !(loading && items.isEmpty())) rows.add(new Section(failed && fetched == 0 ? problem : all ? "Geen huiswerk" : "Geen huiswerk vanaf vandaag"));
        rows.add(new Object[] { "link" });
        adapter.notifyDataSetChanged();
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 3; }
        @Override public int getItemViewType(int i) { Object o = rows.get(i); return o instanceof Section ? 0 : o instanceof Item ? 1 : 2; }
        @Override public boolean isEnabled(int i) { return rows.get(i) instanceof Item; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Object o = rows.get(i);
            if (o instanceof Section) {
                TextView t = v instanceof TextView ? (TextView) v : sectionTitle("");
                t.setText(((Section) o).text.toUpperCase(Locale.ROOT));
                return t;
            }
            if (!(o instanceof Item)) return appLink(v);
            Row r = v instanceof Row ? (Row) v : new Row(ctx);
            r.set((Item) o);
            return r;
        }
    }

    /** "Pagina van Magister" at the end of a list. */
    View appLink(View v) {
        if (v instanceof TextView && "applink".equals(v.getTag())) return v;
        TextView t = text("Pagina van Magister openen", 14, sansSemi, cAccent);
        t.setTag("applink");
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(16), px(22), px(16), px(22));
        t.setOnClickListener(x -> openAppPage());
        return t;
    }

    private final class Row extends LinearLayout {
        final Check check;
        final TextView title, sub;
        final LinearLayout right;
        Item item;

        Row(Context c) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(ripple());
            setPadding(px(6), px(8), px(16), px(8));
            check = new Check(c);
            check.setOnClickListener(v -> { if (item != null) { MenuViews.tick(v); toggle(item); } });
            addView(check, new LayoutParams(px(48), px(48)));
            LinearLayout mid = new LinearLayout(c);
            mid.setOrientation(VERTICAL);
            title = text("", 15, sansSemi, cText);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            sub = text("", 13, sans, cSub);
            sub.setPadding(0, px(3), 0, 0);
            sub.setMaxLines(2);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            sub.setLineSpacing(0, 1.15f);
            mid.addView(title);
            mid.addView(sub);
            addView(mid, new LayoutParams(0, -2, 1f));
            right = new LinearLayout(c);
            right.setPadding(px(8), 0, 0, 0);
            addView(right);
        }

        void set(Item it) {
            item = it;
            check.set(it.done, it.isTest() ? red() : cAccent);
            check.setContentDescription(it.done ? "Afgerond; tik om terug te zetten" : "Markeer als afgerond");
            title.setText(it.vak + (it.uur > 0 ? "  · " + it.uur + "e uur" : ""));
            title.setAlpha(it.done ? 0.55f : 1f);
            String plain = android.text.Html.fromHtml(it.text, android.text.Html.FROM_HTML_MODE_COMPACT).toString().trim().replaceAll("\\s+", " ");
            sub.setText(plain.isEmpty() ? (it.info == 0 ? "Bijlage" : TYPES[Math.min(it.info, TYPES.length - 1)]) : plain);
            sub.setAlpha(it.done ? 0.55f : 1f);
            right.removeAllViews();
            if (it.isTest()) right.addView(pill(TYPES[it.info], it.info == 4 ? orange() : red()));
            else if (it.status == 4 || it.status == 5) right.addView(pill("Vervalt", cSub));
        }
    }

    /** A round check box: open circle, or filled with a tick. */
    private final class Check extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path tick = new android.graphics.Path();
        private boolean on;
        private int color;

        Check(Context c) { super(c); setBackground(ripple()); }

        void set(boolean on, int color) { this.on = on; this.color = color; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = px(11);
            p.setStrokeWidth(px(2));
            if (on) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(green());
                c.drawCircle(cx, cy, r, p);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(dark ? 0xFF0B1A2A : 0xFFFFFFFF);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                tick.reset();
                tick.moveTo(cx - r * 0.45f, cy + r * 0.02f);
                tick.lineTo(cx - r * 0.1f, cy + r * 0.38f);
                tick.lineTo(cx + r * 0.5f, cy - r * 0.35f);
                c.drawPath(tick, p);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setColor(MenuViews.withAlpha(color, 0.8f));
                c.drawCircle(cx, cy, r, p);
            }
        }
    }

    private final java.util.Set<Integer> filesLoading = new java.util.HashSet<>();

    private void loadFiles(Item it) {
        if (!filesLoading.add(it.id)) return;
        final Context app = ctx.getApplicationContext();
        ExtraPage.IO.execute(() -> {
            JSONArray got = null;
            try {
                Accounts.Session s = Accounts.require(app);
                got = s.get("/personen/" + s.personId + "/afspraken/" + it.id).optJSONArray("Bijlagen");
                if (got == null) got = new JSONArray();
            } catch (Throwable t) { failed("bijlagen", t); }
            final JSONArray f = got;
            main.post(() -> {
                filesLoading.remove(it.id);
                for (Item x : items) if (x.id == it.id) { x.files = f; x.asked = true; }
                it.files = f; it.asked = true;
                if (current != null && current.id == it.id) render();
            });
        });
    }

    private View detail(Item it) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, px(8), 0, px(16));
        TextView t = text(it.vak, 20, sansSemi, cText);
        t.setPadding(px(16), px(8), px(16), px(4));
        col.addView(t);
        String when = fmtDate(it.start, true) + (it.uur > 0 ? " · " + it.uur + "e uur" : "") + (it.lokatie.isEmpty() ? "" : " · " + it.lokatie);
        TextView w = text(when, 14, sans, cSub);
        w.setPadding(px(16), 0, px(16), px(8));
        col.addView(w);
        if (it.info > 0 && it.info < TYPES.length) {
            LinearLayout pr = new LinearLayout(ctx);
            pr.setPadding(px(16), 0, px(16), px(8));
            pr.addView(pill(TYPES[it.info], it.isTest() ? (it.info == 4 ? orange() : red()) : cAccent));
            col.addView(pr);
        }
        TextView d = html(it.text, 15, cText);
        d.setPadding(px(16), px(6), px(16), px(8));
        col.addView(d);
        JSONArray b = it.files != null ? it.files : it.raw == null ? null : it.raw.optJSONArray("Bijlagen");
        if (b != null && b.length() > 0) {
            col.addView(sectionTitle("Bijlagen"));
            col.addView(attachments(b));
        } else if (it.files == null && it.raw != null && it.raw.optBoolean("HeeftBijlagen")) {
            // the list only says that there are some
            col.addView(sectionTitle("Bijlagen"));
            TextView wait = text(it.asked ? "Bijlagen konden niet worden geladen. Tik om het opnieuw te proberen." : "Laden…", 14, sans, cSub);
            wait.setPadding(px(16), px(8), px(16), px(8));
            if (it.asked) wait.setOnClickListener(v -> { it.asked = false; render(); }); else loadFiles(it);
            col.addView(wait);
        }
        TextView btn = button(it.done ? "Markeer als niet af" : "Markeer als afgerond", !it.done);
        btn.setOnClickListener(v -> { MenuViews.tick(v); toggle(it); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(px(16), px(18), px(16), px(4));
        col.addView(btn, lp);
        return col;
    }
}

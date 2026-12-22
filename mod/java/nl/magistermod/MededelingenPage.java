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
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.drawerlayout.widget.DrawerLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Mededelingen (the school's announcements; the older message folder 4):
 *   GET /api/personen/{id}/berichten?mapId=4             the list (BerichtDto, PascalCase)
 *   GET /api/personen/{id}/berichten/{b}?berichtSoort=Mededeling   one, with Inhoud and Bijlagen
 * A list with unread ones marked; tap for the whole text and attachments. Kept for offline.
 */
final class MededelingenPage extends ExtraPage {
    private static final String TAG = "Rector", FILE = "mededelingen.json";

    private static final class M {
        int id;
        String subject = "", from = "", preview = "";
        long sent;
        boolean read, attachments;
    }

    private final List<M> items = new ArrayList<>();
    private long fetched;
    private boolean loading, failed;
    private M current;
    private JSONObject currentFull;
    private boolean fullLoading, fullFailed;

    private FrameLayout body;
    private ListView list;
    private ScrollView scroll;
    private View listWrap, skel;
    private Adapter adapter;

    MededelingenPage(Activity a, DrawerLayout d) { super(a, d); }

    @Override String label() { return MEDEDELINGEN; }
    @Override CharSequence title() { return current != null ? MEDEDELINGEN : MEDEDELINGEN; }
    @Override boolean navBack() { return current != null; }
    @Override void onOpen() { current = null; if (body != null) render(); }
    @Override boolean back() { if (current != null) { current = null; currentFull = null; render(); return true; } return false; }

    @Override void onShow() {
        if (items.isEmpty()) parse(Store.read(ctx, FILE));
        render();
        load();
    }

    @Override void onInsets(int bottom) {
        if (list != null) list.setPadding(0, 0, 0, bottom + px(16));
        if (scroll != null) scroll.setPadding(0, 0, 0, bottom + px(16));
    }

    private final java.util.Set<Integer> readNow = new java.util.HashSet<>();      // opened here; an answer from before doesn't know

    private void parse(JSONObject o) {
        fetched = o.optLong("t");
        JSONArray a = o.optJSONArray("items");
        if (a == null) return;
        items.clear();
        for (int i = 0; i < a.length(); i++) {
            JSONObject j = a.optJSONObject(i);
            if (j == null) continue;
            M m = new M();
            m.id = j.optInt("Id");
            m.subject = BerichtenPage.unescape(Opdrachten.str(j, "Onderwerp"));
            JSONObject af = j.optJSONObject("Afzender");
            m.from = af == null ? "" : BerichtenPage.unescape(af.optString("Naam", ""));
            m.preview = BerichtenPage.unescape(Opdrachten.str(j, "IngekortBericht")).replaceAll("\\s+", " ").trim();
            m.sent = Accounts.parseDate(Opdrachten.str(j, "VerstuurdOp"));
            m.read = j.optBoolean("IsGelezen", true) || readNow.contains(m.id);
            m.attachments = j.optBoolean("HeeftBijlagen");
            items.add(m);
        }
        items.sort((x, y) -> Long.compare(y.sent, x.sent));
    }

    private void load() {
        if (loading) return;
        loading = true;
        final Context app = ctx.getApplicationContext();
        ExtraPage.IO.execute(() -> {
            JSONObject res = null;
            try {
                Accounts.Session s = Accounts.require(app);
                JSONArray a = s.get("/personen/" + s.personId + "/berichten?mapId=4&top=100&skip=0").optJSONArray("Items");
                res = new JSONObject().put("t", System.currentTimeMillis()).put("items", a == null ? new JSONArray() : a);
                Store.write(app, FILE, res);
            } catch (Throwable t) { failed("mededelingen", t); }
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

    private void open(M m) {
        current = m;
        currentFull = null;
        fullLoading = true;
        fullFailed = false;
        render();
        levelIn(true);
        final Context app = ctx.getApplicationContext();
        final int id = m.id;
        ExtraPage.IO.execute(() -> {
            JSONObject full = null;
            try {
                Accounts.Session s = Accounts.require(app);
                full = s.get("/personen/" + s.personId + "/berichten/" + id + "?berichtSoort=Mededeling");
            } catch (Throwable t) { failed("mededeling", t); }
            final JSONObject ff = full;
            main.post(() -> {
                if (current == null || current.id != id) return;
                fullLoading = false;
                fullFailed = ff == null;
                currentFull = ff;
                if (ff != null) {
                    current.read = true;
                    readNow.add(id);
                    for (M x : items) if (x.id == id) x.read = true;      // (refreshed meanwhile: another object)
                }
                render();
            });
        });
    }

    @Override void build() {
        body = new FrameLayout(ctx);
        body.setBackgroundColor(cBg);
        list = new ListView(ctx);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setClipToPadding(false);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> { if (pos < items.size()) { MenuViews.tick(v); open(items.get(pos)); } });
        listWrap = refreshable(list, this::load);
        body.addView(listWrap, new FrameLayout.LayoutParams(-1, -1));
        scroll = new ScrollView(ctx);
        scroll.setClipToPadding(false);
        body.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        skel = skeleton(8);
        body.addView(skel, new FrameLayout.LayoutParams(-1, -1));
        cover.addView(body, new FrameLayout.LayoutParams(-1, -1));
        if (bottomInset >= 0) onInsets(bottomInset);
        render();
    }

    private void render() {
        if (body == null) return;
        boolean isList = current == null;
        listWrap.setVisibility(isList ? View.VISIBLE : View.GONE);
        scroll.setVisibility(isList ? View.GONE : View.VISIBLE);
        skel.setVisibility(isList && loading && items.isEmpty() && fetched == 0 ? View.VISIBLE : View.GONE);
        setOffline(failed && fetched > 0, fetched);
        if (isList) adapter.notifyDataSetChanged();
        else { scroll.removeAllViews(); scroll.addView(detail()); }
        refreshToolbar();
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return items.size() + 1; }
        @Override public Object getItem(int i) { return i < items.size() ? items.get(i) : null; }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return i < items.size() ? 0 : 1; }
        @Override public boolean isEnabled(int i) { return i < items.size(); }

        @Override public View getView(int i, View v, ViewGroup parent) {
            if (i >= items.size()) {
                TextView t = v instanceof TextView ? (TextView) v : text("", 14, sansSemi, cAccent);
                t.setGravity(Gravity.CENTER);
                t.setPadding(px(16), px(22), px(16), px(22));
                if (items.isEmpty()) {
                    t.setText(loading && fetched == 0 ? "" : failed && fetched == 0 ? problem : "Geen mededelingen");
                    t.setTextColor(cSub);
                    t.setOnClickListener(null);
                } else {
                    t.setText("Pagina van Magister openen");
                    t.setTextColor(cAccent);
                    t.setOnClickListener(x -> openAppPage());
                }
                return t;
            }
            Row r = v instanceof Row ? (Row) v : new Row(ctx);
            r.set(items.get(i));
            return r;
        }
    }

    private final class Row extends LinearLayout {
        final View dot;
        final TextView title, from, preview;

        Row(Context c) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(ripple());
            setPadding(px(10), px(10), px(16), px(10));
            dot = new View(c);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(cAccent);
            dot.setBackground(g);
            LayoutParams dl = new LayoutParams(px(8), px(8));
            dl.rightMargin = px(10);
            addView(dot, dl);
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(VERTICAL);
            LinearLayout top = new LinearLayout(c);
            from = text("", 13, sans, cSub);
            from.setSingleLine(true);
            from.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(from, new LayoutParams(0, -2, 1f));
            col.addView(top);
            title = text("", 15, sansSemi, cText);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setPadding(0, px(2), 0, 0);
            col.addView(title);
            preview = text("", 13, sans, cSub);
            preview.setMaxLines(2);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            preview.setPadding(0, px(3), 0, 0);
            col.addView(preview);
            addView(col, new LayoutParams(0, -2, 1f));
        }

        void set(M m) {
            dot.setVisibility(m.read ? View.INVISIBLE : View.VISIBLE);
            from.setText((m.from.isEmpty() ? "" : m.from + " · ") + fmtDate(m.sent, false) + (m.attachments ? " · bijlage" : ""));
            title.setText(m.subject);
            title.setTypeface(m.read ? sans : sansSemi);
            preview.setText(m.preview);
            preview.setVisibility(m.preview.isEmpty() ? GONE : VISIBLE);
        }
    }

    private View detail() {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, px(8), 0, px(16));
        M m = current;
        TextView t = text(m.subject, 20, sansSemi, cText);
        t.setPadding(px(16), px(8), px(16), px(4));
        t.setLineSpacing(0, 1.15f);
        col.addView(t);
        TextView w = text((m.from.isEmpty() ? "" : m.from + " · ") + fmtDate(m.sent, true), 14, sans, cSub);
        w.setPadding(px(16), 0, px(16), px(10));
        col.addView(w);
        if (currentFull == null) {
            if (fullLoading) col.addView(skeleton(3), new LinearLayout.LayoutParams(-1, -2));
            else {
                TextView n = text(fullFailed ? problem + ": de mededeling kon niet worden geladen" : m.preview, 14, sans, cSub);
                n.setPadding(px(16), px(6), px(16), px(6));
                col.addView(n);
            }
            return col;
        }
        TextView d = html(Opdrachten.str(currentFull, "Inhoud"), 15, cText);
        d.setPadding(px(16), px(4), px(16), px(8));
        col.addView(d);
        JSONArray b = currentFull.optJSONArray("Bijlagen");
        if (b != null && b.length() > 0) {
            col.addView(sectionTitle("Bijlagen"));
            col.addView(attachments(b));
        }
        return col;
    }
}

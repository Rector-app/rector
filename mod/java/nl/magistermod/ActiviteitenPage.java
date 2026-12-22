package nl.magistermod;

import android.app.Activity;
import android.app.AlertDialog;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Activiteiten: activities to sign up for, as on the website (see Activiteiten for the API).
 *  - list:   Inschrijven (sign-up open now) · Binnenkort · Afgelopen
 *  - detail: sign-up period, how many parts you chose (min/max), the description, and each
 *            part with its places, description, files and a sign up / sign out button
 * Signing up or out asks first.
 */
final class ActiviteitenPage extends ExtraPage {
    private static final String TAG = "Rector";

    private List<Activiteiten.A> items;
    private long fetched;
    private boolean loading, failed;
    private Activiteiten.A current;
    private List<Activiteiten.D> parts;
    private boolean partsLoading, partsFailed, busy;

    private FrameLayout body;
    private ListView list;
    private ScrollView scroll;
    private View listWrap, scrollWrap, skel;
    private final List<Object> rows = new ArrayList<>();
    private Adapter adapter;

    ActiviteitenPage(Activity a, DrawerLayout d) { super(a, d); }

    @Override String label() { return ACTIVITEITEN; }
    @Override CharSequence title() { return current != null && !current.titel.trim().isEmpty() ? current.titel.trim() : ACTIVITEITEN; }
    @Override boolean navBack() { return current != null; }

    @Override void onOpen() {
        if (busy) return;
        current = null;
        parts = null;
        if (body != null) render();
    }

    @Override boolean back() {
        if (busy) return true;
        if (current != null) { current = null; parts = null; render(); return true; }
        return false;
    }

    @Override void onShow() {
        if (items == null) { items = Activiteiten.cached(ctx); fetched = Activiteiten.fetchedAt(ctx); }
        render();
        load(FRESH_ENOUGH);
    }

    @Override void onInsets(int bottom) {
        if (list != null) list.setPadding(0, 0, 0, bottom + px(16));
        if (scroll != null) scroll.setPadding(0, 0, 0, bottom + px(16));
    }

    // ---------------------------------------------------------------- data

    private void load() { load(0); }

    private void load(long age) {
        if (loading) return;
        loading = true;
        final Context app = ctx.getApplicationContext();
        ExtraPage.IO.execute(() -> {
            List<Activiteiten.A> l = null;
            try { l = Activiteiten.fetch(app, age); } catch (Throwable t) { failed("activiteiten", t); }
            final List<Activiteiten.A> fl = l;
            main.post(() -> {
                loading = false;
                failed = fl == null;
                if (fl != null) { items = fl; fetched = Activiteiten.fetchedAt(ctx); }
                if (current == null) render();
                refreshDone(fl != null);
            });
        });
    }

    private void loadParts(Activiteiten.A a) {
        partsLoading = true;
        partsFailed = false;
        final Context app = ctx.getApplicationContext();
        final int id = a.id;
        ExtraPage.IO.execute(() -> {
            Activiteiten.A fresh = null;
            List<Activiteiten.D> l = null;
            try {
                fresh = Activiteiten.one(app, id);
                l = Activiteiten.onderdelen(app, fresh);
            } catch (Throwable t) { failed("activiteit", t); }
            final Activiteiten.A fa = fresh;
            final List<Activiteiten.D> fl = l;
            main.post(() -> {
                if (current == null || current.id != id) return;
                partsLoading = false;
                partsFailed = fl == null;
                if (fa != null) current = fa;
                if (fl != null) parts = fl;
                render();
                refreshDone(fl != null);
            });
        });
    }

    // ---------------------------------------------------------------- views

    @Override void build() {
        body = new FrameLayout(ctx);
        body.setBackgroundColor(cBg);
        list = new ListView(ctx);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setClipToPadding(false);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            Object o = pos < rows.size() ? rows.get(pos) : null;
            if (o instanceof Activiteiten.A) { MenuViews.tick(v); openDetail((Activiteiten.A) o); }
        });
        listWrap = refreshable(list, this::load);
        body.addView(listWrap, new FrameLayout.LayoutParams(-1, -1));
        scroll = new ScrollView(ctx);
        scroll.setClipToPadding(false);
        scrollWrap = refreshable(scroll, () -> { if (current != null) loadParts(current); else refreshDone(false); });
        body.addView(scrollWrap, new FrameLayout.LayoutParams(-1, -1));
        skel = skeleton(6);
        body.addView(skel, new FrameLayout.LayoutParams(-1, -1));
        cover.addView(body, new FrameLayout.LayoutParams(-1, -1));
        if (bottomInset >= 0) onInsets(bottomInset);
        render();
    }

    private int drawnId;

    private void render() {
        if (body == null) return;
        boolean isList = current == null;
        listWrap.setVisibility(isList ? View.VISIBLE : View.GONE);
        scrollWrap.setVisibility(isList ? View.GONE : View.VISIBLE);
        skel.setVisibility(isList && loading && items == null ? View.VISIBLE : View.GONE);
        setOffline(failed && items != null && fetched > 0, fetched);
        if (isList) renderList();
        else {
            int y = drawnId == current.id ? scroll.getScrollY() : 0;      // another activity: from the top
            drawnId = current.id;
            scroll.removeAllViews();
            scroll.addView(detailView());
            scroll.post(() -> scroll.scrollTo(0, y));
        }
        refreshToolbar();
    }

    private static final class Section { final String text; Section(String t) { text = t; } }

    private void renderList() {
        rows.clear();
        long now = System.currentTimeMillis();
        List<Activiteiten.A> open = new ArrayList<>(), soon = new ArrayList<>(), past = new ArrayList<>();
        for (Activiteiten.A a : items == null ? new ArrayList<Activiteiten.A>() : items) {
            if (a.inPeriod()) open.add(a);
            else if (a.start > now) soon.add(a);
            else past.add(a);
        }
        open.sort((a, b) -> Long.compare(a.einde == 0 ? Long.MAX_VALUE : a.einde, b.einde == 0 ? Long.MAX_VALUE : b.einde));
        soon.sort((a, b) -> Long.compare(a.start, b.start));
        past.sort((a, b) -> Long.compare(b.einde, a.einde));
        add("Inschrijven", open);
        add("Binnenkort", soon);
        add("Afgelopen", past);
        if (rows.isEmpty() && !(loading && items == null)) {
            rows.add(new Section(failed && items == null ? problem : "Geen activiteiten"));
            rows.add(new Section("\u0000Hier komen activiteiten te staan waarvoor je je kunt inschrijven, zoals sportdagen of excursies."));
        }
        adapter.notifyDataSetChanged();
    }

    private void add(String s, List<Activiteiten.A> l) {
        if (l.isEmpty()) return;
        rows.add(new Section(s));
        rows.addAll(l);
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 3; }
        @Override public int getItemViewType(int i) {
            Object o = rows.get(i);
            return o instanceof Section ? (((Section) o).text.startsWith("\u0000") ? 2 : 0) : 1;
        }
        @Override public boolean isEnabled(int i) { return !(rows.get(i) instanceof Section); }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Object o = rows.get(i);
            if (o instanceof Section) {
                String s = ((Section) o).text;
                if (s.startsWith("\u0000")) {
                    TextView t = v instanceof TextView ? (TextView) v : text("", 14, sans, cSub);
                    t.setText(s.substring(1));
                    t.setPadding(px(16), px(4), px(16), px(8));
                    t.setLineSpacing(0, 1.2f);
                    return t;
                }
                TextView t = v instanceof TextView ? (TextView) v : sectionTitle("");
                t.setText(s.toUpperCase(Locale.ROOT));
                return t;
            }
            Row r = v instanceof Row ? (Row) v : new Row(ctx);
            r.set((Activiteiten.A) o);
            return r;
        }
    }

    private final class Row extends LinearLayout {
        final TextView title, sub;
        final LinearLayout right;

        Row(Context c) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(ripple());
            setPadding(px(16), px(11), px(16), px(11));
            LinearLayout left = new LinearLayout(c);
            left.setOrientation(VERTICAL);
            title = text("", 15, sansSemi, cText);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            sub = text("", 13, sans, cSub);
            sub.setPadding(0, px(3), 0, 0);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            left.addView(title);
            left.addView(sub);
            addView(left, new LayoutParams(0, -2, 1f));
            right = new LinearLayout(c);
            right.setPadding(px(10), 0, 0, 0);
            addView(right);
        }

        void set(Activiteiten.A a) {
            title.setText(a.titel);
            long now = System.currentTimeMillis();
            sub.setText(a.inPeriod() ? (a.einde > 0 ? "inschrijven tot " + fmtDate(a.einde, true) : "inschrijven open")
                : a.start > now ? "inschrijven vanaf " + fmtDate(a.start, true) : a.einde > 0 ? "inschrijving gesloten " + fmtDate(a.einde, false) : "");
            right.removeAllViews();
            View p = state(a);
            if (p != null) right.addView(p);
        }
    }

    private View state(Activiteiten.A a) {
        if (a.aantal > 0) return pill(a.aantal == 1 ? "Ingeschreven" : a.aantal + " gekozen", green());
        if (a.needsChoice()) return pill("Kiezen", orange());
        return null;
    }

    // ---------------------------------------------------------------- detail

    private void openDetail(Activiteiten.A a) {
        Activiteiten.markViewed(ctx, a.id);              // its count on the menu goes away
        current = a;
        parts = null;
        render();
        levelIn(true);
        loadParts(a);
    }

    private View detailView() {
        Activiteiten.A a = current;
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, px(8), 0, px(16));
        TextView t = text(a.titel, 20, sansSemi, cText);
        t.setPadding(px(16), px(8), px(16), px(8));
        t.setLineSpacing(0, 1.15f);
        col.addView(t);

        col.addView(infoLine("\uf073", a.start > 0 || a.einde > 0
            ? "Inschrijven " + (a.start > 0 ? "van " + fmtDate(a.start, true) + " " : "") + (a.einde > 0 ? "tot " + fmtDate(a.einde, true) : "")
            : "Geen inschrijfperiode", a.inPeriod() ? cText : cSub));
        String count = "Gekozen: " + a.aantal + (a.min > 0 || a.max > 0
            ? " (min " + a.min + (a.max > 0 ? ", max " + a.max : "") + ")" : "");
        col.addView(infoLine("\uf00c", count, a.valid() ? green() : a.needsChoice() ? orange() : cText));
        if (a.max > 0 && a.aantal >= a.max && a.inPeriod()) {
            TextView n = note("Je hebt het maximale aantal onderdelen gekozen. Wil je iets anders kiezen, schrijf je dan eerst uit (als dat mag).");
            col.addView(n);
        }
        if (!emptyHtml(a.details)) {
            col.addView(sectionTitle("Informatie"));
            TextView d = html(a.details, 15, cText);
            d.setPadding(px(16), 0, px(16), px(4));
            col.addView(d);
        }
        col.addView(sectionTitle("Onderdelen"));
        if (parts == null) {
            if (partsLoading) col.addView(skeleton(3), new LinearLayout.LayoutParams(-1, -2));
            else col.addView(note(partsFailed ? problem + ": de onderdelen konden niet worden geladen" : ""));
            return col;
        }
        if (parts.isEmpty()) col.addView(note("Deze activiteit heeft geen onderdelen."));
        for (Activiteiten.D d : parts) col.addView(partCard(a, d), cardLp());
        return col;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(px(12), 0, px(12), px(10));
        return lp;
    }

    private View infoLine(String icon, String s, int color) {
        LinearLayout r = new LinearLayout(ctx);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(16), px(4), px(16), px(4));
        TextView i = text(icon, 14, faRegular, color);
        i.setGravity(Gravity.CENTER);
        r.addView(i, new LinearLayout.LayoutParams(px(22), -2));
        TextView tx = text(s, 14, sans, color);
        tx.setPadding(px(8), 0, 0, 0);
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        return r;
    }

    private View partCard(Activiteiten.A a, Activiteiten.D d) {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(cCard);
        g.setCornerRadius(px(14));
        if (d.ingeschreven) g.setStroke(px(1.5f), MenuViews.withAlpha(green(), 0.7f));
        c.setBackground(g);
        c.setPadding(0, px(12), 0, px(12));

        LinearLayout head = new LinearLayout(ctx);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(px(14), 0, px(14), 0);
        TextView t = text(d.titel, 16, sansSemi, cText);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        if (d.ingeschreven) head.addView(pill(d.verplicht ? "Verplicht ingeschreven" : "Ingeschreven", green()));
        c.addView(head);

        String places = d.max > 0 ? d.vrij + (d.vrij == 1 ? " plaats" : " plaatsen") + " vrij van " + d.max : "Geen maximum aantal plaatsen";
        TextView pl = text(places, 13, sans, d.max > 0 && d.vrij == 0 && !d.ingeschreven ? red() : cSub);
        pl.setPadding(px(14), px(4), px(14), 0);
        if (d.opInTeSchrijven) c.addView(pl);
        if (!emptyHtml(d.details)) {
            TextView det = html(d.details, 14, cText);
            det.setPadding(px(14), px(8), px(14), 0);
            c.addView(det);
        }
        if (d.bijlagen.length() > 0) {
            View pad = new View(ctx);
            c.addView(pad, new LinearLayout.LayoutParams(1, px(4)));
            c.addView(attachments(d.bijlagen));
        }
        if (d.opInTeSchrijven && !(d.ingeschreven && d.verplicht)) {
            boolean can = Activiteiten.canChange(a, d) && !busy;
            TextView b = button(d.ingeschreven ? "Schrijf mij uit" : "Schrijf mij in", !d.ingeschreven);
            setEnabledLook(b, can);
            b.setOnClickListener(v -> confirm(a, d));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(px(14), px(12), px(14), 0);
            c.addView(b, lp);
            if (!Activiteiten.canChange(a, d)) {
                String why = !a.inPeriod() && !(d.start > 0 && d.einde > 0 && System.currentTimeMillis() > d.start && System.currentTimeMillis() < d.einde)
                    ? (d.ingeschreven ? "Uitschrijven kan nu niet: de inschrijfperiode is " : "Inschrijven kan nu niet: de inschrijfperiode is ")
                        + (a.start > System.currentTimeMillis() ? "nog niet begonnen." : "voorbij.")
                    : d.ingeschreven ? "Uitschrijven is niet mogelijk."
                    : a.max > 0 && a.aantal >= a.max ? "Je hebt al het maximale aantal onderdelen gekozen."
                    : d.max > 0 && d.vrij <= 0 ? "Dit onderdeel is vol." : "Inschrijven is niet mogelijk.";
                TextView w = text(why, 12, sans, cSub);
                w.setPadding(px(14), px(6), px(14), 0);
                c.addView(w);
            }
        }
        return c;
    }

    private TextView note(String s) {
        TextView t = text(s, 14, sans, cSub);
        t.setPadding(px(16), px(6), px(16), px(10));
        t.setLineSpacing(0, 1.2f);
        return t;
    }

    private void confirm(Activiteiten.A a, Activiteiten.D d) {
        if (busy || !Activiteiten.canChange(a, d)) return;
        boolean on = !d.ingeschreven;
        new AlertDialog.Builder(act)
            .setTitle(on ? "Inschrijven?" : "Uitschrijven?")
            .setMessage((on ? "Je schrijft je in voor " : "Je schrijft je uit voor ") + "\"" + d.titel + "\" (" + a.titel + ").")
            .setNegativeButton("Annuleren", null)
            .setPositiveButton(on ? "Inschrijven" : "Uitschrijven", (dlg, w) -> change(a, d, on))
            .show();
    }

    private void change(Activiteiten.A a, Activiteiten.D d, boolean on) {
        busy = true;
        render();
        final Context app = ctx.getApplicationContext();
        ExtraPage.IO.execute(() -> {
            String err = null;
            try { Activiteiten.inschrijven(app, a, d, on); }
            catch (Accounts.HttpError e) { err = e.reason != null ? e.reason : "de server weigerde het (" + e.code + ")"; }
            catch (Throwable t) { err = Accounts.problem(t); }
            final String fe = err;
            main.post(() -> {
                busy = false;
                if (fe != null) {
                    new AlertDialog.Builder(act).setTitle(on ? "Inschrijven lukte niet" : "Uitschrijven lukte niet")
                        .setMessage(fe).setPositiveButton("OK", null).show();
                } else {
                    toast(on ? "Ingeschreven" : "Uitgeschreven");
                }
                if (current != null && current.id == a.id) { render(); loadParts(current); }
                load();
            });
        });
    }
}

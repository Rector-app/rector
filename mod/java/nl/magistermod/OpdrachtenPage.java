package nl.magistermod;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.drawerlayout.widget.DrawerLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Opdrachten: the website's assignments in the app (see Opdrachten for the API).
 *  - list:    Open (late, this week, later; closed ones last) · Ingeleverd · Beoordeeld
 *  - detail:  deadline, description, the teacher's files, and every version you handed in
 *             with the teacher's feedback and grade
 *  - hand in: a comment and files (Android's file picker); asks before sending
 */
final class OpdrachtenPage extends ExtraPage {
    private static final String TAG = "Rector";
    private static final int LIST = 0, DETAIL = 1, FORM = 2;
    private static final int T_OPEN = 0, T_IN = 1, T_GRADED = 2;
    private static int tab = T_OPEN;

    private int level = LIST;
    private Opdrachten.Data data;
    private boolean loading, failed;
    private Opdrachten.O current;            // the opdracht of the detail page
    private Opdrachten.Detail detail;
    private boolean detailLoading, detailFailed;

    // hand-in form (kept while you go back and forth between detail and form)
    private String comment = "";
    private JSONArray keep;                  // files already on the version that stay
    private final List<Opdrachten.Upload> picked = new ArrayList<>();
    private boolean sending;
    private String sendStatus;
    private TextView statusLine;
    /** Something is being handed in or written here (Sidebar.writing). */
    static boolean writing;

    private FrameLayout body;
    private ListView list;
    private ScrollView scroll;
    private View listWrap, scrollWrap, skel;
    private final List<Object> rows = new ArrayList<>();
    private Adapter adapter;
    private LinearLayout tabs;
    private TextView[] tabViews;
    private ActivityResultLauncher<String[]> picker;

    OpdrachtenPage(Activity a, DrawerLayout d) { super(a, d); }

    @Override String label() { return OPDRACHTEN; }

    @Override CharSequence title() {
        if (level == FORM) return detail != null && detail.isNewVersion() ? "Opnieuw inleveren" : "Inleveren";
        if (level == DETAIL && current != null) return current.titel.trim().isEmpty() ? OPDRACHTEN : current.titel.trim();
        return OPDRACHTEN;
    }

    @Override boolean navBack() { return level != LIST; }

    @Override void onOpen() {
        if (sending) return;
        level = LIST;
        current = null;
        detail = null;
        if (body != null) render();
    }

    @Override boolean back() {
        if (sending) return true;
        if (level == FORM) { saveComment(); level = DETAIL; render(); return true; }
        if (level == DETAIL) { level = LIST; current = null; detail = null; render(); return true; }
        return false;
    }

    @Override void onShow() {
        if (data == null) data = Opdrachten.cached(ctx);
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
            Opdrachten.Data d = null;
            try { d = Opdrachten.fetch(app, age); } catch (Throwable t) { failed("opdrachten", t); }
            final Opdrachten.Data fd = d;
            main.post(() -> {
                loading = false;
                failed = fd == null;
                if (fd != null) data = fd;
                if (level == LIST) render(); else setOffline(failed && data != null, data == null ? 0 : data.fetched);
                refreshDone(fd != null);
            });
        });
    }

    private void loadDetail(int id) {
        detailLoading = true;
        detailFailed = false;
        final Context app = ctx.getApplicationContext();
        ExtraPage.IO.execute(() -> {
            Opdrachten.Detail d = null;
            try { d = Opdrachten.detail(app, id); } catch (Throwable t) { failed("opdracht", t); }
            final Opdrachten.Detail fd = d;
            main.post(() -> {
                if (current == null || current.id != id) return;
                detailLoading = false;
                detailFailed = fd == null;
                if (fd != null) { detail = fd; current = fd.o; }
                if (level == DETAIL) { int y = scroll.getScrollY(); render(); scroll.post(() -> scroll.scrollTo(0, y)); }
                refreshDone(fd != null);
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
        String[] names = { "Open", "Ingeleverd", "Beoordeeld" };
        tabViews = new TextView[names.length];
        for (int i = 0; i < names.length; i++) {
            final int t = i;
            TextView c = chip(names[i]);
            c.setSingleLine(true);
            c.setOnClickListener(v -> { if (tab != t) { tab = t; MenuViews.tick(v); render(); } });
            c.setMinHeight(px(38));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i < names.length - 1) lp.rightMargin = px(8);
            tabs.addView(c, lp);
            tabViews[i] = c;
        }
        col.addView(tabs);
        View line = new View(ctx);
        line.setBackgroundColor(cLine);
        line.setTag("tabline");
        col.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, px(0.7f))));
        body = new FrameLayout(ctx);
        col.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));
        cover.addView(col, new FrameLayout.LayoutParams(-1, -1));

        list = new ListView(ctx);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setClipToPadding(false);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            Object o = pos < rows.size() ? rows.get(pos) : null;
            if (o instanceof Opdrachten.O) { MenuViews.tick(v); openDetail((Opdrachten.O) o); }
        });
        listWrap = refreshable(list, this::load);
        body.addView(listWrap, new FrameLayout.LayoutParams(-1, -1));
        scroll = new ScrollView(ctx);
        scroll.setClipToPadding(false);
        scroll.setFillViewport(true);
        scrollWrap = refreshable(scroll, () -> { if (current != null && level == DETAIL) loadDetail(current.id); else refreshDone(false); });
        body.addView(scrollWrap, new FrameLayout.LayoutParams(-1, -1));
        skel = skeleton(8);
        body.addView(skel, new FrameLayout.LayoutParams(-1, -1));
        if (bottomInset >= 0) onInsets(bottomInset);
        render();
    }

    private int drawnLevel = -1;

    private void render() {
        if (body == null) return;
        boolean isList = level == LIST;
        tabs.setVisibility(isList ? View.VISIBLE : View.GONE);
        View tl = ((ViewGroup) tabs.getParent()).findViewWithTag("tabline");
        if (tl != null) tl.setVisibility(isList ? View.VISIBLE : View.GONE);
        listWrap.setVisibility(isList ? View.VISIBLE : View.GONE);
        scrollWrap.setVisibility(isList ? View.GONE : View.VISIBLE);
        scrollWrap.setEnabled(level == DETAIL);
        skel.setVisibility(isList && loading && data == null ? View.VISIBLE : View.GONE);
        setOffline(failed && data != null && data.fetched > 0, data == null ? 0 : data.fetched);
        if (isList) renderList();
        else {
            int y = level == drawnLevel ? scroll.getScrollY() : 0;     // the same screen again: stay where you were
            scroll.removeAllViews();
            scroll.addView(level == DETAIL ? detailView() : formView());
            scroll.scrollTo(0, y);
            if (y > 0) scroll.post(() -> scroll.scrollTo(0, y));
        }
        drawnLevel = level;
        writing = level == FORM;
        refreshToolbar();
    }

    // ---------------------------------------------------------------- list

    private static final class Section { final String text; Section(String t) { text = t; } }

    private void renderList() {
        rows.clear();
        int[] counts = new int[3];
        List<Opdrachten.O> items = data == null ? new ArrayList<>() : data.items;
        List<Opdrachten.O> late = new ArrayList<>(), week = new ArrayList<>(), later = new ArrayList<>(), closed = new ArrayList<>(),
            handed = new ArrayList<>(), graded = new ArrayList<>();
        LocalDate today = LocalDate.now();
        for (Opdrachten.O o : items) {
            if (o.isGraded() && !o.isAgain()) { graded.add(o); counts[T_GRADED]++; }
            else if (o.isOpen()) {
                counts[T_OPEN]++;
                if (o.isLate()) late.add(o);
                else if (o.voor > 0 && ChronoUnit.DAYS.between(today, java.time.Instant.ofEpochMilli(o.voor).atZone(ZoneId.systemDefault()).toLocalDate()) < 7) week.add(o);
                else later.add(o);
            } else if (o.ingeleverd > 0 || o.status == Opdrachten.INGELEVERD || o.status == Opdrachten.WACHT_OP_PLAGIAAT) { handed.add(o); counts[T_IN]++; }
            else closed.add(o);
        }
        String[] names = { "Open", "Ingeleverd", "Beoordeeld" };
        for (int i = 0; i < tabViews.length; i++) {
            tabViews[i].setText(counts[i] > 0 ? names[i] + " " + counts[i] : names[i]);
            setChip(tabViews[i], i == tab);
        }
        java.util.Comparator<Opdrachten.O> byDeadline = (a, b) -> Long.compare(a.voor == 0 ? Long.MAX_VALUE : a.voor, b.voor == 0 ? Long.MAX_VALUE : b.voor);
        if (tab == T_OPEN) {
            late.sort(byDeadline); week.sort(byDeadline); later.sort(byDeadline);
            closed.sort((a, b) -> Long.compare(b.voor, a.voor));
            add("Te laat", late); add("Komende week", week); add("Later", later); add("Gesloten", closed);
        } else if (tab == T_IN) {
            handed.sort((a, b) -> Long.compare(b.ingeleverd, a.ingeleverd));
            rows.addAll(handed);
        } else {
            graded.sort((a, b) -> Long.compare(Math.max(b.beoordeeld, b.ingeleverd), Math.max(a.beoordeeld, a.ingeleverd)));
            rows.addAll(graded);
        }
        if (rows.isEmpty() && !(loading && data == null)) {
            rows.add(new Section(failed && data == null ? problem
                : tab == T_OPEN ? "Geen openstaande opdrachten" : tab == T_IN ? "Nog niets ingeleverd" : "Nog niets beoordeeld"));
        }
        adapter.notifyDataSetChanged();
    }

    private void add(String section, List<Opdrachten.O> l) {
        if (l.isEmpty()) return;
        rows.add(new Section(section));
        rows.addAll(l);
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return rows.get(i) instanceof Section ? 0 : 1; }
        @Override public boolean isEnabled(int i) { return !(rows.get(i) instanceof Section); }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Object o = rows.get(i);
            if (o instanceof Section) {
                TextView t = v instanceof TextView ? (TextView) v : sectionTitle("");
                t.setText(((Section) o).text.toUpperCase(Locale.ROOT));
                return t;
            }
            Row r = v instanceof Row ? (Row) v : new Row(ctx);
            r.set((Opdrachten.O) o);
            return r;
        }
    }

    /** An opdracht: title, subject and deadline; its state on the right. */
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

        void set(Opdrachten.O o) {
            title.setText(o.titel);
            String vak = o.vak.isEmpty() ? "" : StudiewijzerNames.subjectName(o.vak);
            String when;
            if (o.isGraded() || (!o.isOpen() && o.ingeleverd > 0)) when = o.ingeleverd > 0 ? "ingeleverd " + fmtDate(o.ingeleverd, false) : "";
            else when = o.voor > 0 ? "voor " + fmtDate(o.voor, true) : "";
            sub.setText(vak.isEmpty() ? when : when.isEmpty() ? vak : vak + " · " + when);
            right.removeAllViews();
            View p = state(o);
            if (p != null) right.addView(p);
        }
    }

    /** Grade, or a label for where it stands. */
    private View state(Opdrachten.O o) {
        if (o.isAgain() && !o.isLate()) return pill("Opnieuw", orange());
        if (o.isGraded() && !o.beoordeling.isEmpty()) {
            TextView v = text(o.beoordeling.replace('.', ','), 20, sansSemi, cText);
            Integer c = GradeColors.colorFor(o.beoordeling, dark);
            if (c != null) v.setTextColor(c);
            v.setFontFeatureSettings("tnum");
            return v;
        }
        if (o.isGraded()) return pill("Beoordeeld", green());
        if (o.isLate()) return pill(o.mag ? "Te laat" : "Gesloten", o.mag ? red() : cSub);
        if (o.isOpen() && o.status == Opdrachten.OPNIEUW_INLEVEREN || o.isOpen() && o.opnieuw && o.ingeleverd > 0) return pill("Opnieuw", orange());
        if (!o.isOpen() && o.ingeleverd > 0) return pill("Ingeleverd", green());
        if (!o.isOpen()) return pill("Gesloten", cSub);
        return null;
    }

    // ---------------------------------------------------------------- detail

    private void openDetail(Opdrachten.O o) {
        current = o;
        detail = null;
        level = DETAIL;
        comment = "";
        keep = null;
        picked.clear();
        render();
        levelIn(true);
        loadDetail(o.id);
    }

    private View detailView() {
        Opdrachten.O o = detail != null ? detail.o : current;
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, px(8), 0, px(16));
        if (o == null) return col;

        TextView t = text(o.titel, 20, sansSemi, cText);
        t.setPadding(px(16), px(8), px(16), px(4));
        t.setLineSpacing(0, 1.15f);
        col.addView(t);
        String vak = o.vak.isEmpty() ? "" : StudiewijzerNames.subjectName(o.vak);
        String who = detail != null ? detail.docenten : "";
        TextView sub = text(vak + (who.isEmpty() ? "" : (vak.isEmpty() ? "" : " · ") + who), 14, sans, cSub);
        sub.setPadding(px(16), 0, px(16), px(10));
        if (sub.length() > 0) col.addView(sub);

        // deadline and state
        LinearLayout info = new LinearLayout(ctx);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setPadding(px(16), px(4), px(16), px(8));
        TextView clock = text("\uf017", 15, faRegular, o.isLate() ? red() : cSub);
        info.addView(clock);
        TextView dl = text(o.voor > 0 ? "Inleveren voor " + fmtDate(o.voor, true) : "Geen deadline", 14, sans, o.isLate() ? red() : cText);
        dl.setPadding(px(10), 0, px(10), 0);
        info.addView(dl, new LinearLayout.LayoutParams(0, -2, 1f));
        View st = state(o);
        if (st != null) info.addView(st);
        col.addView(info);

        if (detailLoading && detail == null) col.addView(skeleton(3), new LinearLayout.LayoutParams(-1, -2));
        if (detailFailed && detail == null) col.addView(note(problem + ": de opdracht kon niet worden geladen"));

        if (!emptyHtml(o.omschrijving)) {
            col.addView(sectionTitle("Opdracht"));
            TextView d = html(o.omschrijving, 15, cText);
            d.setPadding(px(16), 0, px(16), px(4));
            col.addView(d);
        }
        if (detail != null && detail.bijlagen.length() > 0) {
            col.addView(sectionTitle("Bijlagen"));
            col.addView(attachments(detail.bijlagen));
        }
        if (detail != null) {
            if (detail.canHandIn()) {
                TextView b = button(detail.isNewVersion() ? "Opnieuw inleveren" : (detail.latest() != null && hasWork(detail.latest()) ? "Inlevering aanpassen" : "Inleveren"), true);
                b.setOnClickListener(v -> { MenuViews.tick(v); openForm(); });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.setMargins(px(16), px(18), px(16), px(4));
                col.addView(b, lp);
            } else if (o.isOpen() && !o.mag) {
                col.addView(note(o.afgesloten || o.isLate() ? "Inleveren is niet meer mogelijk." : "Deze opdracht kan niet via Magister worden ingeleverd."));
            }
            for (Opdrachten.Versie v : detail.versies) addVersion(col, v);
        }
        return col;
    }

    private static boolean hasWork(Opdrachten.Versie v) { return !v.leerlingOpmerking.isEmpty() || v.leerlingBijlagen.length() > 0; }

    private void addVersion(LinearLayout col, Opdrachten.Versie v) {
        boolean handed = v.ingeleverd > 0;
        boolean feedback = !v.docentOpmerking.isEmpty() || v.feedbackBijlagen.length() > 0 || !v.beoordeling.isEmpty();
        if (!handed && !hasWork(v) && !feedback) return;
        String head = detail.versies.size() > 1 ? "Versie " + v.nummer : handed ? "Ingeleverd" : "Nog niet ingeleverd";
        col.addView(sectionTitle(head));
        LinearLayout card = card();
        TextView when = text(handed ? "Ingeleverd " + fmtDate(v.ingeleverd, true) + (v.teLaat ? " · te laat" : "") : "Nog niet ingeleverd",
            13, sansSemi, handed ? (v.teLaat ? orange() : green()) : cSub);
        when.setPadding(px(14), px(12), px(14), px(4));
        card.addView(when);
        if (!v.leerlingOpmerking.isEmpty()) {
            TextView c = html(v.leerlingOpmerking, 14, cText);
            c.setPadding(px(14), px(4), px(14), px(4));
            card.addView(c);
        }
        if (v.leerlingBijlagen.length() > 0) card.addView(attachments(v.leerlingBijlagen));
        if (feedback) {
            View sep = new View(ctx);
            sep.setBackgroundColor(cLine);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, Math.max(1, px(0.7f)));
            sl.setMargins(px(14), px(8), px(14), px(4));
            card.addView(sep, sl);
            LinearLayout fh = new LinearLayout(ctx);
            fh.setGravity(Gravity.CENTER_VERTICAL);
            fh.setPadding(px(14), px(6), px(14), px(2));
            TextView ft = text("Feedback" + (v.beoordeeld > 0 ? " · " + fmtDate(v.beoordeeld, false) : ""), 13, sansSemi, cSub);
            fh.addView(ft, new LinearLayout.LayoutParams(0, -2, 1f));
            if (!v.beoordeling.isEmpty()) {
                TextView g = text(v.beoordeling.replace('.', ','), 20, sansSemi, cText);
                Integer gc = GradeColors.colorFor(v.beoordeling, dark);
                if (gc != null) g.setTextColor(gc);
                fh.addView(g);
            }
            card.addView(fh);
            if (!v.docentOpmerking.isEmpty()) {
                TextView c = html(v.docentOpmerking, 14, cText);
                c.setPadding(px(14), px(4), px(14), px(4));
                card.addView(c);
            }
            if (v.feedbackBijlagen.length() > 0) card.addView(attachments(v.feedbackBijlagen));
        }
        View pad = new View(ctx);
        card.addView(pad, new LinearLayout.LayoutParams(1, px(8)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(px(12), 0, px(12), 0);
        col.addView(card, lp);
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(cCard);
        g.setCornerRadius(px(14));
        c.setBackground(g);
        return c;
    }

    private TextView note(String s) {
        TextView t = text(s, 14, sans, cSub);
        t.setPadding(px(16), px(10), px(16), px(10));
        t.setLineSpacing(0, 1.2f);
        return t;
    }

    // ---------------------------------------------------------------- hand in

    private void openForm() {
        if (detail == null) return;
        Opdrachten.Versie v = detail.latest();
        if (keep == null) {
            // a version that isn't handed in yet keeps what's on it; a new version starts empty
            keep = new JSONArray();
            if (v != null && !detail.isNewVersion()) {
                for (int i = 0; i < v.leerlingBijlagen.length(); i++) keep.put(v.leerlingBijlagen.opt(i));
                if (comment.isEmpty()) comment = android.text.Html.fromHtml(v.leerlingOpmerking, android.text.Html.FROM_HTML_MODE_COMPACT).toString().trim();
            }
        }
        if (comment.isEmpty()) comment = draftOf(detail.o.id);
        level = FORM;
        render();
        levelIn(true);
    }

    private EditText commentBox;
    private final Runnable saveDraft = () -> { if (detail != null) draft(detail.o.id, comment); };

    private void saveComment() {
        if (commentBox != null) comment = commentBox.getText().toString();
        if (detail != null) draft(detail.o.id, comment);
    }

    /** Your comment is kept as a draft per opdracht (files/mmplus/drafts.json) until it's handed in. */
    private void draft(int id, String text) {
        try {
            org.json.JSONObject d = Store.read(ctx, "drafts.json");
            if (text == null || text.trim().isEmpty()) d.remove(String.valueOf(id));
            else d.put(String.valueOf(id), new org.json.JSONObject().put("c", text).put("t", System.currentTimeMillis()));
            Store.write(ctx, "drafts.json", d);
        } catch (Throwable ignored) { }
    }

    private String draftOf(int id) {
        org.json.JSONObject e = Store.read(ctx, "drafts.json").optJSONObject(String.valueOf(id));
        return e == null ? "" : e.optString("c", "");
    }

    private View formView() {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, px(8), 0, px(16));
        Opdrachten.O o = detail.o;
        TextView t = text(o.titel, 17, sansSemi, cText);
        t.setPadding(px(16), px(8), px(16), px(2));
        col.addView(t);
        TextView dl = text(o.voor > 0 ? "Inleveren voor " + fmtDate(o.voor, true) : "", 13, sans, o.isLate() ? red() : cSub);
        dl.setPadding(px(16), 0, px(16), px(4));
        if (o.voor > 0) col.addView(dl);

        col.addView(sectionTitle("Opmerking"));
        commentBox = new EditText(ctx);
        commentBox.setText(comment);
        commentBox.setHint("Bericht voor je docent (mag leeg als je een bestand inlevert)");
        Scale.text(commentBox, 15);
        commentBox.setTypeface(sans);
        commentBox.setTextColor(cText);
        commentBox.setHintTextColor(cSub);
        commentBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        commentBox.setMinLines(3);
        commentBox.setGravity(Gravity.TOP | Gravity.START);
        commentBox.setPadding(px(14), px(12), px(14), px(12));
        GradientDrawable g = new GradientDrawable();
        g.setColor(cCard);
        g.setCornerRadius(px(12));
        commentBox.setBackground(g);
        commentBox.setEnabled(!sending);
        commentBox.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence x, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence x, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                comment = e.toString();
                main.removeCallbacks(saveDraft);
                main.postDelayed(saveDraft, 800);
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.setMargins(px(12), 0, px(12), 0);
        col.addView(commentBox, clp);

        col.addView(sectionTitle("Bestanden"));
        for (int i = 0; keep != null && i < keep.length(); i++) {
            final JSONObject b = keep.optJSONObject(i);
            if (b == null) continue;
            final int idx = i;
            col.addView(fileRow(Opdrachten.str(b, "Naam"), b.optLong("Grootte"), v -> { saveComment(); keep.remove(idx); render(); }));
        }
        for (final Opdrachten.Upload u : picked) {
            col.addView(fileRow(u.name, u.size, v -> { saveComment(); picked.remove(u); render(); }));
        }
        TextView add = text("\uf067   Bestand toevoegen", 15, sansSemi, cAccent);
        add.setText(withFa("\uf067", "Bestand toevoegen"));
        add.setPadding(px(16), px(14), px(16), px(14));
        add.setBackground(ripple());
        add.setOnClickListener(v -> { if (!sending) { saveComment(); pick(); } });
        col.addView(add);
        TextView scan = text("", 15, sansSemi, cAccent);
        scan.setText(withFa("\uf030", "Scannen naar pdf"));
        scan.setPadding(px(16), px(4), px(16), px(14));
        scan.setBackground(ripple());
        scan.setOnClickListener(v -> { if (!sending) { saveComment(); scanPages.clear(); scanNext(); } });
        col.addView(scan);

        TextView status = text(sendStatus == null ? "" : sendStatus, 14, sans, cSub);
        status.setPadding(px(16), px(8), px(16), 0);
        statusLine = status;
        if (sending && sendStatus != null) col.addView(status);
        TextView send = button(sending ? "Bezig…" : detail.isNewVersion() ? "Opnieuw inleveren" : "Inleveren", true);
        setEnabledLook(send, !sending);
        send.setOnClickListener(v -> confirm());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(px(16), px(18), px(16), px(4));
        col.addView(send, lp);
        TextView hint = text(detail.isNewVersion() ? "Je docent krijgt een nieuwe versie; de vorige blijft bewaard."
            : "Je docent ziet je inlevering zodra je op Inleveren tikt.", 13, sans, cSub);
        hint.setPadding(px(16), px(6), px(16), 0);
        hint.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(hint);
        return col;
    }

    private CharSequence withFa(String icon, String label) {
        android.text.SpannableString s = new android.text.SpannableString(icon + "   " + label);
        s.setSpan(new MenuViews.FontSpan(faSolid, 0), 0, icon.length(), 0);
        return s;
    }

    private View fileRow(String name, long size, View.OnClickListener remove) {
        LinearLayout r = new LinearLayout(ctx);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(16), px(8), px(6), px(8));
        TextView icon = text(fileIcon(name, 1), 20, faRegular, fileColor(name));
        icon.setGravity(Gravity.CENTER);
        r.addView(icon, new LinearLayout.LayoutParams(px(32), -2));
        LinearLayout tx = new LinearLayout(ctx);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(px(12), 0, 0, 0);
        TextView n = text(name, 15, sans, cText);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        tx.addView(n);
        if (size > 0) {
            TextView s = text(BronnenPage.size(size), 12, sans, cSub);
            s.setPadding(0, px(2), 0, 0);
            tx.addView(s);
        }
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView x = text("\uf00d", 18, faRegular, cSub);
        x.setGravity(Gravity.CENTER);
        x.setPadding(px(12), px(10), px(12), px(10));
        x.setBackground(ripple());
        x.setContentDescription("Verwijderen");
        x.setOnClickListener(v -> { if (!sending) remove.onClick(v); });
        r.addView(x);
        return r;
    }

    private void pick() {
        try {
            if (picker == null) {
                if (!(act instanceof ComponentActivity)) { toast("Bestanden kiezen lukt hier niet"); return; }
                picker = ((ComponentActivity) act).getActivityResultRegistry()
                    .register("mmplus_opdracht_bestanden", new ActivityResultContracts.OpenMultipleDocuments(), this::onPicked);
            }
            picker.launch(new String[] { "*/*" });
        } catch (Throwable t) {
            Log.w(TAG, "pick", t);
            toast("Bestanden kiezen lukte niet");
        }
    }

    // ---------------------------------------------------------------- scan to pdf

    private final List<java.io.File> scanPages = new ArrayList<>();
    private ActivityResultLauncher<Uri> camera;
    private java.io.File shooting;

    /** Take a photo of the next page (the phone's camera app). */
    private void scanNext() {
        try {
            if (camera == null) {
                camera = ((ComponentActivity) act).getActivityResultRegistry()
                    .register("mmplus_scan", new ActivityResultContracts.TakePicture(), ok -> onShot(ok != null && ok));
            }
            java.io.File dir = new java.io.File(ctx.getCacheDir(), "downloads/scan");
            dir.mkdirs();
            shooting = new java.io.File(dir, "page_" + System.currentTimeMillis() + ".jpg");
            camera.launch(Uri.parse("content://" + ctx.getPackageName() + ".fileprovider/magister_downloads/scan/" + shooting.getName()));
        } catch (Throwable t) {
            Log.w(TAG, "scan", t);
            toast("Geen camera-app gevonden");
        }
    }

    private void onShot(boolean ok) {
        if (ok && shooting != null && shooting.length() > 0) scanPages.add(shooting);
        shooting = null;
        if (scanPages.isEmpty()) return;
        int n = scanPages.size();
        new AlertDialog.Builder(act)
            .setTitle(n == 1 ? "1 pagina gescand" : n + " pagina's gescand")
            .setMessage("Nog een pagina, of maak er een pdf van?")
            .setNegativeButton("Opnieuw", (d, w) -> { scanPages.clear(); scanNext(); })
            .setNeutralButton("Nog een pagina", (d, w) -> scanNext())
            .setPositiveButton("Maak pdf", (d, w) -> makePdf())
            .setCancelable(false)
            .show();
    }

    private final java.util.Set<String> scans = new java.util.HashSet<>();

    private void makePdf() {
        final List<java.io.File> pages = new ArrayList<>(scanPages);
        scanPages.clear();
        final Context app = ctx.getApplicationContext();
        String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm"));
        java.io.File dir = new java.io.File(app.getCacheDir(), "downloads/scan");
        String n = "Scan " + stamp + ".pdf";
        for (int i = 2; scans.contains(n) || new java.io.File(dir, n).exists(); i++) n = "Scan " + stamp + " (" + i + ").pdf";   // two in one minute
        scans.add(n);
        final String name = n;
        toast("Pdf maken…");
        ExtraPage.IO.execute(() -> {
            java.io.File out = new java.io.File(new java.io.File(app.getCacheDir(), "downloads/scan"), name);
            String err = null;
            try { pdf(pages, out); } catch (Throwable t) { err = t.getMessage(); Log.w(TAG, "pdf", t); }
            for (java.io.File f : pages) f.delete();
            final String fe = err;
            main.post(() -> {
                if (fe != null) { toast("Pdf maken lukte niet"); return; }
                Opdrachten.Upload up = new Opdrachten.Upload();
                up.name = name;
                up.type = "application/pdf";
                up.size = out.length();
                up.uri = Uri.parse("content://" + ctx.getPackageName() + ".fileprovider/magister_downloads/scan/" + Uri.encode(name));
                picked.add(up);
                if (level == FORM) render();
            });
        });
    }

    /** Photos -> one pdf: each page A4-wide, upright (EXIF), at about 150 dpi. */
    private static void pdf(List<java.io.File> pages, java.io.File out) throws Exception {
        android.graphics.pdf.PdfDocument doc = new android.graphics.pdf.PdfDocument();
        try {
            int n = 0;
            for (java.io.File f : pages) {
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
                int sample = 1;
                while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= 1754) sample *= 2;
                o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = sample;
                android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
                if (bm == null) continue;
                int rot = 0;
                try {
                    int or = new android.media.ExifInterface(f.getPath()).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
                    rot = or == 6 ? 90 : or == 3 ? 180 : or == 8 ? 270 : 0;
                } catch (Throwable ignored) { }
                if (rot != 0) {
                    android.graphics.Matrix m = new android.graphics.Matrix();
                    m.postRotate(rot);
                    android.graphics.Bitmap r = android.graphics.Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
                    if (r != bm) bm.recycle();
                    bm = r;
                }
                int longSide = Math.max(bm.getWidth(), bm.getHeight());
                if (longSide > 1400) {                 // enough to read, and the pdf stays small
                    float k = 1400f / longSide;
                    android.graphics.Bitmap sc = android.graphics.Bitmap.createScaledBitmap(bm, Math.round(bm.getWidth() * k), Math.round(bm.getHeight() * k), true);
                    if (sc != bm) bm.recycle();
                    bm = sc;
                }
                // A4 width (595 pt), height as the photo
                int pw = 595, ph = Math.round(595f * bm.getHeight() / bm.getWidth());
                android.graphics.pdf.PdfDocument.Page page = doc.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(pw, ph, ++n).create());
                android.graphics.Canvas c = page.getCanvas();
                android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
                c.drawBitmap(bm, null, new android.graphics.Rect(0, 0, pw, ph), p);
                doc.finishPage(page);
                bm.recycle();
            }
            if (n == 0) throw new Exception("geen pagina's");
            try (java.io.FileOutputStream fo = new java.io.FileOutputStream(out)) { doc.writeTo(fo); }
        } finally {
            doc.close();
        }
    }

    private void onPicked(List<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        for (Uri u : uris) {
            Opdrachten.Upload up = new Opdrachten.Upload();
            up.uri = u;
            up.type = ctx.getContentResolver().getType(u);
            try (Cursor c = ctx.getContentResolver().query(u, new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE }, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    up.name = c.getString(0);
                    if (!c.isNull(1)) up.size = c.getLong(1);
                }
            } catch (Throwable ignored) { }
            if (up.name == null || up.name.isEmpty()) up.name = u.getLastPathSegment() == null ? "bestand" : u.getLastPathSegment();
            boolean dup = false;
            for (Opdrachten.Upload p : picked) if (p.uri.equals(u)) dup = true;
            if (!dup) picked.add(up);
        }
        if (level == FORM) render();
    }

    private void confirm() {
        if (sending || detail == null) return;
        saveComment();
        String c = comment.trim();
        int files = (keep == null ? 0 : keep.length()) + picked.size();
        if (c.isEmpty() && files == 0) { toast("Schrijf een opmerking of voeg een bestand toe"); return; }
        String who = detail.docenten.isEmpty() ? "je docent" : detail.docenten;
        String what = files == 0 ? "je opmerking" : files == 1 ? "1 bestand" + (c.isEmpty() ? "" : " en je opmerking")
            : files + " bestanden" + (c.isEmpty() ? "" : " en je opmerking");
        AlertDialog d = new AlertDialog.Builder(act)
            .setTitle(detail.isNewVersion() ? "Opnieuw inleveren?" : "Inleveren?")
            .setMessage("Je levert " + what + " in bij " + who + " voor \"" + detail.o.titel + "\"."
                + (detail.o.isLate() ? "\n\nDe deadline is voorbij: het wordt als te laat ingeleverd." : ""))
            .setNegativeButton("Annuleren", null)
            .setPositiveButton("Inleveren", (dlg, w) -> send(c))
            .create();
        d.show();
    }

    private void send(String text) {
        sending = true;
        sendStatus = "Bezig…";
        render();
        final Opdrachten.Detail d = detail;
        final JSONArray k = keep;
        final List<Opdrachten.Upload> files = new ArrayList<>(picked);
        final Context app = ctx.getApplicationContext();
        final int id = d.o.id;
        ExtraPage.IO.execute(() -> {
            String err = null;
            try {
                Opdrachten.handIn(app, d, text, k, files, s -> main.post(() -> {
                    sendStatus = s;                       // only this line changes: the form stays where you scrolled it
                    if (level == FORM && statusLine != null) statusLine.setText(s);
                }));
            } catch (Accounts.HttpError e) {
                err = e.reason != null ? e.reason : "de server weigerde het (" + e.code + ")";
            } catch (Throwable t) {
                err = Accounts.problem(t);
                Log.i(TAG, "inleveren: " + t);
            }
            final String fe = err;
            main.post(() -> {
                sending = false;
                sendStatus = null;
                if (fe != null) {
                    new AlertDialog.Builder(act).setTitle("Inleveren lukte niet").setMessage(fe).setPositiveButton("OK", null).show();
                    if (level == FORM) render();
                    return;
                }
                toast("Ingeleverd");
                draft(id, null);
                comment = "";
                keep = null;
                picked.clear();
                if (current != null && current.id == id) {
                    level = DETAIL;
                    render();
                    loadDetail(id);
                }
                load();
            });
        });
    }
}

package nl.magistermod;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.MimeTypeMap;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.drawerlayout.widget.DrawerLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Bronnen: our own page over the app's (BronnenPage), easier to find your way in:
 *  - a path bar at the top ("Bronnen › Biologie › H3"), each part tappable
 *  - folders open in place (tap) or as the current folder (the arrow at the end)
 *  - search in all folders (they're loaded once for it, then kept)
 *  - files with their type, size and date; folders first
 *  - "Recent geopend" and "Gedownload" at the top (downloaded files open offline too)
 * Files are downloaded to cache/downloads/mm (the app's FileProvider shares that folder)
 * and opened in the app you choose for them.
 */
final class BronnenPage extends CoverPage {
    private static final String TAG = "Rector";
    private static final String CACHE = "bronnen.json", RECENT = "bronnen_recent.json", DOWNLOADS = "bronnen_dl.json";
    private static final ExecutorService IO = Executors.newFixedThreadPool(3);
    private static final WeakHashMap<DrawerLayout, BronnenPage> pages = new WeakHashMap<>();
    static final int MAP = 0, BESTAND = 1, HTML = 2, URL = 3;

    static void follow(Activity a, DrawerLayout d, View mauiContent) {
        BronnenPage p = pages.get(d);
        if (p == null) {
            if (!d.isAttachedToWindow() || byId(mauiContent, "BronnenListView") == null) return;
            p = new BronnenPage(a, d);
            pages.put(d, p);
        }
        p.update(mauiContent);
    }

    static final class Node {
        int id, soort, parent;
        long size, changed;
        String name, href, type;
        List<Node> kids;            // null: not loaded yet
        boolean open, loading, failed;
        int depth;                  // in the list as shown
        String path = "";           // "Biologie › H3" (for search results, recent, downloads)
    }

    /** One line of the list: a node, or a section title. */
    private static final class Line {
        Node node;
        String section;
        int depth;
        boolean result;             // a search result / recent / download: show its path
    }

    // the folder you're in (path bar); kept between visits
    private static final ArrayList<Node> path = new ArrayList<>();
    private static final Node root = new Node();
    static { root.id = 0; root.name = "Bronnen"; root.soort = MAP; }

    static void forget() { pages.clear(); path.clear(); root.kids = null; root.failed = root.loading = false; byId.clear(); }

    private static final Map<Integer, Node> byId = new HashMap<>();      // everything under root (kept with it)
    private final List<Line> lines = new ArrayList<>();
    private final Map<Integer, Integer> progress = new HashMap<>();     // download %, by id
    private String query = "";
    private boolean showDownloads, indexing;
    private int indexed;

    private ListView list;
    private FrameLayout listFrame;
    private View skel;

    @Override boolean hasLevel() { return !path.isEmpty(); }
    @Override View levelView() { return listFrame != null ? listFrame : super.levelView(); }
    private Adapter adapter;
    private LinearLayout crumbs;
    private HorizontalScrollView crumbScroll;
    private EditText search;

    private BronnenPage(Activity a, DrawerLayout d) { super(a, d); }

    @Override boolean covers(View m) {
        if (byId(m, "BronnenListView") == null) return false;
        return isShown() || "Bronnen".equalsIgnoreCase(toolbarTitle());     // the top of Bronnen (not other uses of the page)
    }

    @Override CharSequence title() { return "Bronnen"; }

    @Override boolean onBack() {
        if (!query.isEmpty()) { search.setText(""); hideKeyboard(); return true; }
        if (!path.isEmpty()) { path.remove(path.size() - 1); refreshView(); return true; }
        return false;
    }

    @Override void onShow() {
        loadCache();
        Node here = here();
        load(here, true);
        for (Node n : byId.values()) if (n.open && n.kids != null) load(n, true);
        refreshView();
    }

    @Override void onInsets(int bottom) { if (list != null) list.setPadding(0, 0, 0, bottom + px(16)); }

    private Node here() { return path.isEmpty() ? root : path.get(path.size() - 1); }

    // ---------------------------------------------------------------- views

    @Override void build() {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(cBg);

        crumbScroll = new HorizontalScrollView(ctx);
        crumbScroll.setHorizontalScrollBarEnabled(false);
        crumbs = new LinearLayout(ctx);
        crumbs.setGravity(Gravity.CENTER_VERTICAL);
        crumbs.setPadding(px(10), px(8), px(10), px(2));
        crumbScroll.addView(crumbs);
        col.addView(crumbScroll);

        LinearLayout sb = new LinearLayout(ctx);
        sb.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(cCard);
        sbg.setCornerRadius(px(22));
        sb.setBackground(sbg);
        sb.setPadding(px(14), 0, px(6), 0);
        sb.addView(text("\uf002", 15, faRegular, cSub));
        search = new EditText(ctx);
        search.setBackground(null);
        search.setSingleLine(true);
        Scale.text(search, 15);
        search.setTypeface(sans);
        search.setTextColor(cText);
        search.setHintTextColor(cSub);
        search.setHint("Zoeken in alle bronnen");
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setPadding(px(10), px(10), px(6), px(10));
        sb.addView(search, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView clear = text("\uf00d", 15, faRegular, cSub);
        clear.setPadding(px(10), px(10), px(10), px(10));
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(v -> { search.setText(""); hideKeyboard(); });
        sb.addView(clear);
        search.setText(query);                       // (built again: other colours)
        clear.setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) {
                clear.setVisibility(e.length() == 0 ? View.GONE : View.VISIBLE);
                query = e.toString().trim();
                if (!query.isEmpty()) index();
                refreshList();
            }
        });
        search.setOnEditorActionListener((v, id, ev) -> { hideKeyboard(); return true; });
        sb.setMinimumHeight(px(44));
        clear.setContentDescription("Zoekopdracht wissen");
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(px(12), px(6), px(12), px(8));
        col.addView(sb, slp);
        View line = new View(ctx);
        line.setBackgroundColor(cLine);
        col.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, px(0.7f))));

        list = new ListView(ctx);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setClipToPadding(false);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> { if (pos < lines.size()) tapLine(lines.get(pos)); });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) { if (s != SCROLL_STATE_IDLE) hideKeyboard(); }
            @Override public void onScroll(AbsListView v, int a, int b, int c) { }
        });
        listFrame = new FrameLayout(ctx);
        listFrame.addView(refreshable(list, () -> load(here(), true)), new FrameLayout.LayoutParams(-1, -1));
        skel = skeleton(8);
        skel.setVisibility(View.GONE);
        listFrame.addView(skel, new FrameLayout.LayoutParams(-1, -1));
        col.addView(listFrame, new LinearLayout.LayoutParams(-1, 0, 1f));
        cover.addView(col, new FrameLayout.LayoutParams(-1, -1));
        if (bottomInset >= 0) onInsets(bottomInset);
        refreshView();
    }

    private void refreshView() {
        if (crumbs == null) return;
        crumbs.removeAllViews();
        List<Node> all = new ArrayList<>();
        all.add(root);
        all.addAll(path);
        for (int i = 0; i < all.size(); i++) {
            final int k = i;
            Node n = all.get(i);
            boolean last = i == all.size() - 1;
            if (i > 0) {
                TextView sep = text("\uf054", 10, faSolid, cSub);
                sep.setPadding(px(4), 0, px(4), 0);
                crumbs.addView(sep);
            }
            TextView c = text(n.name, 14, last ? sansSemi : sans, last ? cText : cAccent);
            c.setPadding(px(8), px(8), px(8), px(8));
            c.setSingleLine(true);
            c.setMaxWidth(px(200));
            c.setEllipsize(TextUtils.TruncateAt.END);
            if (!last) {
                c.setBackground(ripple());
                c.setOnClickListener(v -> { while (path.size() > k) path.remove(path.size() - 1); MenuViews.tick(v); refreshView(); levelIn(false); });
            }
            crumbs.addView(c);
        }
        crumbScroll.post(() -> crumbScroll.fullScroll(View.FOCUS_RIGHT));
        Node here = here();
        if (here.kids == null) load(here, false);
        refreshList();
    }

    private void refreshList() {
        if (adapter == null) return;
        lines.clear();
        if (!query.isEmpty()) {
            String q = plain(query);
            List<Node> hits = new ArrayList<>();
            for (Node n : byId.values()) if (plain(n.name).contains(q)) hits.add(n);
            hits.sort((a, b) -> a.soort == MAP && b.soort != MAP ? -1 : b.soort == MAP && a.soort != MAP ? 1 : a.name.compareToIgnoreCase(b.name));
            section(hits.isEmpty() ? (indexing ? "Zoeken… (" + indexed + " mappen)" : "Niets gevonden") : hits.size() + (hits.size() == 1 ? " resultaat" : " resultaten")
                + (indexing ? " · zoekt nog…" : ""));
            for (Node n : hits) result(n);
        } else {
            Node here = here();
            if (here == root) {
                List<JSONObject> recent = recent();
                if (!recent.isEmpty()) {
                    section("Recent geopend");
                    for (int i = 0; i < Math.min(5, recent.size()); i++) result(fromJson(recent.get(i)));
                }
                JSONObject dl = Store.read(ctx, DOWNLOADS);
                if (dl.length() > 0) {
                    Line l = new Line();
                    l.section = "Gedownload (" + dl.length() + ")  " + (showDownloads ? "\u25B4" : "\u25BE");
                    lines.add(l);
                    if (showDownloads) for (java.util.Iterator<String> it = dl.keys(); it.hasNext(); ) result(fromJson(dl.optJSONObject(it.next())));
                }
                if (!recent.isEmpty() || dl.length() > 0) section("Alle bronnen");
            }
            if (here.kids == null) { if (here.failed) section(problem); }      // else still loading (the skeleton shows)
            else if (here.kids.isEmpty()) section("Deze map is leeg");
            else tree(here.kids, 0);
        }
        if (skel != null) skel.setVisibility(query.isEmpty() && here().kids == null && !here().failed ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    private void section(String s) { Line l = new Line(); l.section = s; lines.add(l); }

    private void result(Node n) { Line l = new Line(); l.node = n; l.result = true; lines.add(l); }

    private void tree(List<Node> kids, int depth) {
        for (Node n : sorted(kids)) {
            Line l = new Line();
            l.node = n;
            l.depth = depth;
            lines.add(l);
            if (n.soort == MAP && n.open) {
                if (n.kids == null) { Line w = new Line(); w.section = n.failed ? "Kon niet laden" : "Laden…"; w.depth = depth + 1; lines.add(w); }
                else if (n.kids.isEmpty()) { Line w = new Line(); w.section = "Leeg"; w.depth = depth + 1; lines.add(w); }
                else tree(n.kids, depth + 1);
            }
        }
    }

    /** Folders first, then the rest; each by the school's order, then by name. */
    private static List<Node> sorted(List<Node> in) {
        List<Node> out = new ArrayList<>(in);
        out.sort((a, b) -> (a.soort == MAP) != (b.soort == MAP) ? (a.soort == MAP ? -1 : 1) : a.name.compareToIgnoreCase(b.name));
        return out;
    }

    private void tapLine(Line l) {
        if (l.section != null) {
            if (l.section.startsWith("Gedownload")) { showDownloads = !showDownloads; refreshList(); }
            return;
        }
        Node n = l.node;
        if (n.soort == MAP) {
            if (l.result) { enter(n); return; }
            n.open = !n.open;
            if (n.open && n.kids == null) load(n, false);
            MenuViews.tick(list);
            refreshList();
        } else {
            open(n);
        }
    }

    /** Make a folder the current one (path bar). */
    private void enter(Node n) {
        List<Node> chain = new ArrayList<>();
        for (Node x = n; x != null && x != root; x = byId.get(x.parent)) chain.add(0, x);
        path.clear();
        path.addAll(chain);
        if (!query.isEmpty()) search.setText("");
        hideKeyboard();
        refreshView();
        levelIn(true);
    }

    // ---------------------------------------------------------------- rows

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return lines.size(); }
        @Override public Object getItem(int i) { return lines.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return lines.get(i).section != null ? 0 : 1; }
        @Override public boolean isEnabled(int i) { Line l = lines.get(i); return l.node != null || (l.section != null && l.section.startsWith("Gedownload")); }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Line l = lines.get(i);
            if (l.section != null) {
                TextView t = v instanceof TextView ? (TextView) v : text("", 13, sansSemi, cSub);
                boolean head = l.depth == 0;
                t.setText(head ? l.section.toUpperCase(Locale.ROOT) : l.section);
                t.setTypeface(head ? sansSemi : sans);
                t.setLetterSpacing(head ? 0.05f : 0);
                t.setPadding(px(head ? 16 : 52 + 18 * l.depth), px(head ? 16 : 10), px(16), px(head ? 6 : 10));
                return t;
            }
            RowView r = v instanceof RowView ? (RowView) v : new RowView(ctx);
            r.bind(l);
            return r;
        }
    }

    private final class RowView extends LinearLayout {
        final TextView chevron, icon, name, sub, end;
        Node node;

        RowView(Context c) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(px(56));
            setBackground(ripple());
            chevron = text("", 11, faSolid, cSub);
            chevron.setGravity(Gravity.CENTER);
            addView(chevron, new LayoutParams(px(28), -1));
            icon = text("", 18, faRegular, cAccent);
            icon.setGravity(Gravity.CENTER);
            addView(icon, new LayoutParams(px(30), -2));
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(VERTICAL);
            col.setPadding(px(10), px(9), px(6), px(9));
            name = text("", 15, sans, cText);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            sub = text("", 12, sans, cSub);
            sub.setPadding(0, px(3), 0, 0);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            col.addView(name);
            col.addView(sub);
            addView(col, new LayoutParams(0, -2, 1f));
            end = text("", 15, faRegular, cSub);
            end.setGravity(Gravity.CENTER);
            addView(end, new LayoutParams(px(48), px(48)));
        }

        void bind(Line l) {
            Node n = node = l.node;
            setPadding(px(l.result ? 4 : 4 + 18 * l.depth), 0, px(4), 0);
            boolean map = n.soort == MAP;
            chevron.setText(map && !l.result ? (n.open ? "\uf078" : "\uf054") : "");
            icon.setText(iconFor(n));
            icon.setTextColor(map ? cAccent : colorFor(n));
            icon.setTypeface(map ? faSolid : faRegular);
            name.setText(n.name);
            name.setTypeface(map ? sansSemi : sans);
            StringBuilder s = new StringBuilder();
            if (l.result && !n.path.isEmpty()) s.append(n.path);
            else if (!map) {
                String t = typeName(n);
                if (!t.isEmpty()) s.append(t);
                if (n.size > 0) s.append(s.length() > 0 ? " · " : "").append(size(n.size));
                if (n.changed > 0) s.append(s.length() > 0 ? " · " : "").append(BerichtenPage.when(n.changed));
            } else if (n.kids != null) s.append(n.kids.size()).append(n.kids.size() == 1 ? " item" : " items");
            Integer pct = progress.get(n.id);
            if (pct != null) s.setLength(0);
            if (pct != null) s.append(pct < 0 ? "Downloaden…" : "Downloaden… " + pct + "%");
            sub.setText(s);
            sub.setVisibility(s.length() == 0 ? GONE : VISIBLE);
            // end: open folder as current / downloaded mark
            end.setOnClickListener(null);
            end.setClickable(false);
            end.setBackground(null);
            if (map && !l.result) {
                end.setText("\uf061");
                end.setTypeface(faRegular);
                end.setTextColor(cSub);
                end.setBackground(ripple());
                end.setOnClickListener(v -> { MenuViews.tick(v); enter(n); });
            } else if (!map && downloaded(n) != null) {
                end.setText("\uf058");
                end.setTypeface(faSolid);
                end.setTextColor(dark ? GradeColors.GREEN_DARK : GradeColors.GREEN);
            } else if (map) {
                end.setText("\uf054");
                end.setTypeface(faSolid);
                end.setTextColor(cSub);
            } else {
                end.setText("");
            }
        }
    }

    private static String plain(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    private static String ext(Node n) {
        int i = n.name.lastIndexOf('.');
        String e = i > 0 && i >= n.name.length() - 6 ? n.name.substring(i + 1).toLowerCase(Locale.ROOT) : "";
        if (e.isEmpty() && n.type != null) {
            String m = MimeTypeMap.getSingleton().getExtensionFromMimeType(n.type);
            if (m != null) e = m;
        }
        return e;
    }

    private static String iconFor(Node n) {
        if (n.soort == MAP) return n.open ? "\uf07c" : "\uf07b";
        if (n.soort == URL || n.soort == HTML) return "\uf0c1";
        if (n.soort != BESTAND) return "\uf02d";
        switch (ext(n)) {
            case "pdf": return "\uf1c1";
            case "doc": case "docx": case "odt": case "rtf": return "\uf1c2";
            case "xls": case "xlsx": case "ods": case "csv": return "\uf1c3";
            case "ppt": case "pptx": case "odp": return "\uf1c4";
            case "png": case "jpg": case "jpeg": case "gif": case "webp": case "heic": return "\uf1c5";
            case "zip": case "rar": case "7z": return "\uf1c6";
            case "mp3": case "wav": case "m4a": return "\uf1c7";
            case "mp4": case "mov": case "avi": case "mkv": return "\uf1c8";
            case "txt": return "\uf15c";
            default: return "\uf15b";
        }
    }

    private int colorFor(Node n) {
        switch (ext(n)) {
            case "pdf": return dark ? 0xFFFF7B72 : 0xFFD93025;
            case "doc": case "docx": return dark ? 0xFF79B8FF : 0xFF2B579A;
            case "xls": case "xlsx": case "csv": return dark ? 0xFF56D364 : 0xFF217346;
            case "ppt": case "pptx": return dark ? 0xFFFFA657 : 0xFFC43E1C;
            default: return cSub;
        }
    }

    private static String typeName(Node n) {
        if (n.soort == URL || n.soort == HTML) return "Link";
        if (n.soort != BESTAND) return "Lesmateriaal";
        String e = ext(n);
        return e.isEmpty() ? "Bestand" : e.toUpperCase(Locale.ROOT);
    }

    static String size(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return Math.round(b / 1024.0) + " kB";
        return GradeCard.fmt(b / (1024.0 * 1024.0), b < 10L * 1024 * 1024 ? 1 : 0) + " MB";
    }

    // ---------------------------------------------------------------- data

    private static String listPath(int personId, int parent) {
        return parent == 0 ? "/personen/" + personId + "/bronnen?soort=0" : "/personen/" + personId + "/bronnen?parentId=" + parent;
    }

    /** A folder's contents from the server (and into the cache). */
    private void load(Node n, boolean quiet) {
        if (n.loading) return;
        n.loading = true;
        if (!quiet) refreshList();
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            JSONArray items = null;
            try {
                Accounts.Session s = Accounts.require(app);
                items = s.get(listPath(s.personId, n.id)).optJSONArray("Items");
                if (items == null) items = new JSONArray();
                synchronized (BronnenPage.class) {
                    JSONObject c = Store.read(app, CACHE);
                    JSONObject kids = c.optJSONObject("kids");
                    if (kids == null) { kids = new JSONObject(); c.put("kids", kids); }
                    kids.put(String.valueOf(n.id), items);
                    c.put("t", System.currentTimeMillis());
                    Store.write(app, CACHE, c);
                }
            } catch (Throwable t) {
                failed("bronnen " + n.id, t);
            }
            final JSONArray fi = items;
            final long since = fi == null ? Store.read(app, CACHE).optLong("t") : 0;      // (a big file: not on the main thread)
            main.post(() -> {
                n.loading = false;
                if (fi != null) { setKids(n, fi); n.failed = false; } else if (n.kids == null) n.failed = true;
                refreshList();
                setOffline(fi == null, since);
                refreshDone(fi != null);
            });
        });
    }

    private void setKids(Node n, JSONArray items) {
        Map<Integer, Node> old = new HashMap<>();
        if (n.kids != null) for (Node k : n.kids) old.put(k.id, k);
        List<Node> kids = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject j = items.optJSONObject(i);
            if (j == null) continue;
            int id = j.optInt("Id");
            Node k = old.containsKey(id) ? old.get(id) : byId.containsKey(id) ? byId.get(id) : new Node();
            k.id = id;
            k.name = j.optString("Naam", "");
            k.soort = j.optInt("BronSoort", BESTAND);
            k.parent = n.id;
            k.size = j.optLong("Grootte", 0);
            k.type = j.optString("ContentType", "");
            k.changed = Accounts.parseDate(j.optString("GewijzigdOp", j.optString("GeplaatstOp", "")));
            k.href = contents(j);
            k.path = n == root ? "" : (n.path.isEmpty() ? n.name : n.path + " › " + n.name);
            byId.put(id, k);
            kids.add(k);
        }
        n.kids = kids;
    }

    private static String contents(JSONObject j) {
        JSONArray links = j.optJSONArray("Links");
        for (int i = 0; links != null && i < links.length(); i++) {
            JSONObject l = links.optJSONObject(i);
            if (l != null && "Contents".equalsIgnoreCase(l.optString("Rel"))) return l.optString("Href", null);
        }
        String ref = j.optString("Referentie", "");
        return ref.startsWith("http") ? ref : null;
    }

    private void loadCache() {
        if (root.kids != null) return;
        JSONObject kids = Store.read(ctx, CACHE).optJSONObject("kids");
        if (kids == null) return;
        ArrayDeque<Node> todo = new ArrayDeque<>();
        todo.add(root);
        while (!todo.isEmpty()) {
            Node n = todo.poll();
            JSONArray a = kids.optJSONArray(String.valueOf(n.id));
            if (a == null) continue;
            setKids(n, a);
            for (Node k : n.kids) if (k.soort == MAP) todo.add(k);
        }
        // the path bar's folders are the cached ones (same ids)
        for (int i = 0; i < path.size(); i++) { Node c = byId.get(path.get(i).id); if (c != null) path.set(i, c); }
    }

    private final Set<Integer> unreadable = java.util.Collections.synchronizedSet(new HashSet<>());

    /** For search: every folder's contents (once; the cache keeps them). */
    private void index() {
        if (indexing) return;
        indexing = true;
        indexed = 0;
        final Context app = ctx.getApplicationContext();
        final List<Node> start = new ArrayList<>();
        start.add(root);
        IO.execute(() -> {
            ArrayDeque<Node> todo = new ArrayDeque<>(start);
            Set<Integer> seen = new HashSet<>();
            JSONObject fetched = new JSONObject();
            try {
                Accounts.Session s = Accounts.fresh(app);
                while (!todo.isEmpty() && seen.size() < 400) {
                    Node n = todo.poll();
                    if (!seen.add(n.id)) continue;
                    if (n.kids == null && s != null && !unreadable.contains(n.id)) {
                        JSONArray items;
                        try { items = s.get(listPath(s.personId, n.id)).optJSONArray("Items"); }
                        catch (Accounts.HttpError e) {               // this folder can't be read: the others can
                            if (e.code >= 500 || e.code == 429 || e.code == 401) throw e;      // (not just this folder)
                            Log.i(TAG, "bronnen index " + n.id + ": " + e.getMessage());
                            unreadable.add(n.id);
                            continue;
                        }
                        final JSONArray fi = items == null ? new JSONArray() : items;
                        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
                        main.post(() -> { setKids(n, fi); indexed++; if (!query.isEmpty()) refreshList(); done.countDown(); });
                        done.await();
                        fetched.put(String.valueOf(n.id), fi);
                        if (fetched.length() >= 25) { save(app, fetched); fetched = new JSONObject(); }
                    }
                    if (n.kids != null) for (Node k : new ArrayList<>(n.kids)) if (k.soort == MAP) todo.add(k);
                }
            } catch (Throwable t) {
                Log.i(TAG, "bronnen index: " + t.getMessage());
            }
            try { save(app, fetched); } catch (Throwable ignored) { }
            main.post(() -> { indexing = false; refreshList(); });
        });
    }

    /** Folder contents into the cache, several at once. */
    private static void save(Context app, JSONObject folders) throws Exception {
        if (folders.length() == 0) return;
        synchronized (BronnenPage.class) {
            JSONObject c = Store.read(app, CACHE);
            JSONObject kids = c.optJSONObject("kids");
            if (kids == null) { kids = new JSONObject(); c.put("kids", kids); }
            for (java.util.Iterator<String> it = folders.keys(); it.hasNext(); ) { String k = it.next(); kids.put(k, folders.get(k)); }
            c.put("t", System.currentTimeMillis());
            Store.write(app, CACHE, c);
        }
    }

    // ---------------------------------------------------------------- opening

    private File fileFor(Node n) {
        String safe = n.name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (safe.isEmpty()) safe = "bestand";
        if (ext(n).isEmpty()) { String e = MimeTypeMap.getSingleton().getExtensionFromMimeType(n.type); if (e != null) safe += "." + e; }
        return new File(new File(ctx.getCacheDir(), "downloads/mm/" + n.id), safe);
    }

    /** The downloaded file, if it's there and still the same version. */
    private File downloaded(Node n) {
        JSONObject d = Store.read(ctx, DOWNLOADS).optJSONObject(String.valueOf(n.id));
        if (d == null) return null;
        File f = new File(d.optString("file"));
        if (!f.isFile()) return null;
        if (n.changed > 0 && d.optLong("changed") > 0 && n.changed != d.optLong("changed")) return null;
        return f;
    }

    private void open(Node n) {
        remember(n);
        if (n.soort != BESTAND) { openLink(n); return; }
        File have = downloaded(n);
        if (have != null) { view(have, n); return; }
        if (progress.containsKey(n.id)) return;
        if (n.href == null) { toast("Dit bestand kan niet worden geopend"); return; }
        progress.put(n.id, -1);
        refreshList();
        final File target = fileFor(n);
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            String err = null;
            try {
                Accounts.Session s = Accounts.require(app);
                String u = n.href + (n.href.contains("?") ? "&" : "?") + "download=true";
                long total = n.size;
                final long[] last = { 0 };
                s.download(u, target, done -> {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (total <= 0 || now - last[0] < 200) return;
                    last[0] = now;
                    int pct = (int) Math.min(99, done * 100 / total);
                    main.post(() -> { progress.put(n.id, pct); refreshList(); });
                });
                JSONObject d = Store.read(app, DOWNLOADS);
                d.put(String.valueOf(n.id), toJson(n).put("file", target.getPath()).put("t", System.currentTimeMillis()));
                Store.write(app, DOWNLOADS, d);
            } catch (Throwable t) {
                err = Accounts.problem(t);
                failed("bronnen download", t);
            }
            final boolean ok = err == null;
            main.post(() -> {
                progress.remove(n.id);
                refreshList();
                if (ok) view(target, n); else toast("Downloaden lukte niet: " + problem);
            });
        });
    }

    private void view(File f, Node n) {
        try {
            File base = new File(ctx.getCacheDir(), "downloads");
            String rel = f.getCanonicalPath().substring(base.getCanonicalPath().length() + 1);
            StringBuilder p = new StringBuilder();
            for (String part : rel.split("/")) p.append('/').append(Uri.encode(part));
            Uri uri = Uri.parse("content://" + ctx.getPackageName() + ".fileprovider/magister_downloads" + p);
            String type = n.type != null && !n.type.isEmpty() ? n.type : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext(n));
            if (PdfViewer.isPdf(type, n.name) && PdfViewer.show(act, f, n.name, uri)) return;
            Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, type == null ? "*/*" : type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(Intent.createChooser(i, n.name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException e) {
            toast("Geen app om dit bestand te openen");
        } catch (Throwable t) {
            Log.w(TAG, "bronnen view", t);
            toast("Openen lukte niet");
        }
    }

    /** A link (or other lesson material): where it leads, in the browser. */
    private void openLink(Node n) {
        if (n.href == null) { toast("Dit kan hier niet worden geopend"); return; }
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            String target = n.href.startsWith("http") ? n.href : null;
            try {
                Accounts.Session s = Accounts.fresh(app);
                if (target == null && s != null) {
                    target = s.redirect(n.href);
                    if (target == null) {
                        JSONObject j = s.getPath(n.href);
                        target = j.optString("Url", j.optString("Referentie", null));
                    }
                }
            } catch (Throwable t) {
                Log.i(TAG, "bronnen link: " + t.getMessage());
            }
            final String go = target;
            main.post(() -> {
                if (go == null || !go.startsWith("http")) { toast("Openen lukte niet"); return; }
                try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(go))); }
                catch (ActivityNotFoundException e) { toast("Geen browser gevonden"); }
            });
        });
    }

    // ---------------------------------------------------------------- recent / downloads

    private JSONObject toJson(Node n) throws Exception {
        return new JSONObject().put("id", n.id).put("name", n.name).put("soort", n.soort).put("size", n.size)
            .put("type", n.type).put("changed", n.changed).put("href", n.href)
            .put("path", n.path).put("parent", n.parent);
    }

    private Node fromJson(JSONObject j) {
        Node have = byId.get(j.optInt("id"));
        if (have != null) return have;
        Node n = new Node();
        n.id = j.optInt("id");
        n.name = j.optString("name");
        n.soort = j.optInt("soort", BESTAND);
        n.size = j.optLong("size");
        n.type = j.optString("type");
        n.changed = j.optLong("changed");
        n.href = j.optString("href", null);
        n.path = j.optString("path", "");
        n.parent = j.optInt("parent");
        return n;
    }

    private List<JSONObject> recent() {
        List<JSONObject> out = new ArrayList<>();
        JSONArray a = Store.read(ctx, RECENT).optJSONArray("items");
        for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) out.add(a.optJSONObject(i));
        return out;
    }

    private void remember(Node n) {
        try {
            JSONArray now = new JSONArray();
            now.put(toJson(n));
            for (JSONObject o : recent()) if (o.optInt("id") != n.id && now.length() < 8) now.put(o);
            Store.write(ctx, RECENT, new JSONObject().put("items", now));
        } catch (Throwable ignored) { }
    }
}

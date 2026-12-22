package nl.magistermod;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.ScrollView;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Berichten: our own message list over the app's (MappenPage -> BerichtenPage).
 *  - opens in Postvak IN; the other folders are in a dropdown under the title
 *  - filters (Alle, Ongelezen, Met bijlage, Prioriteit) and search in the folder
 *  - swipe right: (on)gelezen; swipe left: verwijderen (with "Ongedaan maken")
 *  - "Nieuw bericht" presses the app's own + button
 * A message opens in the app's own message view (reply, forward, attachments): the app's
 * list under ours is switched to the folder, scrolled to the message and the message
 * tapped there (MauiOpener).
 */
final class BerichtenPage extends CoverPage {
    private static final String TAG = "Rector";
    private static final String CACHE = "berichten.json";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final WeakHashMap<DrawerLayout, BerichtenPage> pages = new WeakHashMap<>();
    private static final int PAGE = 25;
    static final String[] FILTERS = { "Alle", "Ongelezen", "Met bijlage", "Prioriteit" };

    /** From Sidebar.Hook after each layout pass. */
    static void follow(Activity a, DrawerLayout d, View mauiContent) {
        BerichtenPage p = pages.get(d);
        if (p == null) {
            if (!d.isAttachedToWindow() || !(byId(mauiContent, "MappenPage") != null || byId(mauiContent, "BerichtenPage") != null)) return;
            p = new BerichtenPage(a, d);
            pages.put(d, p);
        }
        p.maui = mauiContent;
        p.update(mauiContent);
    }

    static void forget() { pages.clear(); folderId = 1; filter = 0; query = ""; }

    static final class Folder {
        int id, parent, unread, depth;
        String name, href;
    }

    static final class Msg {
        int id, mapId, index;           // index: place in the folder's unfiltered list (for MauiOpener)
        String subject, subjectRaw, from, to, self;
        long sent;
        boolean read, attachments, priority;
        // threads (shown list only): a collapsed thread's newest message, a thread header, or one inside an open thread
        String key = "";
        int threadCount;
        boolean header, inThread;
    }

    /** The subject without RE: / FW: / Doorst: in front, for grouping replies into a thread. */
    static String threadKey(String subject) {
        String k = subject == null ? "" : subject.trim();
        while (true) {
            String l = k.toLowerCase(Locale.ROOT);
            int cut = l.startsWith("re:") || l.startsWith("fw:") ? 3 : l.startsWith("fwd:") ? 4 : l.startsWith("antw:") ? 5
                : l.startsWith("doorst:") ? 7 : 0;
            if (cut == 0) break;
            k = k.substring(cut).trim();
        }
        return k.toLowerCase(Locale.ROOT);
    }

    /** Does a subject start with RE:, FW:, …? */
    private static boolean isReply(String subject) {
        return subject != null && !threadKey(subject).equals(subject.trim().toLowerCase(Locale.ROOT));
    }

    /** The conversations as last shown: key -> its messages, newest first. */
    private final java.util.LinkedHashMap<String, List<Msg>> threads = new java.util.LinkedHashMap<>();

    private final java.util.Set<String> openThreads = new java.util.HashSet<>();
    /** Selected messages (by id): long-press starts selecting. */
    private final java.util.LinkedHashSet<Integer> selected = new java.util.LinkedHashSet<>();
    private LinearLayout searchBox, selBar;
    private TextView selCount;

    // what you were looking at stays when the app's pages are rebuilt (opening a message)
    private static int folderId = 1;            // Postvak IN
    private static int filter = 0;
    private static String query = "";

    private View maui;
    private final List<Folder> folders = new ArrayList<>();
    private final List<Msg> all = new ArrayList<>();          // loaded, in the folder's order
    private final List<Msg> shown = new ArrayList<>();
    private int total = -1, loadId;
    private boolean loading, failed;
    private long fetchedAt;
    /** Swiped away, still to be undone. */
    private List<Msg> pendingDelete;

    private SwipeList list;
    private Adapter adapter;
    private EditText search;
    private TextView[] chips;
    private TextView footer, snack;
    private LinearLayout snackBar;
    private TextView fab;
    private View skel;
    private PopupWindow popup;
    private MauiOpener opener;

    @Override int pillLift() { return px(68); }

    private BerichtenPage(Activity a, DrawerLayout d) { super(a, d); }

    @Override boolean covers(View m) {
        if (opener != null && opener.busy()) return true;                  // stays over while we drive the app's list
        if (byId(m, "BerichtDetailPage") != null || byId(m, "NewBerichtPage") != null) return false;
        if (byId(act.getWindow().getDecorView(), "NewBerichtPage") != null) return false;     // writing one (over everything)
        return byId(m, "BerichtenPage") != null || byId(m, "MappenPage") != null;
    }

    @Override CharSequence title() {
        Folder f = folder();
        return f != null ? f.name : "Postvak IN";
    }

    private final Chevron chevron = new Chevron();

    @Override android.graphics.drawable.Drawable titleEnd() { return chevron; }

    /** The dropdown arrow after the title: a chevron in a light circle that turns when the list opens. */
    private final class Chevron extends android.graphics.drawable.Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();
        private float angle;                 // 0 = down, 180 = up
        private ValueAnimator anim;

        Chevron() {
            fill.setColor(0x38FFFFFF);
            line.setColor(0xFFFFFFFF);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
        }

        void turn(boolean open) {
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(angle, open ? 180f : 0f);
            anim.setDuration(220);
            anim.setInterpolator(new android.view.animation.DecelerateInterpolator());
            anim.addUpdateListener(a -> { angle = (float) a.getAnimatedValue(); invalidateSelf(); });
            anim.start();
        }

        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            float cx = b.exactCenterX(), cy = b.exactCenterY(), r = Math.min(b.width(), b.height()) / 2f;
            c.drawCircle(cx, cy, r, fill);
            line.setStrokeWidth(px(2.2f));
            float w = r * 0.42f, h = r * 0.22f;
            path.reset();
            path.moveTo(cx - w, cy - h);
            path.lineTo(cx, cy + h);
            path.lineTo(cx + w, cy - h);
            c.save();
            c.rotate(angle, cx, cy);
            c.drawPath(path, line);
            c.restore();
        }

        @Override public int getIntrinsicWidth() { return px(26); }
        @Override public int getIntrinsicHeight() { return px(26); }
        @Override public void setAlpha(int a) { line.setAlpha(a); }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { line.setColorFilter(f); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    @Override void onTitleClick() { showFolders(); }

    @Override boolean onBack() {
        if (popup != null && popup.isShowing()) { popup.dismiss(); return true; }
        if (!selected.isEmpty()) { selected.clear(); render(); return true; }
        if (!query.isEmpty()) { search.setText(""); hideKeyboard(); return true; }
        if (filter != 0) { setFilter(0); return true; }
        if (folderId != 1) { setFolder(1); return true; }
        return false;
    }

    @Override void onShow() {
        if (all.isEmpty()) loadCached();
        reload(false);
    }

    @Override void onHide() {
        if (popup != null) popup.dismiss();
        flushDelete();
    }

    @Override void onInsets(int bottom) {
        if (list != null) list.setPadding(0, 0, 0, bottom + px(88));
        if (fab != null) ((FrameLayout.LayoutParams) fab.getLayoutParams()).bottomMargin = bottom + px(16);
        if (snackBar != null) ((FrameLayout.LayoutParams) snackBar.getLayoutParams()).bottomMargin = bottom + px(84);
        cover.requestLayout();
    }

    // ---------------------------------------------------------------- views

    @Override void build() {
        FrameLayout root = new FrameLayout(ctx);
        root.setBackgroundColor(cBg);
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));

        // search
        LinearLayout sb = new LinearLayout(ctx);
        sb.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(cCard);
        sbg.setCornerRadius(px(22));
        sb.setBackground(sbg);
        sb.setPadding(px(14), 0, px(6), 0);
        TextView mag = text("\uf002", 15, faRegular, cSub);
        sb.addView(mag);
        search = new EditText(ctx);
        search.setBackground(null);
        search.setSingleLine(true);
        Scale.text(search, 15);
        search.setTypeface(sans);
        search.setTextColor(cText);
        search.setHintTextColor(cSub);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setPadding(px(10), px(10), px(6), px(10));
        search.setText(query);
        sb.addView(search, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView clear = text("\uf00d", 15, faRegular, cSub);
        clear.setPadding(px(10), px(10), px(10), px(10));
        clear.setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
        clear.setOnClickListener(v -> { search.setText(""); hideKeyboard(); });
        sb.addView(clear);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) {
                clear.setVisibility(e.length() == 0 ? View.GONE : View.VISIBLE);
                main.removeCallbacks(runSearch);
                main.postDelayed(runSearch, e.length() == 0 ? 0 : 450);
            }
        });
        search.setOnEditorActionListener((v, id, ev) -> { main.removeCallbacks(runSearch); runSearch.run(); hideKeyboard(); return true; });
        clear.setContentDescription("Zoekopdracht wissen");
        sb.setMinimumHeight(px(44));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(px(12), px(10), px(12), px(4));
        col.addView(sb, slp);
        searchBox = sb;
        selBar = new LinearLayout(ctx);
        selBar.setGravity(Gravity.CENTER_VERTICAL);
        selBar.setPadding(px(4), 0, px(4), 0);
        GradientDrawable selBg = new GradientDrawable();
        selBg.setColor(MenuViews.withAlpha(cAccent, dark ? 0.22f : 0.12f));
        selBg.setCornerRadius(px(22));
        selBar.setBackground(selBg);
        selBar.setMinimumHeight(px(44));
        TextView selClose = selIcon("\uf00d", "Selectie opheffen");
        selClose.setOnClickListener(v -> { selected.clear(); render(); });
        selBar.addView(selClose);
        selCount = text("", 15, sansSemi, cText);
        selBar.addView(selCount, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView sRead = selIcon("\uf2b6", "Markeer als gelezen"), sUnread = selIcon("\uf0e0", "Markeer als ongelezen"),
            sMove = selIcon("\uf07b", "Verplaatsen"), sDel = selIcon("\uf2ed", "Verwijderen");
        sRead.setOnClickListener(v -> bulkRead(true));
        sUnread.setOnClickListener(v -> bulkRead(false));
        sMove.setOnClickListener(v -> chooseFolder());
        sDel.setOnClickListener(v -> bulkDelete());
        selBar.addView(sRead);
        selBar.addView(sUnread);
        selBar.addView(sMove);
        selBar.addView(sDel);
        selBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(-1, -2);
        sblp.setMargins(px(12), px(10), px(12), px(4));
        col.addView(selBar, sblp);

        // filters
        HorizontalScrollView hs = new HorizontalScrollView(ctx);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(ctx);
        row.setPadding(px(12), px(6), px(12), px(8));
        chips = new TextView[FILTERS.length];
        for (int i = 0; i < FILTERS.length; i++) {
            final int k = i;
            chips[i] = chip(FILTERS[i]);
            chips[i].setOnClickListener(v -> { MenuViews.tick(v); setFilter(filter == k && k != 0 ? 0 : k); });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
            clp.rightMargin = px(8);
            row.addView(chips[i], clp);
        }
        hs.addView(row);
        col.addView(hs);
        View line = new View(ctx);
        line.setBackgroundColor(cLine);
        col.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, px(0.7f))));

        // the list
        list = new SwipeList(ctx);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setClipToPadding(false);
        footer = text("", 13, sans, cSub);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(px(16), px(18), px(16), px(18));
        list.addFooterView(footer, null, false);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> { if (pos < shown.size()) tapRow(shown.get(pos)); });
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos >= shown.size() || shown.get(pos).header) return false;
            MenuViews.tick(v);
            select(shown.get(pos));
            return true;
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) { if (s != SCROLL_STATE_IDLE) hideKeyboard(); }
            @Override public void onScroll(AbsListView v, int first, int count, int n) {
                if (first + count >= n - 4) more();
            }
        });
        FrameLayout lf = new FrameLayout(ctx);
        lf.addView(refreshable(list, () -> reload(false)), new FrameLayout.LayoutParams(-1, -1));
        skel = skeleton(9);
        skel.setVisibility(View.GONE);
        lf.addView(skel, new FrameLayout.LayoutParams(-1, -1));
        col.addView(lf, new LinearLayout.LayoutParams(-1, 0, 1f));

        // "Nieuw bericht"
        fab = text("\uf067   Nieuw bericht", 15, sansSemi, cOnAccent);
        android.text.SpannableString fs = new android.text.SpannableString("\uf067   Nieuw bericht");
        fs.setSpan(new TypefaceSpan2(faSolid), 0, 1, 0);
        fab.setText(fs);
        fab.setGravity(Gravity.CENTER);
        fab.setPadding(px(20), 0, px(22), 0);
        GradientDrawable fbg = new GradientDrawable();
        fbg.setColor(cAccent);
        fbg.setCornerRadius(px(28));
        fab.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF), fbg, null));
        fab.setElevation(px(6));
        fab.setOnClickListener(v -> compose());
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(-2, px(56), Gravity.BOTTOM | Gravity.END);
        flp.setMargins(0, 0, px(16), px(16));
        root.addView(fab, flp);

        // "Bericht verwijderd · Ongedaan maken"
        snackBar = new LinearLayout(ctx);
        snackBar.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable kbg = new GradientDrawable();
        kbg.setColor(dark ? 0xFFE8E8EC : 0xFF2A2B31);
        kbg.setCornerRadius(px(10));
        snackBar.setBackground(kbg);
        snackBar.setPadding(px(16), 0, px(8), 0);
        snackBar.setElevation(px(8));
        snack = text("Bericht verwijderd", 14, sans, dark ? 0xFF15171C : 0xFFFFFFFF);
        snackBar.addView(snack, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView undo = text("Ongedaan maken", 14, sansSemi, dark ? MenuViews.ACCENT : MenuViews.ACCENT_DARK);
        undo.setPadding(px(12), px(14), px(12), px(14));
        undo.setOnClickListener(v -> undoDelete());
        snackBar.addView(undo);
        snackBar.setVisibility(View.GONE);
        snackBar.setClickable(true);                         // taps on it never reach the list below
        FrameLayout.LayoutParams klp = new FrameLayout.LayoutParams(-1, px(48), Gravity.BOTTOM);
        klp.setMargins(px(12), 0, px(12), px(84));
        root.addView(snackBar, klp);

        cover.addView(root, new FrameLayout.LayoutParams(-1, -1));
        syncChips();
        render();
        if (bottomInset >= 0) onInsets(bottomInset);
    }

    /** Spans with a typeface (TypefaceSpan(Typeface) needs API 28; this one is ours). */
    private static final class TypefaceSpan2 extends android.text.style.MetricAffectingSpan {
        private final android.graphics.Typeface tf;
        TypefaceSpan2(android.graphics.Typeface tf) { this.tf = tf; }
        @Override public void updateDrawState(android.text.TextPaint p) { p.setTypeface(tf); }
        @Override public void updateMeasureState(android.text.TextPaint p) { p.setTypeface(tf); }
    }

    private final Runnable runSearch = () -> {
        String q = search == null ? "" : search.getText().toString().trim();
        if (q.equals(query)) return;
        query = q;
        reload(true);
    };

    private void syncChips() {
        if (chips == null) return;
        for (int i = 0; i < chips.length; i++) setChip(chips[i], i == filter);
    }

    private void setFilter(int f) {
        filter = f;
        syncChips();
        // Ongelezen asks the server; attachments and priority filter what's loaded (and load more)
        reload(true);
    }

    private void setFolder(int id) {
        if (id == folderId) return;
        flushDelete();
        folderId = id;
        if (search != null && !query.isEmpty()) { query = ""; search.setText(""); }
        reload(true);
        cover.requestLayout();
    }

    Folder folder() {
        for (Folder f : folders) if (f.id == folderId) return f;
        return null;
    }

    // ---------------------------------------------------------------- data

    private void loadCached() {
        JSONObject c = Store.read(ctx, CACHE);
        parseFolders(c.optJSONArray("folders"));
        JSONObject l = c.optJSONObject("lists");
        JSONObject mine = l == null ? null : l.optJSONObject(listKey());
        if (mine != null) {
            all.clear();
            JSONArray items = mine.optJSONArray("items");
            for (int i = 0; items != null && i < items.length(); i++) { Msg m = parseMsg(items.optJSONObject(i)); if (m != null) { m.index = i; all.add(m); } }
            total = mine.optInt("total", -1);
            fetchedAt = mine.optLong("t");
        }
        render();
    }

    private String listKey() { return folderId + "|" + (filter == 1 ? "o" : "a") + "|" + query; }

    /** What you did while a list was being asked for: that answer may be from before it. By message id. */
    private static final class Did { int during; Boolean read; boolean gone; }
    private final Map<Integer, Did> did = new HashMap<>();

    private Did did(Msg m) {
        Did d = did.computeIfAbsent(m.id, k -> new Did());
        d.during = loadId;
        return d;
    }

    private void gone(List<Msg> ms) { if (loading) for (Msg m : ms) did(m).gone = true; }

    /** The answer of list request id, with what you did meanwhile. */
    private void keepUp(int id, List<Msg> ms, int fid) {
        did.values().removeIf(d -> d.during < id);
        Folder f = null;
        for (Folder x : folders) if (x.id == fid) f = x;
        for (java.util.Iterator<Msg> it = ms.iterator(); it.hasNext(); ) {
            Msg m = it.next();
            Did d = did.get(m.id);
            if (d == null) continue;
            if (d.gone) { it.remove(); continue; }
            if (d.read != null && d.read != m.read) {
                m.read = d.read;
                if (f != null) f.unread = Math.max(0, f.unread + (d.read ? -1 : 1));
            }
        }
    }

    /** The first page again (fresh = start empty, e.g. another folder or filter). */
    private void reload(boolean fresh) {
        final int id = ++loadId;
        if (fresh) { all.clear(); total = -1; loadCached(); }
        loading = true;
        failed = false;
        render();
        final String key = listKey();
        final int fid = folderId, flt = filter;
        final String q = query;
        final Context app = ctx.getApplicationContext();
        final Folder known = folder();
        IO.execute(() -> {
            List<Folder> fs = null;
            List<Msg> ms = null;
            int tot = -1;
            String err = null;
            try {
                Accounts.Session s = Accounts.require(app);
                // the folder's address is nearly always the one we know: ask for its messages at the same time
                java.util.concurrent.FutureTask<JSONObject> early = null;
                if (known != null) {
                    final String url = listUrl(known, 0, flt, q);
                    early = new java.util.concurrent.FutureTask<>(() -> s.getPath(url));
                    new Thread(early, "mm-berichten").start();
                }
                JSONObject fj = s.getPath("/api/berichten/mappen/alle");
                fs = foldersFrom(fj.optJSONArray("items"));
                Folder f = null;
                for (Folder x : fs) if (x.id == fid) f = x;
                if (f == null) throw new Exception("no folder " + fid);
                JSONObject lj;
                if (early != null && known.href.equals(f.href)) {
                    try { lj = early.get(); }
                    catch (java.util.concurrent.ExecutionException e) { throw e.getCause(); }
                } else lj = s.getPath(listUrl(f, 0, flt, q));
                ms = new ArrayList<>();
                JSONArray items = lj.optJSONArray("items");
                for (int i = 0; items != null && i < items.length(); i++) { Msg m = parseMsg(items.optJSONObject(i)); if (m != null) { m.index = i; ms.add(m); } }
                tot = lj.optInt("totalCount", -1);
                // remember for next time / offline
                JSONObject c = Store.read(app, CACHE);
                c.put("folders", fj.optJSONArray("items"));
                JSONObject lists = c.optJSONObject("lists");
                if (lists == null) { lists = new JSONObject(); c.put("lists", lists); }
                JSONObject mine = new JSONObject();
                mine.put("items", items);
                mine.put("total", tot);
                mine.put("t", System.currentTimeMillis());
                lists.put(key, mine);
                if (lists.length() > 30) {                       // only a few recent lists
                    String oldest = null; long ot = Long.MAX_VALUE;
                    for (java.util.Iterator<String> it = lists.keys(); it.hasNext(); ) { String k = it.next(); long t = lists.optJSONObject(k).optLong("t"); if (t < ot) { ot = t; oldest = k; } }
                    if (oldest != null) lists.remove(oldest);
                }
                Store.write(app, CACHE, c);
            } catch (Throwable t) {
                err = String.valueOf(t.getMessage());
                failed("berichten", t);
            }
            final List<Folder> ffs = fs;
            final List<Msg> fms = ms;
            final int ftot = tot;
            final boolean bad = err != null;
            main.post(() -> {
                if (id != loadId) return;
                loading = false;
                failed = bad;
                if (ffs != null) { folders.clear(); folders.addAll(ffs); }
                if (fms != null) keepUp(id, fms, fid);
                if (fms != null) { all.clear(); all.addAll(fms); total = ftot; fetchedAt = System.currentTimeMillis(); }
                render();
                refreshDone(!bad);
                moreIfFiltered();
            });
        });
    }

    /** The next page (scrolling down, or a client-side filter that found too little). */
    private void more() {
        if (loading || failed || total < 0 || all.size() >= total) return;
        final int id = loadId;
        loading = true;
        render();
        final int skip = Math.max(0, all.size() - (pendingDelete != null && !pendingPermanent ? pendingDelete.size() : 0)), fid = folderId, flt = filter;
        final String q = query;
        final Folder f = folder();
        if (f == null) { loading = false; return; }
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            List<Msg> ms = new ArrayList<>();
            boolean bad = false;
            try {
                Accounts.Session s = Accounts.require(app);
                JSONArray items = s.getPath(listUrl(f, skip, flt, q)).optJSONArray("items");
                for (int i = 0; items != null && i < items.length(); i++) { Msg m = parseMsg(items.optJSONObject(i)); if (m != null) { m.index = skip + i; ms.add(m); } }
            } catch (Throwable t) { bad = true; failed("berichten more", t); }
            final boolean fb = bad;
            main.post(() -> {
                if (id != loadId || fid != folderId) return;
                loading = false;
                failed = fb;
                if (ms.isEmpty() && !fb) total = all.size();
                all.addAll(ms);
                render();
                moreIfFiltered();
            });
        });
    }

    private int autoPages;

    /** Attachments / priority: keep loading until there's a screen full (or 8 pages). */
    private void moreIfFiltered() {
        if (filter < 2) { autoPages = 0; return; }
        if (shown.size() < 15 && total > all.size() && autoPages < 8) { autoPages++; more(); } else autoPages = 0;
    }

    private static String listUrl(Folder f, int skip, int flt, String q) throws Exception {
        String u = f.href + (f.href.contains("?") ? "&" : "?") + "top=" + PAGE + "&skip=" + skip;
        if (!q.isEmpty()) u += "&trefwoorden=" + java.net.URLEncoder.encode(q, "UTF-8");
        if (flt == 1) u += "&gelezenStatus=Ongelezen";
        return u;
    }

    private void parseFolders(JSONArray a) {
        if (a == null) return;
        folders.clear();
        folders.addAll(foldersFrom(a));
    }

    /** Folders in tree order (system folders first), with their depth. */
    private static List<Folder> foldersFrom(JSONArray a) {
        Map<Integer, List<Folder>> kids = new HashMap<>();
        List<Folder> flat = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject j = a.optJSONObject(i);
            if (j == null) continue;
            Folder f = new Folder();
            f.id = j.optInt("id");
            f.name = j.optString("naam");
            f.parent = j.optInt("bovenliggendeId", 0);
            f.unread = j.optInt("aantalOngelezen", 0);
            f.href = href(j.optJSONObject("links"), "berichten");
            if (f.href == null) continue;
            flat.add(f);
            kids.computeIfAbsent(f.parent, k -> new ArrayList<>()).add(f);
        }
        java.util.Set<Integer> ids = new java.util.HashSet<>();
        for (Folder f : flat) ids.add(f.id);
        List<Folder> out = new ArrayList<>();
        for (Folder f : flat) if (!ids.contains(f.parent)) walk(f, 0, kids, out);
        return out;
    }

    private static void walk(Folder f, int depth, Map<Integer, List<Folder>> kids, List<Folder> out) {
        f.depth = depth;
        out.add(f);
        List<Folder> k = kids.get(f.id);
        if (k != null && depth < 6) for (Folder c : k) walk(c, depth + 1, kids, out);
    }

    static String href(JSONObject links, String rel) {
        if (links == null) return null;
        JSONObject l = links.optJSONObject(rel);
        return l == null ? null : l.optString("href", null);
    }

    private static Msg parseMsg(JSONObject j) {
        if (j == null) return null;
        Msg m = new Msg();
        m.id = j.optInt("id");
        m.mapId = j.optInt("mapId");
        m.subjectRaw = j.optString("onderwerp", "");
        m.subject = unescape(m.subjectRaw);
        JSONObject af = j.optJSONObject("afzender");
        m.from = unescape(af == null ? "" : af.optString("naam", ""));
        JSONArray to = j.optJSONArray("ontvangers");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; to != null && i < to.length() && i < 4; i++) {
            JSONObject o = to.optJSONObject(i);
            if (o == null) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(unescape(o.optString("weergavenaam", o.optString("naam", ""))));
        }
        if (to != null && to.length() > 4) sb.append(" +").append(to.length() - 4);
        m.to = sb.toString();
        m.sent = Accounts.parseDate(j.optString("verzondenOp", ""));
        m.read = j.optBoolean("isGelezen", true);
        m.attachments = j.optBoolean("heeftBijlagen");
        m.priority = j.optBoolean("heeftPrioriteit");
        m.self = href(j.optJSONObject("links"), "self");
        return m;
    }

    /** "Grieks &amp; Latijn" -> "Grieks & Latijn". */
    static String unescape(String s) {
        if (s == null || s.indexOf('&') < 0) return s;
        return android.text.Html.fromHtml(s, android.text.Html.FROM_HTML_MODE_LEGACY).toString();
    }

    private void render() {
        if (adapter == null) return;
        shown.clear();
        // threads: replies with the same subject together, under the newest one
        List<Msg> visible = new ArrayList<>();
        // a subject that different people started on their own ("Toets") isn't one conversation: then per person
        Map<String, java.util.Set<String>> starters = new HashMap<>();
        boolean sent = isSent();
        for (Msg m : all) {
            if (isPending(m)) continue;
            if (filter == 2 && !m.attachments) continue;
            if (filter == 3 && !m.priority) continue;
            visible.add(m);
            if (!isReply(m.subject)) starters.computeIfAbsent(threadKey(m.subject), k -> new java.util.HashSet<>()).add(sent ? m.to : m.from);
        }
        threads.clear();
        for (Msg m : visible) {
            String k = threadKey(m.subject);
            java.util.Set<String> who = starters.get(k);
            m.key = k.isEmpty() ? "#" + m.id : who != null && who.size() > 1 ? k + "\n" + (sent ? m.to : m.from) : k;
            m.threadCount = 0; m.header = false; m.inThread = false;
            threads.computeIfAbsent(m.key, x -> new ArrayList<>()).add(m);
        }
        for (Map.Entry<String, List<Msg>> e : threads.entrySet()) {
            List<Msg> g = e.getValue();
            if (g.size() == 1) { shown.add(g.get(0)); continue; }
            if (openThreads.contains(e.getKey())) {
                Msg h = new Msg();                                  // the header of an open thread
                Msg newest = g.get(0);
                h.id = -newest.id; h.header = true; h.key = e.getKey(); h.threadCount = g.size();
                h.subject = newest.subject; h.from = newest.from; h.to = newest.to; h.sent = newest.sent; h.read = true;
                shown.add(h);
                for (Msg m : g) { m.inThread = true; shown.add(m); }
            } else {
                Msg newest = g.get(0);
                newest.threadCount = g.size();
                boolean anyUnread = false;
                for (Msg m : g) if (!m.read) anyUnread = true;
                shown.add(newest);
                if (anyUnread && newest.read) newest.threadCount = -g.size();        // negative: unread inside
            }
        }
        if (searchBox != null) {
            boolean sel = !selected.isEmpty();
            searchBox.setVisibility(sel ? View.GONE : View.VISIBLE);
            selBar.setVisibility(sel ? View.VISIBLE : View.GONE);
            selCount.setText(selected.size() + " geselecteerd");
        }
        adapter.notifyDataSetChanged();
        String note;
        if (skel != null) skel.setVisibility(loading && shown.isEmpty() ? View.VISIBLE : View.GONE);
        setOffline(failed && fetchedAt > 0, fetchedAt);
        if (loading) note = shown.isEmpty() ? "" : "Laden…";
        else if (failed && shown.isEmpty()) note = problem;
        else if (failed) note = "";
        else if (shown.isEmpty()) note = !query.isEmpty() ? "Niets gevonden voor “" + query + "”" : filter == 1 ? "Geen ongelezen berichten" : "Geen berichten";
        else if (total >= 0 && all.size() >= total) note = "";
        else note = filter >= 2 ? "Verder zoeken…" : "";
        footer.setText(note);
        footer.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
        if (search != null) {
            Folder f = folder();
            search.setHint("Zoeken in " + (f != null ? f.name : "Postvak IN"));
        }
    }

    // ---------------------------------------------------------------- actions

    private boolean isSent() {
        Folder f = folder();
        return f != null && (f.id == 2 || f.name.toLowerCase(Locale.ROOT).startsWith("verzonden"));
    }

    /** The messages a row stands for: a closed conversation is all of them. */
    private List<Msg> behind(Msg m) {
        if (m.header) {                                                     // the line above an open conversation
            List<Msg> open = threads.get(m.key);
            return open == null ? new ArrayList<>() : new ArrayList<>(open);
        }
        List<Msg> g = m.threadCount != 0 && !openThreads.contains(m.key) ? threads.get(m.key) : null;
        return g == null ? java.util.Collections.singletonList(m) : new ArrayList<>(g);
    }

    private static boolean anyUnread(List<Msg> ms) {
        for (Msg m : ms) if (!m.read) return true;
        return false;
    }

    /** Swiped right. A closed conversation with something unread: all of it read; else only its newest unread. */
    private void swipeRead(Msg m) {
        List<Msg> ms = behind(m);
        if (ms.isEmpty()) return;
        if (ms.size() > 1 && anyUnread(ms)) { for (Msg x : ms) if (!x.read) toggleRead(x); }
        else toggleRead(ms.get(0));
    }

    private void toggleRead(Msg m) {
        m.read = !m.read;
        Folder f = folder();
        final int fid = folderId;
        if (f != null) f.unread = Math.max(0, f.unread + (m.read ? -1 : 1));
        if (loading) did(m).read = m.read;
        render();
        final boolean read = m.read;
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            try {
                Accounts.Session s = Accounts.require(app);
                if (m.self == null) throw new Exception("no link");
                int code = s.send("PUT", m.self, new JSONObject().put("isGelezen", read).put("mapId", m.mapId).toString());
                if (code / 100 != 2) throw new Accounts.HttpError(code, null);
            } catch (Throwable t) {
                failed("berichten read", t);
                main.post(() -> {
                    did.remove(m.id);
                    m.read = !read;
                    for (Msg x : all) if (x.id == m.id) x.read = !read;           // (refreshed meanwhile: another object)
                    for (Folder x : folders) if (x.id == fid) x.unread = Math.max(0, x.unread + (read ? 1 : -1));
                    render();
                    toast("Dat lukte niet: " + problem);
                });
            }
        });
    }

    /** Is the folder Verwijderde items (or inside it)? There deleting is for good. */
    private boolean inTrash() {
        for (Folder f = folder(); f != null; ) {
            if (f.id == 3) return true;
            Folder up = null;
            for (Folder x : folders) if (x.id == f.parent) up = x;
            f = up;
        }
        return false;
    }

    /**
     * Swiped left. As in the app: moved to Verwijderde items right away ("Ongedaan maken"
     * moves it back); only in Verwijderde items itself it's deleted for good, and that waits
     * until "Ongedaan maken" is gone (4 s).
     */
    private void delete(Msg row) {
        flushDelete();
        boolean permanent = inTrash();
        List<Msg> ms = behind(row);
        if (ms.isEmpty()) { render(); return; }
        if (permanent && ms.size() > 1) { render(); deleteForGood(ms); return; }     // a whole conversation, for good: ask first
        pendingDelete = ms;
        pendingPermanent = permanent;
        glide(null, row.header ? row.key : null, this::render);
        snack.setText(permanent ? "Definitief verwijderd" : ms.size() > 1 ? ms.size() + " berichten naar Verwijderde items" : "Naar Verwijderde items");
        snackBar.setVisibility(View.VISIBLE);
        snackBar.setAlpha(0f);
        snackBar.animate().alpha(1f).setDuration(150).start();
        main.removeCallbacks(flush);
        main.postDelayed(flush, 4000);
        if (!permanent) move(ms, 3, () -> main.post(() -> { toast("Verwijderen lukte niet: " + problem); putBack(ms); }));
    }

    private boolean pendingPermanent;

    /** Swiped away, still to be undone (by id: a refresh meanwhile brings new objects). */
    private boolean isPending(Msg m) {
        if (pendingDelete != null) for (Msg x : pendingDelete) if (x.id == m.id) return true;
        return false;
    }

    private boolean inList(List<Msg> ms) {
        for (Msg x : ms) if (all.stream().noneMatch(m -> m.id == x.id)) return false;
        return true;
    }
    private final Runnable flush = this::flushDelete;

    /** The move to Verwijderde items failed: show it again, nothing else to do. */
    private void putBack(List<Msg> ms) {
        if (pendingDelete != ms) { if (!inList(ms)) reload(false); return; }
        main.removeCallbacks(flush);
        pendingDelete = null;
        snackBar.setVisibility(View.GONE);
        render();
    }

    private void undoDelete() {
        main.removeCallbacks(flush);
        List<Msg> ms = pendingDelete;
        boolean moved = !pendingPermanent;
        pendingDelete = null;
        snackBar.setVisibility(View.GONE);
        glide(null, null, this::render);
        if (ms == null || !moved) return;
        move(ms, 0, () -> main.post(() -> { toast("Terugzetten lukte niet: kijk in Verwijderde items"); reload(false); }));
        if (!inList(ms)) reload(false);          // refreshed meanwhile: get them back in the list (after the move: one at a time)
    }

    /** The undo time is over: off the list for good (and, in Verwijderde items, deleted). */
    private void flushDelete() {
        main.removeCallbacks(flush);
        if (snackBar != null) snackBar.setVisibility(View.GONE);
        final List<Msg> ms = pendingDelete;
        if (ms == null) return;
        final boolean permanent = pendingPermanent;
        pendingDelete = null;
        gone(ms);
        for (Msg x : ms) if (all.removeIf(m -> m.id == x.id) && total > 0) total--;
        render();
        if (!permanent) return;                          // already moved to Verwijderde items
        final Msg m = ms.get(0);                         // (for good is one at a time here)
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            try {
                Accounts.Session s = Accounts.require(app);
                if (m.self == null) throw new Exception("no link");
                int code = s.send("DELETE", m.self, null);
                if (code / 100 != 2) throw new Accounts.HttpError(code, null);
            } catch (Throwable t) {
                failed("berichten delete", t);
                main.post(() -> { toast("Verwijderen lukte niet: " + problem); reload(false); });
            }
        });
    }

    /** Move messages to another folder, 0: back to where each was (as the app does: PATCH /api/berichten/berichten). */
    private void move(List<Msg> ms, int mapId, Runnable onFail) {
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            try {
                Accounts.Session s = Accounts.require(app);
                for (Msg m : ms) {                              // one at a time, as the app does
                    JSONObject op = new JSONObject().put("op", "replace").put("path", "/MapId").put("value", mapId == 0 ? m.mapId : mapId);
                    JSONObject one = new JSONObject().put("berichtId", m.id).put("operations", new JSONArray().put(op));
                    int code = s.send("PATCH", "/api/berichten/berichten", new JSONObject().put("berichten", new JSONArray().put(one)).toString());
                    if (code / 100 != 2) throw new Accounts.HttpError(code, null);
                }
            } catch (Throwable t) {
                failed("berichten move", t);
                onFail.run();
            }
        });
    }

    // ---------------------------------------------------------------- threads and selecting

    private void tapRow(Msg m) {
        if (m.header) { collapse(m.key); return; }
        if (!selected.isEmpty()) { select(m); return; }
        if (m.threadCount != 0 && !openThreads.contains(m.key)) {
            openThreads.add(m.key);
            MenuViews.tick(list);
            animKey = m.key; animAt = SystemClock.uptimeMillis();
            glide(m.key, null, this::render);
            return;
        }
        open(m);
    }

    // ---------------------------------------------------------------- opening / closing animation

    private String animKey;                  // the conversation that just opened or closed (its arrow turns)
    private long animAt;

    private void collapse(String key) {
        MenuViews.tick(list);
        animKey = key; animAt = SystemClock.uptimeMillis();
        glide(null, key, () -> { openThreads.remove(key); render(); });
    }

    /**
     * Change the list and let every row glide from where it was to its new place. Opening a
     * conversation: the rows below move down and uncover its messages (a picture of them moves
     * along behind, for the ones that end up below the screen). Closing one (leaving): a picture
     * of its messages stays behind the rows, which move up over it.
     */
    private void glide(String opening, String leaving, Runnable change) {
        if (list == null || !list.isLaidOut() || list.getChildCount() == 0) { change.run(); return; }
        final Map<Integer, Integer> was = new HashMap<>();
        int top = Integer.MAX_VALUE, bottom = Integer.MIN_VALUE;
        int openedBottom = -1;
        final int bottomWas = list.getChildAt(list.getChildCount() - 1).getBottom();
        for (int i = 0; i < list.getChildCount(); i++) {
            if (!(list.getChildAt(i) instanceof Row)) continue;
            Row r = (Row) list.getChildAt(i);
            if (r.msg == null) continue;
            was.put(r.msg.id, r.getTop() + Math.round(r.getTranslationY()));
            if (opening != null && opening.equals(r.msg.key)) openedBottom = r.getBottom();
            if (leaving != null && leaving.equals(r.msg.key) && r.content.getTranslationX() == 0) {
                top = Math.min(top, r.getTop());
                bottom = Math.max(bottom, r.getBottom());
            }
        }
        list.dropGhost();
        top = Math.max(top, 0);
        bottom = Math.min(bottom, list.getHeight());
        if (opening != null && openedBottom >= 0 && openedBottom < list.getHeight()) list.keepGhost(null, openedBottom, list.getHeight());
        else if (leaving != null && bottom > top) list.keepGhost(leaving, top, bottom);
        change.run();
        final ViewTreeObserver.OnPreDrawListener[] once = new ViewTreeObserver.OnPreDrawListener[1];
        once[0] = () -> {
            list.getViewTreeObserver().removeOnPreDrawListener(once[0]);
            int shift = 0;                                   // how far the rows below move up
            for (int i = 0; i < list.getChildCount(); i++) {
                if (!(list.getChildAt(i) instanceof Row)) continue;
                Row r = (Row) list.getChildAt(i);
                Integer o = r.msg == null ? null : was.get(r.msg.id);
                if (o != null) shift = o - r.getTop();
            }
            int seen = 0;
            for (int i = 0; i < list.getChildCount(); i++) {
                if (!(list.getChildAt(i) instanceof Row)) continue;
                Row r = (Row) list.getChildAt(i);
                Integer o = r.msg == null ? null : was.get(r.msg.id);
                if (o != null) {
                    seen++;
                    if (o == r.getTop()) continue;
                    r.setTranslationY(o - r.getTop());
                } else if (seen > 0 && r.getTop() + shift >= bottomWas - 1) {
                    r.setTranslationY(shift);                // came into view at the bottom: moves up with the others
                } else {
                    r.setAlpha(0f);                          // new here: uncovered where it stands
                }
                r.animate().translationY(0).alpha(1f).setStartDelay(0).setDuration(GLIDE_MS).setInterpolator(GLIDE).start();
            }
            if (leaving != null) list.moveGhost(0, true);
            else if (shift < 0) list.moveGhost(-shift, false);
            else list.dropGhost();
            return true;
        };
        list.getViewTreeObserver().addOnPreDrawListener(once[0]);
        list.invalidate();
    }

    private static final int GLIDE_MS = 260;
    private static final android.view.animation.Interpolator GLIDE = new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f);

    /** Select or unselect; a closed thread goes as a whole. */
    private void select(Msg m) {
        List<Msg> what = behind(m);
        boolean on = !selected.contains(m.id);
        for (Msg x : what) { if (on) selected.add(x.id); else selected.remove(x.id); }
        render();
    }

    private List<Msg> selectedMsgs() {
        List<Msg> out = new ArrayList<>();
        for (Msg m : all) if (selected.contains(m.id)) out.add(m);
        return out;
    }

    private TextView selIcon(String g, String desc) {
        TextView t = text(g, 17, faSolid, cAccent);
        t.setGravity(Gravity.CENTER);
        t.setContentDescription(desc);
        t.setBackground(ripple());
        t.setLayoutParams(new LinearLayout.LayoutParams(px(44), px(44)));
        return t;
    }

    private void bulkRead(boolean read) {
        for (Msg m : selectedMsgs()) if (m.read != read) toggleRead(m);
        selected.clear();
        render();
    }

    private void bulkDelete() {
        List<Msg> ms = selectedMsgs();
        if (ms.isEmpty()) return;
        if (!inTrash()) { bulkMove(ms, 3, "Naar Verwijderde items"); return; }
        deleteForGood(ms);
    }

    private void deleteForGood(List<Msg> ms) {
        new android.app.AlertDialog.Builder(act)
            .setTitle(ms.size() == 1 ? "Definitief verwijderen?" : ms.size() + " berichten definitief verwijderen?")
            .setMessage("Ze staan in Verwijderde items; dit kan niet ongedaan worden gemaakt.")
            .setNegativeButton("Annuleren", null)
            .setPositiveButton("Verwijderen", (d, w) -> {
                selected.clear();
                gone(ms);
                all.removeIf(m -> has(ms, m));
                render();
                final Context app = ctx.getApplicationContext();
                IO.execute(() -> {
                    int bad = 0;
                    try {
                        Accounts.Session s = Accounts.require(app);
                        for (Msg m : ms) {
                            try { if (m.self == null || s.send("DELETE", m.self, null) / 100 != 2) bad++; } catch (Throwable t) { bad++; }
                        }
                    } catch (Throwable t) { bad = ms.size(); failed("berichten delete", t); }
                    final int fb = bad;
                    main.post(() -> { if (fb > 0) { toast("Niet alles is verwijderd: " + problem); reload(false); } });
                });
            })
            .show();
    }

    /** By id: a refresh meanwhile brings new objects. */
    private static boolean has(List<Msg> ms, Msg m) {
        for (Msg x : ms) if (x.id == m.id) return true;
        return false;
    }

    private void chooseFolder() {
        List<Msg> ms = selectedMsgs();
        if (ms.isEmpty() || folders.isEmpty()) return;
        List<Folder> to = new ArrayList<>();
        for (Folder f : folders) if (f.id != folderId && f.id != 2) to.add(f);
        String[] names = new String[to.size()];
        for (int i = 0; i < to.size(); i++) names[i] = to.get(i).name;
        new android.app.AlertDialog.Builder(act).setTitle("Verplaatsen naar")
            .setItems(names, (d, i) -> bulkMove(ms, to.get(i).id, "Naar " + to.get(i).name))
            .setNegativeButton("Annuleren", null).show();
    }

    /** Several messages to another folder at once (one PATCH, as the app does). */
    private void bulkMove(List<Msg> ms, int mapId, String done) {
        selected.clear();
        gone(ms);
        all.removeIf(m -> has(ms, m));
        if (total > 0) total = Math.max(0, total - ms.size());
        render();
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            boolean ok = false;
            try {
                Accounts.Session s = Accounts.require(app);
                JSONArray list = new JSONArray();
                for (Msg m : ms) {
                    JSONObject op = new JSONObject().put("op", "replace").put("path", "/MapId").put("value", mapId);
                    list.put(new JSONObject().put("berichtId", m.id).put("operations", new JSONArray().put(op)));
                }
                ok = s.send("PATCH", "/api/berichten/berichten", new JSONObject().put("berichten", list).toString()) / 100 == 2;
            } catch (Throwable t) { failed("berichten bulk move", t); }
            final boolean fok = ok;
            main.post(() -> {
                if (fok) toast(done + " (" + ms.size() + ")");
                else { toast("Verplaatsen lukte niet: " + problem); reload(false); }
            });
        });
    }

    private void compose() {
        flushDelete();
        View b = byId(maui, "FloatingActionButton");
        if (b != null) { b.performClick(); return; }
        toast("Even geduld…");
    }

    private void open(Msg m) {
        flushDelete();
        hideKeyboard();
        if (opener != null && opener.busy()) return;
        Folder f = folder();
        if (f == null) return;
        opener = new MauiOpener(f.name, m);
        opener.start();
        if (!m.read) { m.read = true; f.unread = Math.max(0, f.unread - 1); render(); }   // the app marks it read
    }

    // ---------------------------------------------------------------- folder dropdown

    private void showFolders() {
        if (folders.isEmpty()) { toast("Mappen laden…"); return; }
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, px(6), 0, px(6));
        for (Folder f : folders) {
            LinearLayout r = new LinearLayout(ctx);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(px(16 + 16 * f.depth), px(12), px(16), px(12));
            r.setBackground(ripple());
            String icon = f.id == 1 ? "\uf01c" : f.id == 2 ? "\uf1d8" : f.id == 3 ? "\uf2ed" : "\uf07b";
            TextView ic = text(icon, 15, f.id == folderId ? faSolid : faRegular, f.id == folderId ? cAccent : cSub);
            ic.setGravity(Gravity.CENTER);
            r.addView(ic, new LinearLayout.LayoutParams(px(28), -2));
            TextView name = text(f.name, 15, f.id == folderId ? sansSemi : sans, f.id == folderId ? cAccent : cText);
            name.setPadding(px(10), 0, px(12), 0);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            r.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            if (f.unread > 0) {
                TextView n = text(String.valueOf(f.unread), 12, sansSemi, cOnAccent);
                n.setGravity(Gravity.CENTER);
                n.setPadding(px(7), px(2), px(7), px(2));
                n.setMinWidth(px(22));
                GradientDrawable g = new GradientDrawable();
                g.setColor(cAccent);
                g.setCornerRadius(px(11));
                n.setBackground(g);
                r.addView(n);
            }
            r.setOnClickListener(v -> { popup.dismiss(); MenuViews.tick(v); setFolder(f.id); });
            box.addView(r);
        }
        ScrollView sv = new ScrollView(ctx);
        sv.addView(box);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(dark ? 0xFF24252B : 0xFFFFFFFF);
        bg.setCornerRadius(px(12));
        sv.setBackground(bg);
        sv.setElevation(px(10));
        sv.setClipToOutline(true);
        int w = Math.min(px(320), cover.getWidth() - px(24));
        popup = new PopupWindow(sv, w, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setElevation(px(10));
        popup.setOutsideTouchable(true);
        int[] at = new int[2];
        cover.getLocationInWindow(at);
        int maxH = cover.getHeight() - px(24) - Math.max(0, bottomInset);
        sv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
        popup.setHeight(Math.min(maxH, sv.getMeasuredHeight()));
        popup.setOnDismissListener(() -> chevron.turn(false));
        popup.showAtLocation(cover, Gravity.TOP | Gravity.START, at[0] + px(12), at[1] + px(4));
        chevron.turn(true);
        sv.setPivotX(px(40));
        sv.setPivotY(0);
        sv.setAlpha(0f);
        sv.setScaleY(0.92f);
        sv.setTranslationY(-px(8));
        sv.animate().alpha(1f).scaleY(1f).translationY(0).setDuration(180)
            .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    // ---------------------------------------------------------------- rows

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return shown.get(i).id; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Row r = v instanceof Row ? (Row) v : new Row(ctx);
            r.bind(shown.get(i));
            return r;
        }
    }

    /** A message: what you see on top (content), what swiping shows below (actions). */
    final class Row extends FrameLayout {
        final LinearLayout content;
        final TextView dot, who, when, subject, icons, expand, leftAction, rightAction;
        Msg msg;

        Row(Context c) {
            super(c);
            setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            leftAction = text("", 18, faSolid, 0xFFFFFFFF);
            leftAction.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            leftAction.setPadding(px(24), 0, 0, 0);
            rightAction = text("\uf2ed", 18, faSolid, 0xFFFFFFFF);
            rightAction.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            rightAction.setPadding(0, 0, px(24), 0);
            addView(leftAction, new LayoutParams(-1, -1));
            addView(rightAction, new LayoutParams(-1, -1));
            content = new LinearLayout(c);
            content.setOrientation(LinearLayout.HORIZONTAL);
            content.setBackgroundColor(cBg);
            content.setPadding(0, px(12), px(16), px(12));
            dot = text("●", 10, sans, cAccent);
            dot.setGravity(Gravity.CENTER);
            content.addView(dot, new LinearLayout.LayoutParams(px(26), -1));
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout top = new LinearLayout(c);
            top.setGravity(Gravity.CENTER_VERTICAL);
            who = text("", 15, sans, cText);
            who.setSingleLine(true);
            who.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(who, new LinearLayout.LayoutParams(0, -2, 1f));
            when = text("", 12, sans, cSub);
            when.setPadding(px(10), 0, 0, 0);
            top.addView(when);
            // conversations: a small arrow that shows they open (down) / close (up)
            expand = text("\uf078", 15, faSolid, cSub);
            expand.setGravity(Gravity.CENTER | Gravity.END);
            top.addView(expand, new LinearLayout.LayoutParams(px(30), -2));
            col.addView(top);
            LinearLayout bottom = new LinearLayout(c);
            bottom.setGravity(Gravity.CENTER_VERTICAL);
            bottom.setPadding(0, px(5), 0, 0);
            subject = text("", 14, sans, cSub);
            subject.setSingleLine(true);
            subject.setEllipsize(TextUtils.TruncateAt.END);
            bottom.addView(subject, new LinearLayout.LayoutParams(0, -2, 1f));
            icons = text("", 13, faSolid, cSub);
            icons.setPadding(px(10), 0, 0, 0);
            icons.setLetterSpacing(0.3f);
            bottom.addView(icons);
            col.addView(bottom);
            content.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
            addView(content, new LayoutParams(-1, -2));
            View line = new View(c);
            line.setBackgroundColor(cLine);
            LayoutParams llp = new LayoutParams(-1, Math.max(1, px(0.7f)), Gravity.BOTTOM);
            llp.leftMargin = px(26);
            addView(line, llp);
            content.setForeground(ripple());
            content.setDuplicateParentStateEnabled(true);
        }

        void bind(Msg m) {
            msg = m;
            animate().cancel();
            setAlpha(1);
            setTranslationY(0);
            expand.animate().cancel();
            expand.setRotation(0);
            content.setTranslationX(0);
            setBackgroundColor(0);
            leftAction.setVisibility(INVISIBLE);
            rightAction.setVisibility(INVISIBLE);
            boolean sent = isSent();
            dot.setVisibility(m.read || sent ? INVISIBLE : VISIBLE);
            who.setText(sent ? (m.to.isEmpty() ? "(geen ontvanger)" : "Aan: " + m.to) : m.from);
            who.setTypeface(m.read || sent ? sans : sansSemi);
            who.setTextColor(cText);
            subject.setText(m.subject.isEmpty() ? "(geen onderwerp)" : m.subject);
            subject.setTypeface(m.read || sent ? sans : sansSemi);
            subject.setTextColor(m.read || sent ? cSub : cText);
            when.setText(when(m.sent));
            when.setTextColor(m.read || sent ? cSub : cAccent);
            String ic = (m.priority ? "\uf12a" : "") + (m.attachments ? "\uf0c6" : "");
            icons.setText(ic);
            icons.setTextColor(m.priority ? (dark ? GradeColors.RED_DARK : GradeColors.RED) : cSub);
            icons.setVisibility(ic.isEmpty() ? GONE : VISIBLE);
            // threads
            int n = Math.abs(m.threadCount);
            boolean thread = m.header || n > 1;
            expand.setVisibility(thread ? VISIBLE : GONE);
            expand.setText(m.header ? "\uf077" : "\uf078");          // chevron up (open) / down (closed)
            expand.setTextColor(m.header || m.threadCount < 0 ? cAccent : cSub);
            if (m.header) {
                who.setText((n) + " berichten in dit gesprek");
                who.setTypeface(sansSemi);
                who.setTextColor(cAccent);
                when.setText("");
                dot.setVisibility(INVISIBLE);
            } else if (n > 1) {
                who.setText(who.getText() + "  (" + n + ")");
                if (m.threadCount < 0) { dot.setVisibility(VISIBLE); who.setTypeface(sansSemi); }
            }
            content.setPadding(m.inThread ? px(14) : 0, px(m.header ? 8 : 12), px(16), px(m.header ? 8 : 12));
            // a conversation that just opened or closed: the arrow turns
            if (thread && m.key.equals(animKey) && SystemClock.uptimeMillis() - animAt < 200) {
                expand.setRotation(180);
                expand.animate().rotation(0).setDuration(GLIDE_MS).setInterpolator(GLIDE).start();
            }
            // selecting
            boolean sel = selected.contains(m.id);
            content.setBackgroundColor(sel ? Theme.mix(cBg, cAccent, dark ? 0.22f : 0.12f) : m.inThread ? cCard : cBg);
            if (!selected.isEmpty() && !m.header) {
                dot.setTypeface(sel ? faSolid : faRegular);
                dot.setText(sel ? "\uf058" : "\uf111");
                Scale.text(dot, 16);
                dot.setTextColor(sel ? cAccent : cSub);
                dot.setVisibility(VISIBLE);
            } else {
                dot.setTypeface(sans);
                dot.setText("\u25CF");
                Scale.text(dot, 10);
                dot.setTextColor(cAccent);
            }
            Float x = list == null ? null : list.sliding.get(m.id);       // being swiped: stays where it was
            if (x != null) drag(x);
        }

        /** While swiping: which action shows, and its colour. */
        void drag(float dx) {
            content.setTranslationX(dx);
            boolean right = dx > 0;
            leftAction.setVisibility(right ? VISIBLE : INVISIBLE);
            rightAction.setVisibility(right ? INVISIBLE : VISIBLE);
            leftAction.setText(!anyUnread(behind(msg)) ? "\uf0e0" : "\uf2b6");      // envelope (mark unread) / envelope-open (mark read)
            boolean past = Math.abs(dx) > getWidth() * 0.3f;
            int on = right ? cAccent : (dark ? 0xFFE5534B : 0xFFD32F2F);
            setBackgroundColor(past ? on : MenuViews.withAlpha(on, 0.55f));
        }
    }

    /** Today 14:05, gisteren, ma, 12 nov, 12 nov 2025. */
    static String when(long t) {
        if (t <= 0) return "";
        ZonedDateTime z = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault());
        LocalDate d = z.toLocalDate(), today = LocalDate.now();
        if (d.equals(today)) return String.format(Locale.ROOT, "%d:%02d", z.getHour(), z.getMinute());
        if (d.equals(today.minusDays(1))) return "gisteren";
        if (d.isAfter(today.minusDays(6))) return new String[] { "ma", "di", "wo", "do", "vr", "za", "zo" }[d.getDayOfWeek().getValue() - 1];
        String[] mon = { "jan", "feb", "mrt", "apr", "mei", "jun", "jul", "aug", "sep", "okt", "nov", "dec" };
        String s = d.getDayOfMonth() + " " + mon[d.getMonthValue() - 1];
        return d.getYear() == today.getYear() ? s : s + " " + d.getYear();
    }

    /** ListView with horizontal swipes on rows (right: read/unread, left: delete). */
    private final class SwipeList extends ListView {
        private final int slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        private float x0, y0;
        private int downId, swipeId;             // the message under the finger (0: none)
        private boolean swiping, vertical, flick;

        SwipeList(Context c) { super(c); }

        // the messages of a conversation that closes, drawn behind the rows while those move over it
        private android.graphics.Bitmap ghost;
        private int ghostTop;
        private final android.graphics.Paint ghostPaint = new android.graphics.Paint();
        private ValueAnimator ghostFade;

        /** key: only the rows of this conversation (null: all). */
        void keepGhost(String key, int top, int bottom) {
            try {
                ghost = android.graphics.Bitmap.createBitmap(getWidth(), bottom - top, android.graphics.Bitmap.Config.ARGB_8888);
                ghostTop = top;
                ghostPaint.setAlpha(255);
                android.graphics.Canvas c = new android.graphics.Canvas(ghost);
                for (int i = 0; i < getChildCount(); i++) {
                    View v = getChildAt(i);
                    if (!(v instanceof Row) || ((Row) v).msg == null || (key != null && !key.equals(((Row) v).msg.key))) continue;
                    c.save();
                    c.translate(0, v.getTop() - top);
                    v.draw(c);
                    c.restore();
                }
            } catch (Throwable t) { ghost = null; }              // (no memory: without it then)
        }

        /** The picture moves down over this distance with the rows, or stays and fades. */
        void moveGhost(int down, boolean fade) {
            if (ghost == null) return;
            final int from = ghostTop;
            ghostFade = ValueAnimator.ofFloat(0, 1);
            ghostFade.setDuration(GLIDE_MS);
            ghostFade.setInterpolator(GLIDE);
            ghostFade.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                if (fade) ghostPaint.setAlpha(Math.round(255 * (1 - f)));
                ghostTop = from + Math.round(down * f);
                invalidate();
            });
            ghostFade.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator a) { ghost = null; invalidate(); }
            });
            ghostFade.start();
        }

        void dropGhost() {
            if (ghostFade != null) { ghostFade.cancel(); ghostFade = null; }
            ghost = null;
        }

        @Override protected void dispatchDraw(android.graphics.Canvas c) {
            if (ghost != null) c.drawBitmap(ghost, 0, ghostTop, ghostPaint);     // (rows have their own background)
            super.dispatchDraw(c);
        }

        // Rows don't take touches themselves, so the list gets the whole gesture in onTouchEvent;
        // a child that does (none now) would send it through onInterceptTouchEvent first.
        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            if (watch(e)) return true;
            return super.onInterceptTouchEvent(e);
        }

        // Rows are followed by message, not by view: the list hands its views to other messages every
        // time it changes, also halfway a swipe (the one before it just went away).
        final Map<Integer, Float> sliding = new HashMap<>();       // message id -> how far its row is swiped
        private android.view.VelocityTracker speed;

        private void track(MotionEvent e) {
            if (e.getEventTime() == tracked && e.getActionMasked() != MotionEvent.ACTION_DOWN) return;     // (seen on its way in)
            tracked = e.getEventTime();
            speed.addMovement(e);
        }
        private long tracked;

        private Row rowOf(int id) {
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v instanceof Row && ((Row) v).msg != null && ((Row) v).msg.id == id) return (Row) v;
            }
            return null;
        }

        private Msg shownMsg(int id) {
            for (Msg x : shown) if (x.id == id) return x;
            return null;
        }

        /** The row you see at y (rows that are still gliding aren't where the list thinks). */
        private Row rowAt(float y) {
            for (int i = getChildCount() - 1; i >= 0; i--) {        // the later ones are drawn on top
                View v = getChildAt(i);
                float top = v.getTop() + v.getTranslationY();
                if (v instanceof Row && ((Row) v).msg != null && v.getAlpha() > 0.1f && y >= top && y < top + v.getHeight()) return (Row) v;
            }
            for (int i = 0; i < getChildCount(); i++) {              // a gap: the row that is on its way there
                View v = getChildAt(i);
                if (v instanceof Row && ((Row) v).msg != null && y >= v.getTop() && y < v.getBottom()) return (Row) v;
            }
            return null;
        }

        /** A tap goes to the message you saw there, too. */
        @Override public boolean performItemClick(View v, int pos, long id) {
            // not by a finger (TalkBack, a keyboard): just the row that was chosen
            if (SystemClock.uptimeMillis() - touchedAt > 600) return super.performItemClick(v, pos, id);
            for (int i = 0; downId != 0 && i < shown.size(); i++) if (shown.get(i).id == downId) {
                Row r = rowOf(downId);
                return super.performItemClick(r != null ? r : v, i + getHeaderViewsCount(), downId);
            }
            return downId == 0 && super.performItemClick(v, pos, id);
        }

        private void slide(int id, float dx) {
            sliding.put(id, dx);
            Row r = rowOf(id);
            if (r != null) r.drag(dx);
        }

        private long touchedAt;

        @Override public boolean onTouchEvent(MotionEvent e) {
            touchedAt = SystemClock.uptimeMillis();
            if (!swiping && watch(e) && e.getActionMasked() != MotionEvent.ACTION_UP) return true;
            if (!swiping) return super.onTouchEvent(e);
            track(e);
            float dx = e.getX() - x0;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    slide(swipeId, dx);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    swiping = false;
                    final int id = swipeId;
                    speed.computeCurrentVelocity(1000);
                    float v = speed.getXVelocity(), w = getWidth();
                    // far enough, or a quick flick; not when it goes back at the end
                    boolean brief = flick || (e.getEventTime() - e.getDownTime() < 250 && Math.abs(dx) > px(40));
                    boolean quick = brief || Math.abs(v) > px(500), same = brief || v * dx > 0;
                    boolean go = e.getActionMasked() == MotionEvent.ACTION_UP
                        && (quick ? same && Math.abs(dx) > px(16) : Math.abs(dx) > w * 0.3f);
                    if (go) MenuViews.tick(this);
                    if (go && dx > 0) settle(id, dx, 0, 180, this::doRead);
                    else if (go) settle(id, dx, -w, Math.max(90, Math.min(180, Math.round((w + dx) / Math.max(1f, Math.abs(v)) * 1000))), BerichtenPage.this::delete);
                    else settle(id, dx, 0, 180, null);
                    return true;
            }
            return true;
        }

        private void doRead(Msg m) { swipeRead(m); }

        /** Note where a touch starts; true once it turns into a sideways swipe on a row. */
        private boolean watch(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (speed == null) speed = android.view.VelocityTracker.obtain(); else speed.clear();
                    track(e);
                    x0 = e.getX(); y0 = e.getY(); swiping = false; vertical = false;
                    Row at = rowAt(y0);
                    downId = at == null ? 0 : at.msg.id;
                    swipeId = at == null || !selected.isEmpty() || sliding.containsKey(at.msg.id) ? 0 : at.msg.id;
                    return false;
                case MotionEvent.ACTION_MOVE:
                case MotionEvent.ACTION_UP:             // a very quick flick can come without a move: not a tap
                    if (swipeId == 0 || swiping || vertical) return false;
                    track(e);
                    float dx = e.getX() - x0, dy = e.getY() - y0;
                    if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) { vertical = true; return false; }   // scrolling
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        swiping = true;
                        x0 += dx > 0 ? slop : -slop;                        // (a flick is far along at its first move: all of that counts)
                        getParent().requestDisallowInterceptTouchEvent(true);
                        MotionEvent c = MotionEvent.obtain(e);              // the list forgets the tap it started
                        c.setAction(MotionEvent.ACTION_CANCEL);
                        super.onTouchEvent(c);
                        c.recycle();
                        flick = e.getActionMasked() == MotionEvent.ACTION_UP;
                        slide(swipeId, e.getX() - x0);
                        return true;
                    }
                    return false;
                default:
                    return false;
            }
        }

        private void settle(int id, float from, float to, int ms, java.util.function.Consumer<Msg> then) {
            ValueAnimator a = ValueAnimator.ofFloat(from, to);
            a.setDuration(ms);
            a.addUpdateListener(x -> slide(id, (float) x.getAnimatedValue()));
            a.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator an) {
                    sliding.remove(id);
                    Msg m = shownMsg(id);
                    Row r = rowOf(id);
                    if (r != null && (to == 0 || m == null)) r.bind(r.msg);
                    if (then != null && m != null) then.accept(m);
                }
            });
            a.start();
        }
    }

    // ---------------------------------------------------------------- opening in the app's own view

    /**
     * Opens a message in the app's own message view by driving the app's own pages under
     * ours: back to its folder list if it shows another folder, tap the folder, scroll its
     * list until the message is there and tap it. Gives up after 12 s.
     */
    private final class MauiOpener implements Runnable {
        final String folderName;
        final Msg msg;
        final long until = SystemClock.uptimeMillis() + 12000;
        int step, scrolls, sameCount;
        boolean retried;
        int lastChildren = -1;

        MauiOpener(String folderName, Msg m) { this.folderName = folderName; this.msg = m; }

        boolean busy() { return step >= 0 && SystemClock.uptimeMillis() < until; }

        void start() { footer.setText("Bericht openen…"); footer.setVisibility(View.VISIBLE); main.post(this); }

        void done(boolean ok) {
            step = -1;
            render();
            if (!ok) toast("Kon het bericht niet openen");
            update(maui);
        }

        @Override public void run() {
            if (step < 0) return;
            if (SystemClock.uptimeMillis() > until) { Log.i(TAG, "berichten: open timed out at step " + step); done(false); return; }
            try {
                if (byId(maui, "BerichtDetailPage") != null) { done(true); return; }
                View mappen = byId(maui, "MappenPage"), berichten = byId(maui, "BerichtenPage");
                if (berichten != null && mappen == null) {
                    if (awaiting != null) {
                        if (berichten == staleView.get()) { main.postDelayed(this, 150); return; }
                        folderView = new java.lang.ref.WeakReference<>(berichten);   // the folder we tapped
                        folderViewName = awaiting;
                        awaiting = null;
                    }
                    String mauiFolder = berichten == folderView.get() ? folderViewName : "Postvak IN";
                    if (mauiFolder != null && !mauiFolder.equalsIgnoreCase(folderName)) {
                        // the app shows another folder: back to its folder list
                        staleView = new java.lang.ref.WeakReference<>(berichten);
                        mauiBack();
                        main.postDelayed(this, 350);
                        return;
                    }
                    if (findAndTap(berichten)) { step = 9; main.postDelayed(this, 300); return; }
                    main.postDelayed(this, 250);
                    return;
                }
                if (mappen != null && berichten == null) {
                    if (awaiting != null) { main.postDelayed(this, 150); return; }       // tapped; the app is opening it
                    if (tapFolder(mappen)) { main.postDelayed(this, 500); return; }
                }
            } catch (Throwable t) {
                Log.w(TAG, "berichten open", t);
                done(false);
                return;
            }
            main.postDelayed(this, 200);
        }

        private boolean tapFolder(View mappen) {
            View lv = byId(mappen, "MappenLijst");
            ListView l = lv instanceof ListView ? (ListView) lv : firstList(lv);
            if (l == null) return false;
            for (int i = 0; i < l.getChildCount(); i++) {
                View row = l.getChildAt(i);
                View name = byId(row, "MapName");
                if (name instanceof TextView && ((TextView) name).getText().toString().trim().equalsIgnoreCase(folderName)) {
                    int pos = l.getFirstVisiblePosition() + i;
                    awaiting = folderName;
                    l.performItemClick(row, pos, l.getItemIdAtPosition(pos));
                    return true;
                }
            }
            if (l.canScrollVertically(1)) l.smoothScrollBy(l.getHeight() / 2, 100);
            return false;
        }

        /** The message's row in the app's list: tap it, or scroll on (which loads more). */
        private boolean findAndTap(View berichten) {
            View rv = byId(berichten, "BerichtenLijst");
            if (!(rv instanceof ViewGroup)) return false;
            ViewGroup g = (ViewGroup) rv;
            for (int i = 0; i < g.getChildCount(); i++) {
                View row = g.getChildAt(i);
                View subj = byId(row, "Onderwerp");
                if (!(subj instanceof TextView)) continue;
                String s = ((TextView) subj).getText().toString().trim();
                boolean cut = s.endsWith("...") || s.endsWith("…");                 // the app shortens long subjects
                if (cut) s = s.substring(0, s.length() - (s.endsWith("…") ? 1 : 3)).trim();
                boolean match = false;
                for (String want : new String[] { msg.subject.trim(), msg.subjectRaw.trim() }) {
                    if (cut ? want.startsWith(s) && s.length() >= Math.min(8, want.length()) : s.equals(want)) match = true;
                }
                if (!match) continue;
                View who = byId(row, "AfzenderNaam");
                String w = who instanceof TextView ? ((TextView) who).getText().toString() : "";
                if (!msg.from.isEmpty() && !w.isEmpty() && !isSent() && !w.contains(firstWord(msg.from)) && !msg.from.contains(firstWord(w))) continue;
                View target = byId(row, "Bericht");
                tap(target != null ? target : row);
                return true;
            }
            int n = g.getChildCount();
            if (n == lastChildren && !rv.canScrollVertically(1)) {
                if (++sameCount > 12) {
                    if (!retried) {
                        // not in this list: maybe it's another folder than we thought; once more via the folders
                        retried = true;
                        sameCount = 0;
                        staleView = new java.lang.ref.WeakReference<>(berichten);
                        folderView = new java.lang.ref.WeakReference<>(null);
                        mauiBack();
                    } else done(false);
                }
            } else sameCount = 0;
            lastChildren = n;
            scrolls++;
            rv.scrollBy(0, Math.max(rv.getHeight() * 2 / 3, px(200)));
            return false;
        }
    }

    // which folder the app's own list shows: a page we opened by tapping a folder, else Postvak IN
    private java.lang.ref.WeakReference<View> folderView = new java.lang.ref.WeakReference<>(null), staleView = new java.lang.ref.WeakReference<>(null);
    private String folderViewName, awaiting;

    private static String firstWord(String s) {
        String t = s.trim();
        int i = t.indexOf(' ');
        return i > 0 ? t.substring(0, i) : t;
    }

    private static ListView firstList(View v) {
        if (v instanceof ListView) return (ListView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { ListView r = firstList(g.getChildAt(i)); if (r != null) return r; }
        }
        return null;
    }

    /** A tap as a finger would do it (the app's rows react to touches, not to clicks). */
    private static void tap(View v) {
        long t = SystemClock.uptimeMillis();
        float x = v.getWidth() / 2f, y = v.getHeight() / 2f;
        MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0);
        v.dispatchTouchEvent(down);
        v.dispatchTouchEvent(up);
        down.recycle();
        up.recycle();
    }

    /** Back for the app's pages (ours is out of the way for one press). */
    private void mauiBack() {
        if (!(act instanceof androidx.activity.ComponentActivity)) return;
        setBackEnabled(false);
        ((androidx.activity.ComponentActivity) act).getOnBackPressedDispatcher().onBackPressed();
        setBackEnabled(true);
    }

}

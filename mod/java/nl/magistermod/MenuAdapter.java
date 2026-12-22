package nl.magistermod;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.DataSetObserver;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.HeaderViewListAdapter;
import android.widget.ListAdapter;
import android.widget.ListView;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Wraps MAUI's ListViewAdapter of the side menu and only changes what is shown where:
 *   main pages | reference | account | "Verborgen (n)" [+ hidden items]
 * Uitloggen, Thema's and Over deze app leave the list for the footer bar (Thema's
 * becomes a Systeem/Licht/Donker switch). The pencil in the footer turns on edit mode:
 * then every row has a hide button (eye-slash, drawn in its foreground; a tap on that
 * part of the row hides the item) and hidden items a show button (eye).
 * "Mijn gegevens" is shown as "Instellingen" and opens SettingsPage (with Mijn
 * gegevens in it). Count badges are drawn by us as blue pills.
 *
 * Clicks go to MAUI with the item's original position. The C# items can't be read
 * from Java, so labels are read from the rows' TextViews and remembered per item
 * (getItem(i).hashCode() is the C# object's identity hash).
 */
final class MenuAdapter extends BaseAdapter {
    private static final String KEY_OLD_PINS = "menuPins", KEY_HIDDEN = "menuHidden";
    private static final WeakHashMap<ListView, MenuAdapter> byList = new WeakHashMap<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final int VIEW_TYPES = 65, TOGGLE_TYPE = 63, UPDATE_TYPE = 64;
    private static final int TOGGLE = -1, UPDATE = -2;      // UPDATE: "Update naar 1.3" (UpdateReceiver)
    private static boolean special(int m) { return m == TOGGLE || m == UPDATE; }
    /** Our own rows (ExtraPage): -100 - index in ExtraPage.LABELS. */
    private static final int EXTRA = -100;
    private static final String[] EXTRA_ICONS = { "\uf46d", "\uf736" };   // clipboard-list, calendar-star
    private static boolean isExtra(int m) { return m <= EXTRA; }
    private static String extraLabel(int m) { return ExtraPage.LABELS[EXTRA - m]; }
    private static final long MOVE_MS = 260;

    static final int G_MAIN = 1, G_REF = 2, G_ACCOUNT = 3, G_TOGGLE = 4, G_HIDDEN = 5, G_FOOTER = 9;
    static final String LOGOUT = "uitloggen", THEMES = "thema's", ABOUT = "over deze app";

    static String lastTapped;
    static final String MIJN_GEGEVENS = "Mijn gegevens", INSTELLINGEN = "Instellingen";
    private static WeakReference<MenuAdapter> last = new WeakReference<>(null);
    static MenuAdapter last() { return last.get(); }
    private boolean editing;

    final ListView lv;
    private final ListAdapter inner;
    private final Sidebar.Hook hook;
    private final AdapterView.OnItemClickListener click;
    private final SharedPreferences prefs;
    private final HashMap<Integer, String> labels = new HashMap<>();          // item identity -> label
    private final HashMap<Integer, WeakReference<View>> rows = new HashMap<>(); // item identity -> MAUI row
    private int[] keys = new int[0];     // inner position -> item identity
    private int[] map = new int[0];      // shown position -> inner position (or TOGGLE)
    private int[] group = new int[0];    // shown position -> group
    int[] boundaries = new int[0];       // shown positions that start a new group
    private final HashMap<String, Integer> footerItems = new HashMap<>();   // lower-case label -> inner position
    private int maxRendered = -1;        // inner positions MAUI has made a row for
    private String updateText;
    private int hiddenCount;
    private boolean hiddenOpen, rebuildPosted;
    private String current;
    private float downX = -1;
    private View downRow;
    private final MenuViews.Dividers dividers;
    private final MenuViews.AccentBar bar;
    private MenuViews.FooterBar footer;

    static MenuAdapter of(ListView lv) { return byList.get(lv); }

    /** Your colour changed: draw the open menus again (the selected row and the footer use it). */
    static void recolourAll() {
        for (MenuAdapter ma : new java.util.ArrayList<>(byList.values())) {
            try {
                ma.notifyDataSetChanged();
                ma.lv.invalidateViews();
                if (ma.footer != null) ma.footer.invalidate();
            } catch (Throwable ignored) { }
        }
    }

    /** Settings came back from a backup: hidden rows and all. */
    static void reloadAll() {
        for (MenuAdapter ma : new java.util.ArrayList<>(byList.values())) {
            try { ma.rebuild(); ma.notifyDataSetChanged(); } catch (Throwable t) { Log.w("Rector", "side menu", t); }
        }
    }

    static int groupOf(String label) {
        if (label == null) return G_MAIN;
        String l = label.toLowerCase(Locale.ROOT);
        switch (l) {
            case LOGOUT: case THEMES: case ABOUT: return G_FOOTER;
            case "studiewijzers": case "leermiddelen": case "bronnen": case "mededelingen": return G_REF;
            case "mijn gegevens": return G_ACCOUNT;
            default: return l.startsWith("gegevens van") ? G_ACCOUNT : G_MAIN;
        }
    }

    static void wrap(ListView lv, Sidebar.Hook hook) {
        ListAdapter a = lv.getAdapter();
        if (a instanceof HeaderViewListAdapter) a = ((HeaderViewListAdapter) a).getWrappedAdapter();
        if (a == null || a instanceof MenuAdapter) return;
        MenuAdapter ma = new MenuAdapter(lv, a, hook);
        byList.put(lv, ma);
        last = new WeakReference<>(ma);
        int first = lv.getFirstVisiblePosition(), h = lv.getHeaderViewsCount();
        for (int c = 0; c < lv.getChildCount(); c++) {      // rows that exist already (MAUI order)
            int pos = first + c - h;
            if (pos < 0 || pos >= a.getCount()) continue;
            ma.maxRendered = Math.max(ma.maxRendered, pos);
            ma.learn(pos, lv.getChildAt(c));
        }
        ma.maxRendered = Math.max(ma.maxRendered, lv.getLastVisiblePosition() - h);
        ma.rebuild();
        a.registerDataSetObserver(ma.observer);
        lv.setAdapter(ma);
        lv.setOnItemClickListener(ma::onClick);
        lv.setOnItemLongClickListener(null);
        lv.setSelector(MenuViews.selector(lv));
        lv.setDrawSelectorOnTop(false);
        Log.i("Rector", "side menu: " + a.getCount() + " items");
    }

    private int selectorVersion = Theme.version;

    private MenuAdapter(ListView lv, ListAdapter inner, Sidebar.Hook hook) {
        this.lv = lv;
        this.inner = inner;
        this.hook = hook;
        this.click = lv.getOnItemClickListener();
        this.prefs = lv.getContext().getSharedPreferences(Prewarm.PREFS, Context.MODE_PRIVATE);
        if (prefs.contains(KEY_OLD_PINS)) prefs.edit().remove(KEY_OLD_PINS).apply();   // pinning is gone
        if (!prefs.getBoolean("menuOpdrachtenOurs", false)) {
            // Opdrachten now opens our page (with handing in): show it once, even if the old one was hidden
            List<String> hs = list(KEY_HIDDEN);
            if (hs.remove(ExtraPage.OPDRACHTEN)) save(KEY_HIDDEN, hs);
            prefs.edit().putBoolean("menuOpdrachtenOurs", true).apply();
        }
        this.dividers = new MenuViews.Dividers(this);
        this.bar = new MenuViews.AccentBar(this);
        lv.getOverlay().add(dividers);
        lv.getOverlay().add(bar);
        lv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { dividers.setBounds(0, 0, r - l, b - t); bar.setBounds(0, 0, r - l, b - t); });
        dividers.setBounds(0, 0, lv.getWidth(), lv.getHeight());
        bar.setBounds(0, 0, lv.getWidth(), lv.getHeight());
        lv.getViewTreeObserver().addOnPreDrawListener(() -> { if (lv.isShown()) { dividers.track(); bar.track(); } return true; });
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

    private void learn(int innerPos, View row) {
        String l = Sidebar.labelOf(row);
        int k = keyAt(inner, innerPos);
        if (l != null) labels.put(k, l);
        rows.put(k, new WeakReference<>(row));
    }

    // ------------------------------------------------------------------ prefs

    private List<String> list(String key) {
        ArrayList<String> out = new ArrayList<>();
        for (String p : prefs.getString(key, "").split("\n")) if (!p.isEmpty()) out.add(p);
        return out;
    }

    private void save(String key, List<String> l) { prefs.edit().putString(key, String.join("\n", l)).apply(); }

    // ------------------------------------------------------------------ order

    /** Recompute what is shown where. */
    private void rebuild() {
        int n = inner.getCount();
        keys = new int[n];
        for (int i = 0; i < n; i++) keys[i] = keyAt(inner, i);
        // Rows MAUI never made can be made now (that's what scrolling would do). Rows it
        // made before must not be re-requested out of band: for a changed position that
        // would disconnect a row that is on screen. Those labels arrive when they're shown.
        for (int i = 0; i < n; i++) {
            if (labels.containsKey(keys[i]) || i <= maxRendered) continue;
            try {
                View v = inner.getView(i, null, lv);
                maxRendered = i;
                learn(i, v);
            } catch (Throwable t) {
                Log.w("Rector", "side menu row " + i, t);
                break;
            }
        }
        Set<String> hidden = new HashSet<>(list(KEY_HIDDEN));
        boolean[] used = new boolean[n];
        ArrayList<int[]> out = new ArrayList<>();         // {inner, group}
        footerItems.clear();
        ArrayList<Integer> hid = new ArrayList<>();
        for (int g : new int[] { G_MAIN, G_REF, G_ACCOUNT }) {
            for (int i = 0; i < n; i++) {
                if (used[i]) continue;
                String l = labels.get(keys[i]);
                int gi = groupOf(l);
                if (gi == G_FOOTER) { used[i] = true; footerItems.put(l.toLowerCase(Locale.ROOT), i); continue; }
                if (l != null && hidden.contains(l)) { used[i] = true; hid.add(i); continue; }
                if (gi == g) { used[i] = true; out.add(new int[] { i, g }); }
            }
            if (g == G_MAIN && n > 0) {
                for (int x = 0; x < ExtraPage.LABELS.length; x++) {
                    if (labels.containsValue(ExtraPage.LABELS[x])) continue;    // the app has this item: it opens our page
                    if (hidden.contains(ExtraPage.LABELS[x])) hid.add(EXTRA - x);
                    else out.add(new int[] { EXTRA - x, G_MAIN });
                }
            }
        }
        updateText = UpdateReceiver.available(lv.getContext());
        if (updateText != null && n > 0) out.add(new int[] { UPDATE, G_TOGGLE });
        hiddenCount = hid.size();
        if (hiddenCount == 0) hiddenOpen = false;
        if (hiddenCount > 0) {
            out.add(new int[] { TOGGLE, G_TOGGLE });
            if (hiddenOpen) for (int i : hid) out.add(new int[] { i, G_HIDDEN });
        }
        map = new int[out.size()];
        group = new int[out.size()];
        ArrayList<Integer> bs = new ArrayList<>();
        for (int p = 0; p < out.size(); p++) {
            map[p] = out.get(p)[0];
            group[p] = out.get(p)[1];
            if (p > 0 && group[p] != group[p - 1] && group[p] != G_HIDDEN) bs.add(p);
        }
        boundaries = new int[bs.size()];
        for (int k = 0; k < bs.size(); k++) boundaries[k] = bs.get(k);
        bindFooter();
    }

    private void postRebuild() {
        if (rebuildPosted) return;
        rebuildPosted = true;
        main.post(() -> { rebuildPosted = false; rebuild(); notifyDataSetChanged(); });
    }

    String findLabel(String text) {
        if (text == null) return null;
        String t = text.trim();
        if (SettingsPage.isOurTitle(t)) t = MIJN_GEGEVENS;      // Instellingen and its sub-pages
        for (String l : labels.values()) if (l.equalsIgnoreCase(t)) return l;
        for (String l : ExtraPage.LABELS) if (l.equalsIgnoreCase(t)) return l;
        return null;
    }

    void setCurrent(String label) {
        if (selectorVersion != Theme.version) {          // another colour: the tap effect too
            selectorVersion = Theme.version;
            lv.setSelector(MenuViews.selector(lv));
        }
        if (label != null && !label.equals(current)) { current = label; bar.slide(); }
        current = label;
        decorateVisible();
        bindFooter();
    }

    /** The row of the page you are on, if it is on screen. */
    View currentRow() {
        if (current == null) return null;
        int first = lv.getFirstVisiblePosition(), h = lv.getHeaderViewsCount();
        for (int c = 0; c < lv.getChildCount(); c++) {
            int p = first + c - h;
            if (p < 0 || p >= map.length || special(map[p])) continue;
            View v = lv.getChildAt(c);
            if (current.equals(Sidebar.labelOf(v))) return v;
        }
        return null;
    }

    // ------------------------------------------------------------------ BaseAdapter

    @Override public int getCount() { return map.length; }
    @Override public Object getItem(int p) { return special(map[p]) || isExtra(map[p]) ? null : inner.getItem(map[p]); }
    @Override public long getItemId(int p) { return map[p] == TOGGLE ? -2 : map[p] == UPDATE ? -3 : isExtra(map[p]) ? map[p] : inner.getItemId(map[p]); }
    @Override public boolean hasStableIds() { return false; }
    // One view type per item: the ListView then only ever hands an item its own row
    // back. With MAUI's shared type, reordering moved cells between rows, and a cell
    // re-hosted in one row got disconnected from the row it was in (blank items).
    @Override public int getItemViewType(int p) {
        if (map[p] == TOGGLE) return TOGGLE_TYPE;
        if (map[p] == UPDATE) return UPDATE_TYPE;
        if (isExtra(map[p])) return TOGGLE_TYPE - 1 - (EXTRA - map[p]);
        return map[p] % (TOGGLE_TYPE - ExtraPage.LABELS.length);
    }
    @Override public int getViewTypeCount() { return VIEW_TYPES; }
    @Override public boolean areAllItemsEnabled() { return false; }
    @Override public boolean isEnabled(int p) { return p < map.length && (special(map[p]) || isExtra(map[p]) || inner.isEnabled(map[p])); }

    private final View.OnTouchListener rowTouch = (v, e) -> {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downRow = v; }
        return false;
    };

    @Override public View getView(int p, View convertView, ViewGroup parent) {
        if (map[p] == TOGGLE) {
            MenuViews.HiddenRow r = convertView instanceof MenuViews.HiddenRow
                ? (MenuViews.HiddenRow) convertView : new MenuViews.HiddenRow(parent.getContext());
            if (r != convertView) r.setOpenNow(hiddenOpen);
            r.set(hiddenCount, hiddenOpen);
            return r;
        }
        if (map[p] == UPDATE) {
            MenuViews.ExtraRow r = new MenuViews.ExtraRow(parent.getContext(), updateText == null ? "" : updateText, "\uf019");
            styleExtra(r);
            int accent = MenuViews.accent(MenuViews.isDark(MenuViews.textColor));
            r.icon.setTextColor(accent);
            r.text.setTextColor(accent);
            return r;
        }
        if (isExtra(map[p])) {
            String l = extraLabel(map[p]);
            MenuViews.ExtraRow r = convertView instanceof MenuViews.ExtraRow && ((MenuViews.ExtraRow) convertView).label.equals(l)
                ? (MenuViews.ExtraRow) convertView : new MenuViews.ExtraRow(parent.getContext(), l, EXTRA_ICONS[EXTRA - map[p]]);
            styleExtra(r);
            r.setOnTouchListener(rowTouch);
            decorate(r, l, p);
            return r;
        }
        int i = map[p];
        View v = inner.getView(i, convertView, parent);
        maxRendered = Math.max(maxRendered, i);
        String old = i < keys.length ? labels.get(keys[i]) : null;
        if (i < keys.length) learn(i, v);
        String l = i < keys.length ? labels.get(keys[i]) : null;
        // an item we didn't know yet may belong somewhere else: reorder once
        if (old == null && l != null && (groupOf(l) != G_MAIN || list(KEY_HIDDEN).contains(l))) postRebuild();
        v.setOnTouchListener(rowTouch);
        decorate(v, l, p);
        return v;
    }

    private android.graphics.Typeface faRegular;

    /** Our rows look like the app's: font, size and colour from one of its rows. */
    private void styleExtra(MenuViews.ExtraRow r) {
        TextView icon = null, label = null;
        for (WeakReference<View> ref : rows.values()) {
            View v = ref.get();
            if (v == null || v instanceof MenuViews.ExtraRow) continue;
            TextView l = Sidebar.labelView(v), ic = MenuViews.iconView(v);
            if (l == null || ic == null) continue;
            String t = l.getText().toString();
            if (t.equals(current) || (l.getTypeface() != null && l.getTypeface().isBold())) continue;   // not the selected (bold, tinted) one
            icon = ic;
            label = l;
            break;
        }
        if (faRegular == null) {
            try { faRegular = android.graphics.Typeface.createFromAsset(lv.getContext().getAssets(), "fa-regular-400.ttf"); }
            catch (Throwable t) { faRegular = android.graphics.Typeface.DEFAULT; }
        }
        r.styleFrom(icon, label, faRegular);
    }

    /** The counts on our rows changed, or an update came in (the menu opens). */
    void refreshBadges() {
        String u = UpdateReceiver.available(lv.getContext());
        if (!java.util.Objects.equals(u, updateText)) { rebuild(); notifyDataSetChanged(); }
        decorateVisible();
    }

    // ------------------------------------------------------------------ clicks

    private void onClick(AdapterView<?> parent, View view, int pos, long id) {
        int p = pos - lv.getHeaderViewsCount();
        if (p < 0 || p >= map.length) { if (click != null) click.onItemClick(parent, view, pos, id); return; }
        if (map[p] == TOGGLE) {
            hiddenOpen = !hiddenOpen;
            reorderAnimated();
            return;
        }
        if (map[p] == UPDATE) {
            Activity a = BackHandler.activityOf(lv.getContext());
            if (a != null) UpdateReceiver.openPatcher(a);
            return;
        }
        String l = Sidebar.labelOf(view);
        if (editing && view == downRow && downX >= 0 && downX > view.getWidth() - MenuViews.RowDecor.buttonZone(MenuViews.dp(view))) {
            if (l != null) toggleHidden(l);
            return;
        }
        if (isExtra(map[p]) || ExtraPage.isLabel(l)) {       // our own page over the app's
            String x = isExtra(map[p]) ? extraLabel(map[p]) : ExtraPage.canonical(l);
            lastTapped = x;
            if (!x.equals(current)) { current = x; bar.slide(); }
            decorateVisible();
            if (view != null) view.setBackground(null);
            ExtraPage.open(BackHandler.activityOf(lv.getContext()), x);
            return;
        }
        ExtraPage.closeAll();
        if (MIJN_GEGEVENS.equals(l)) {                      // shown as "Instellingen": our page over MAUI's
            boolean there = MIJN_GEGEVENS.equals(current);
            lastTapped = l;
            if (!l.equals(current)) { current = l; bar.slide(); }
            decorateVisible();
            if (SettingsPage.open(BackHandler.activityOf(lv.getContext()), there)) {
                if (there) {                                 // MAUI is on that page already
                    if (view != null) view.setBackground(null);
                    Sidebar.closeDrawer();
                    return;
                }
            }
            openInner(map[p], view);
            return;
        }
        if (l != null) { lastTapped = l; if (!l.equals(current)) { current = l; bar.slide(); } decorateVisible(); }
        openInner(map[p], view);
    }

    /** Open a menu item by its label (shortcuts, Instellingen -> Mijn gegevens). */
    boolean openByLabel(String label) {
        if (ExtraPage.isLabel(label)) {
            String x = ExtraPage.canonical(label);
            lastTapped = x; current = x; bar.slide(); decorateVisible();
            return ExtraPage.open(BackHandler.activityOf(lv.getContext()), x);
        }
        ExtraPage.closeAll();
        if (INSTELLINGEN.equalsIgnoreCase(label)) {           // our page over the app's Mijn gegevens
            for (int i = 0; i < keys.length; i++) {
                if (!MIJN_GEGEVENS.equals(labels.get(keys[i]))) continue;
                boolean there = MIJN_GEGEVENS.equals(current);
                lastTapped = MIJN_GEGEVENS;
                if (!MIJN_GEGEVENS.equals(current)) { current = MIJN_GEGEVENS; bar.slide(); }
                decorateVisible();
                if (SettingsPage.open(BackHandler.activityOf(lv.getContext()), there) && there) return true;
                openInner(i, rowOf(i));
                return true;
            }
            return false;
        }
        for (int i = 0; i < keys.length; i++) {
            String l = labels.get(keys[i]);
            if (l == null || !l.equalsIgnoreCase(label)) continue;
            lastTapped = l;
            if (!l.equals(current)) { current = l; bar.slide(); }
            decorateVisible();
            openInner(i, rowOf(i));
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ edit mode

    void setEditing(boolean on) {
        if (on == editing) return;
        editing = on;
        if (footer != null) footer.edit.setOn(on);
        decorateVisible();
    }

    /** The app's own page for this item, also when we'd normally open ours (Huiswerk, …). */
    boolean openAppItem(String label) {
        for (int i = 0; i < keys.length; i++) {
            String l = labels.get(keys[i]);
            if (l == null || !l.equalsIgnoreCase(label)) continue;
            lastTapped = l;
            current = l;
            decorateVisible();
            openInner(i, rowOf(i));
            return true;
        }
        return false;
    }

    /** Let MAUI open the item at inner position i (it takes one off for its header). */
    private void openInner(int i, View view) {
        if (click == null) return;
        click.onItemClick(lv, view != null ? view : new View(lv.getContext()), i + 1, i);
        if (view != null) view.setBackground(null);   // MAUI's grey selection rectangle; we have the pill
    }

    private void toggleHidden(String label) {
        List<String> hs = list(KEY_HIDDEN);
        if (!hs.remove(label)) hs.add(label);
        save(KEY_HIDDEN, hs);
        reorderAnimated();
    }

    /** Re-sort, then slide every row from where it was to where it is now. */
    private void reorderAnimated() {
        final HashMap<View, Float> before = new HashMap<>();
        for (int c = 0; c < lv.getChildCount(); c++) {
            View v = lv.getChildAt(c);
            v.animate().cancel();
            before.put(v, v.getTop() + v.getTranslationY());
        }
        rebuild();
        notifyDataSetChanged();
        final ViewTreeObserver vto = lv.getViewTreeObserver();
        vto.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                (vto.isAlive() ? vto : lv.getViewTreeObserver()).removeOnPreDrawListener(this);
                final ArrayList<View> moving = new ArrayList<>(), fading = new ArrayList<>();
                final ArrayList<Float> from = new ArrayList<>(), alpha = new ArrayList<>();
                int h = lv.getHeaderViewsCount(), first = lv.getFirstVisiblePosition();
                for (int c = 0; c < lv.getChildCount(); c++) {
                    View v = lv.getChildAt(c);
                    if (first + c < h) continue;
                    Float old = before.get(v);
                    if (old == null) {                    // newly shown (e.g. hidden items opening)
                        alpha.add(v.getAlpha());
                        v.setAlpha(0);
                        fading.add(v);
                        continue;
                    }
                    float d = old - v.getTop();
                    if (Math.abs(d) < 1) { v.setTranslationY(0); continue; }
                    v.setTranslationY(d);
                    moving.add(v); from.add(d);
                }
                if (moving.isEmpty() && fading.isEmpty()) return true;
                ValueAnimator a = ValueAnimator.ofFloat(1f, 0f);
                a.setDuration(MOVE_MS);
                a.setInterpolator(new DecelerateInterpolator(1.6f));
                a.addUpdateListener(an -> {
                    float k = (float) an.getAnimatedValue();
                    for (int i = 0; i < moving.size(); i++) moving.get(i).setTranslationY(from.get(i) * k);
                    for (int i = 0; i < fading.size(); i++) fading.get(i).setAlpha(alpha.get(i) * (1 - k));
                    dividers.track();
                    bar.track();
                });
                a.start();
                return true;
            }
        });
    }

    // ------------------------------------------------------------------ footer

    void attachFooter(MenuViews.FooterBar f) {
        footer = f;
        f.logout.setOnClickListener(v -> confirmLogout());
        f.themes.setOnClickListener(v -> cycleTheme());
        f.edit.setOnClickListener(v -> setEditing(!editing));
        f.about.setOnClickListener(v -> openFooter(ABOUT));
        f.feedback.setOnClickListener(v -> Feedback.open(v.getContext()));
        bindFooter();
    }

    private View rowOf(Integer innerPos) {
        if (innerPos == null || innerPos >= keys.length) return null;
        WeakReference<View> r = rows.get(keys[innerPos]);
        return r == null ? null : r.get();
    }

    private void bindFooter() {
        MenuViews.FooterBar f = footer;
        if (f == null) return;
        boolean dark = MenuViews.isDark(MenuViews.textColor);
        Integer lo = footerItems.get(LOGOUT), th = footerItems.get(THEMES), ab = footerItems.get(ABOUT);
        if (lo != null) f.bind(f.logout, rowOf(lo), labels.get(keys[lo]), true, dark ? MenuViews.RED_DARK : MenuViews.RED);
        else f.logout.setVisibility(View.GONE);
        f.themes.setVisibility(th != null || ThemeMode.supported() ? View.VISIBLE : View.GONE);
        f.themes.set(ThemeMode.get(lv.getContext()), MenuViews.textColor, false);
        f.feedback.setTextColor(MenuViews.textColor);
        if (ab != null) f.bind(f.about, rowOf(ab), labels.get(keys[ab]), false, MenuViews.textColor);
        else f.about.setVisibility(View.GONE);
    }

    private void openFooter(String which) {
        Integer i = footerItems.get(which);
        if (i == null) return;
        if (!THEMES.equals(which)) ExtraPage.closeAll();
        String l = labels.get(keys[i]);
        if (!LOGOUT.equals(which) && l != null) { lastTapped = l; current = l; decorateVisible(); }
        openInner(i, null);
    }

    /** Thema's button: Systeem -> Licht -> Donker -> Systeem. */
    private void cycleTheme() {
        Context c = lv.getContext();
        if (!ThemeMode.supported()) { openFooter(THEMES); return; }
        int next = (ThemeMode.get(c) + 1) % 3;
        if (footer != null) footer.themes.set(next, MenuViews.textColor, true);
        if (!ThemeMode.appliesLive(c)) {
            ThemeMode.set(c, next);
            android.widget.Toast.makeText(c, "Thema " + ThemeMode.NAMES[next].toLowerCase(Locale.ROOT)
                + ": wordt toegepast als je de app opnieuw opent", android.widget.Toast.LENGTH_LONG).show();
        } else {
            // the app re-lays out everything while it re-themes: show that behind a picture
            // of the old theme, then let the new one grow out of this button
            ThemeFade.onReady = () -> { decorateVisible(); bindFooter(); lv.invalidate(); };
            ThemeFade.run(BackHandler.activityOf(c), footer != null ? footer.themes : lv, ThemeMode.darkWith(c, next), () -> ThemeMode.set(c, next));
        }
        // the app re-themes its rows; take the new colours over once it has
        for (long d : new long[] { 300, 900 }) main.postDelayed(() -> { decorateVisible(); bindFooter(); lv.invalidate(); }, d);
    }

    private void confirmLogout() {
        Activity a = BackHandler.activityOf(lv.getContext());
        if (a == null) return;
        AlertDialog d = new AlertDialog.Builder(a)
            .setTitle("Uitloggen?")
            .setMessage("Je moet daarna opnieuw inloggen met je schoolaccount.")
            .setNegativeButton("Annuleren", null)
            .setPositiveButton("Uitloggen", (dlg, w) -> openFooter(LOGOUT))
            .create();
        d.show();
        TextView b = d.getButton(AlertDialog.BUTTON_POSITIVE);
        if (b != null) b.setTextColor(MenuViews.isDark(MenuViews.textColor) ? MenuViews.RED_DARK : MenuViews.RED);
    }

    // ------------------------------------------------------------------ looks

    private void decorateVisible() {
        int first = lv.getFirstVisiblePosition(), h = lv.getHeaderViewsCount();
        for (int c = 0; c < lv.getChildCount(); c++) {
            int p = first + c - h;
            if (p < 0 || p >= map.length || special(map[p])) continue;
            View v = lv.getChildAt(c);
            decorate(v, Sidebar.labelOf(v), p);
        }
    }

    private void decorate(View row, String label, int p) {
        if (row == null) return;
        boolean extra = row instanceof MenuViews.ExtraRow;
        if (!extra) MenuViews.measureRow(row);
        boolean selected = label != null && label.equals(current);
        boolean hidden = group[p] == G_HIDDEN;
        Drawable fg = row.getForeground();
        MenuViews.RowDecor d;
        if (fg instanceof MenuViews.RowDecor) d = (MenuViews.RowDecor) fg;
        else { d = new MenuViews.RowDecor(MenuViews.dp(row)); row.setForeground(d); }
        TextView labelView = Sidebar.labelView(row);
        // MAUI styles the page it thinks is open (white text, on a background we remove). Under our own
        // pages (Activiteiten, …) that is another row, e.g. Agenda, which then turned white on white.
        // Unselected rows get the colour most rows have.
        int normal = normalTextColor();
        int own = labelView == null ? normal : MenuViews.TextTint.original(labelView);
        int text = normal;
        boolean dark = MenuViews.isDark(text);
        String badge = MenuViews.takeBadge(row);
        if (extra || (ExtraPage.isLabel(label) && !ExtraPage.isTakeover(label))) badge = ExtraPage.badge(row.getContext(), label);
        d.set(selected, hidden, text, dark, editing, badge);
        if (labelView != null && MIJN_GEGEVENS.contentEquals(labelView.getText())) labelView.setText(INSTELLINGEN);
        int tint = selected ? MenuViews.accent(dark) : (!extra && own != normal ? normal : 0);
        MenuViews.TextTint.apply(row, tint, tint != 0);
        MenuViews.TextTint.bold(labelView, selected);
        row.setBackground(null);
        float alpha = hidden ? 0.55f : 1f;
        if (row.getAlpha() != alpha) row.setAlpha(alpha);
    }

    /** The text colour most MAUI rows have (MAUI's own colours, before our tint). */
    private int normalTextColor() {
        HashMap<Integer, Integer> count = new HashMap<>();
        int best = MenuViews.textColor, n = 0;
        for (WeakReference<View> ref : rows.values()) {
            View v = ref.get();
            if (v == null || v instanceof MenuViews.ExtraRow) continue;
            TextView l = Sidebar.labelView(v);
            if (l == null) continue;
            int c = MenuViews.TextTint.original(l), k = count.merge(c, 1, Integer::sum);
            if (k > n) { n = k; best = c; }
        }
        MenuViews.textColor = best;
        return best;
    }

    @SuppressWarnings("unused")
    private static String dump(int[] a) { return Arrays.toString(a); }
}

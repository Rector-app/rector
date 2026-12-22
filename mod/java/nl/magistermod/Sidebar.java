package nl.magistermod;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import androidx.drawerlayout.widget.DrawerLayout;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * The side menu (MAUI FlyoutPage -> DrawerLayout; header + Android ListView in a MAUI grid):
 *  - list order, groups, hidden items (hide/show buttons): {@link MenuAdapter}
 *  - the page you are on is highlighted (matched by the toolbar title, else the item
 *    you tapped last)
 *  - compact header: smaller photo with name and class next to it
 *  - footer bar with Uitloggen / feedback (Feedback) / edit / Thema's / Over deze app at the bottom
 *
 * Header and footer are arranged natively right after MAUI arranges the menu grid
 * (every layout pass of the grid ends with our listener), so MAUI's own layout code
 * stays untouched.
 */
final class Sidebar implements Application.ActivityLifecycleCallbacks {
    private static WeakReference<DrawerLayout> drawerRef = new WeakReference<>(null);

    /** The tour, "Wat is nieuw" and the error log are gone: remove what they left behind. */
    private static void removeOldIntroData(Context c) {
        new java.io.File(Store.dir(c), "crash.txt").delete();
        org.json.JSONObject s = Store.read(c, Store.SETTINGS);
        if (s.has("introSeen")) { s.remove("introSeen"); Store.write(c, Store.SETTINGS, s); }
    }

    static void init(Context ctx) {
        try { Theme.load(ctx); } catch (Throwable t) { Log.w("Rector", "theme", t); }
        try { removeOldIntroData(ctx); } catch (Throwable ignored) { }
        try {
            ((Application) ctx.getApplicationContext()).registerActivityLifecycleCallbacks(new Sidebar());
        } catch (Throwable t) {
            Log.w("Rector", "sidebar init failed", t);
        }
    }

    static DrawerLayout drawer() { return drawerRef.get(); }

    static void closeDrawer() {
        DrawerLayout d = drawerRef.get();
        try { if (d != null) d.closeDrawer(Gravity.START); } catch (Throwable ignored) { }
    }

    static boolean isDrawerOpen() {
        DrawerLayout d = drawerRef.get();
        try { return d != null && d.isAttachedToWindow() && d.isDrawerOpen(Gravity.START); }
        catch (Throwable t) { return false; }
    }

    // ---------------------------------------------------------------- activity hookup

    private final WeakHashMap<Activity, Boolean> attached = new WeakHashMap<>();

    // ---------------------------------------------------------------- open a page on request

    private static String pending;
    private static long pendingSince;
    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private static WeakReference<Hook> lastHook = new WeakReference<>(null);

    /** Shortcut / widget / notification / Instellingen: open this menu page once the app is ready. */
    static void openWhenReady(String label) {
        pending = label;
        pendingSince = android.os.SystemClock.uptimeMillis();
        main.removeCallbacks(tryPending);
        main.postDelayed(tryPending, 250);
    }

    private static final Runnable tryPending = new Runnable() {
        @Override public void run() {
            if (pending == null) return;
            long waited = android.os.SystemClock.uptimeMillis() - pendingSince;
            MenuAdapter ma = MenuAdapter.last();
            Hook h = lastHook.get();
            boolean ready = ma != null && ma.lv.isAttachedToWindow() && h != null
                && (h.titleLabel(ma) != null || waited > 4000);       // a page is showing (start-up done)
            if (!ready) {
                if (waited < 20000) main.postDelayed(this, 250); else pending = null;
                return;
            }
            String target = pending;
            pending = null;
            if (!target.equalsIgnoreCase(h.titleLabel(ma)) || SettingsPage.isOpen()) ma.openByLabel(target);
        }
    };

    @Override public void onActivityResumed(Activity a) {
        if (pending != null) { main.removeCallbacks(tryPending); main.postDelayed(tryPending, 250); }
        // only the app's own activity has the menu
        if (a instanceof ShortcutActivity) return;
        if (attached.containsKey(a)) return;
        attached.put(a, Boolean.TRUE);
        ThemeMode.restored(a);
        final View decor = a.getWindow().getDecorView();
        final Hook hook = new Hook(a);
        lastHook = new WeakReference<>(hook);
        decor.getViewTreeObserver().addOnGlobalLayoutListener(hook);
        hook.onGlobalLayout();
    }

    @Override public void onActivityCreated(Activity a, Bundle b) { }
    @Override public void onActivityStarted(Activity a) { if (!(a instanceof ShortcutActivity)) Store.delete(a, Accounts.LEFT); }
    @Override public void onActivityPaused(Activity a) { }
    /** Leaving the app: the background check may only stop it (for a new login token) when nothing is lost by it. */
    @Override public void onActivityStopped(Activity a) {
        if (a instanceof ShortcutActivity) return;
        try {
            boolean writing = OpdrachtenPage.writing || CoverPage.byId(a.getWindow().getDecorView(), "NewBerichtPage") != null;
            final Context app = a.getApplicationContext();
            if (!writing && !a.isChangingConfigurations()) new Thread(() -> AppIcon.apply(app), "mm-icon").start();
            Store.write(a, Accounts.LEFT, new org.json.JSONObject().put("t", System.currentTimeMillis()).put("writing", writing));
        } catch (Throwable t) { Log.w("Rector", "left", t); }
    }
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
    @Override public void onActivityDestroyed(Activity a) { }

    /** Finds the drawer and its list after every layout pass (cheap once found). */
    static final class Hook implements ViewTreeObserver.OnGlobalLayoutListener, DrawerLayout.DrawerListener {
        private final WeakReference<Activity> act;
        private WeakReference<DrawerLayout> drawer = new WeakReference<>(null);
        private WeakReference<ListView> list = new WeakReference<>(null);
        private WeakReference<View> toolbar = new WeakReference<>(null);
        private WeakReference<ViewGroup> menuGrid = new WeakReference<>(null);

        Hook(Activity a) { act = new WeakReference<>(a); }

        @Override public void onGlobalLayout() {
            try { ensure(); } catch (Throwable t) { Log.w("Rector", "sidebar", t); }
        }

        private void ensure() {
            Activity a = act.get();
            if (a == null) return;
            if (Accounts.follow(a)) {           // another account: nothing of the one before stays
                CoverPage.dropAll();
                SettingsPage.closeActive();
                NextLessonWidget.refresh(a);
                DayWidget.refresh(a);
            }
            Theme.findBars(a);                  // a new page's bar, before it is drawn
            Theme.paint(a);                     // also pages without the menu (Accounts, popups)
            DrawerLayout d = drawer.get();
            if (d == null || !d.isAttachedToWindow()) {
                d = find(a.getWindow().getDecorView(), DrawerLayout.class);
                if (d == null) return;
                drawer = new WeakReference<>(d);
                drawerRef = drawer;
                d.addDrawerListener(this);
                toolbar = new WeakReference<>(null);
            }
            BackHandler.ensure(a);
            Inject.configChanged(a);
            View tb = toolbar.get();
            if (tb == null || !tb.isAttachedToWindow()) {
                tb = findToolbar(d);
                if (tb != null) toolbar = new WeakReference<>(tb);
            }
            ListView lv = list.get();
            if (lv == null || !lv.isAttachedToWindow() || MenuAdapter.of(lv) == null) {
                if (d.getChildCount() < 2) return;
                lv = find(d.getChildAt(d.getChildCount() - 1), ListView.class);
                if (lv == null || lv.getAdapter() == null) return;
                list = new WeakReference<>(lv);
                if (MenuAdapter.of(lv) == null) MenuAdapter.wrap(lv, this);
            }
            MenuAdapter ma = MenuAdapter.of(lv);
            if (ma != null) { Accent.maybeAsk(a); Feedback.maybeAsk(a); }
            ViewGroup grid = menuGrid.get();
            if (ma != null && (grid == null || !grid.isAttachedToWindow())) {
                View lvr = rendererOf(lv);
                if (lvr != null && lvr.getParent() instanceof ViewGroup) {
                    grid = (ViewGroup) lvr.getParent();
                    menuGrid = new WeakReference<>(grid);
                    MenuLayout.install(grid, lvr, ma);
                }
            }
            // the Studiewijzers page: rows per subject (StudiewijzerAdapter)
            if (ma != null && d.getChildCount() > 1) {
                View content = d.getChildAt(0);
                StudiewijzerAdapter.attach(content, StudiewijzerAdapter.PAGE.equalsIgnoreCase(titleLabel(ma)));
                // grade pages: colours, and the grade tools on a subject's grades
                gradeColors.scan(content);
                if (!gradeColorsOn) {
                    a.getWindow().getDecorView().getViewTreeObserver().addOnPreDrawListener(gradeColors);
                    gradeColorsOn = true;
                }
                GradeCard.attach(content, titleText());
                StudiewijzerWeek.attach(content);
                aboutRector(content);
                BerichtenPage.follow(a, d, content);
                BronnenPage.follow(a, d, content);
                CijfersPage.follow(a, d, content);
                ExtraPage.followAll(content);
                String tl = titleLabel(ma);
                if (ExtraPage.HUISWERK.equalsIgnoreCase(tl)) WeekBar.fit(content);
                Nav.visited(tl);                                   // the page history for Back
            }
        }

        private final GradeColors gradeColors = new GradeColors();
        private boolean gradeColorsOn;

        /** The page title (the toolbar's biggest text). */
        String titleText() {
            View tb = toolbar.get();
            TextView t = tb == null ? null : SettingsPage.biggestText(tb, null);
            return t == null ? null : t.getText().toString().trim();
        }

        /** The menu item whose name is in the toolbar, if any. */
        String titleLabel(MenuAdapter ma) {
            View tb = toolbar.get();
            if (tb == null) return null;
            ArrayList<String> texts = new ArrayList<>();
            collectTexts(tb, texts);
            for (String t : texts) {
                String l = ma.findLabel(t);
                if (l != null) return l;
            }
            return null;
        }

        String toolbarText() {
            View tb = toolbar.get();
            if (tb == null) return "";
            ArrayList<String> texts = new ArrayList<>();
            collectTexts(tb, texts);
            return String.join("|", texts);
        }

        String currentLabel(MenuAdapter ma) {
            View tb = toolbar.get();
            if (tb != null) {
                ArrayList<String> texts = new ArrayList<>();
                collectTexts(tb, texts);
                for (String t : texts) {
                    String l = ma.findLabel(t);
                    if (l != null) return l;
                }
            }
            return MenuAdapter.lastTapped;
        }

        private void refresh() {
            ensure();
            ListView lv = list.get();
            MenuAdapter ma = lv == null ? null : MenuAdapter.of(lv);
            if (ma != null) ma.setCurrent(currentLabel(ma));
        }

        @Override public void onDrawerSlide(View v, float off) { }
        @Override public void onDrawerOpened(View v) {
            refresh();
            // the counts on Opdrachten / Activiteiten (at most every 10 minutes)
            ListView lv = list.get();
            MenuAdapter ma = lv == null ? null : MenuAdapter.of(lv);
            if (ma != null) { ma.refreshBadges(); ExtraPage.refreshCounts(lv.getContext(), ma::refreshBadges); }
        }
        @Override public void onDrawerClosed(View v) {
            ListView lv = list.get();
            MenuAdapter ma = lv == null ? null : MenuAdapter.of(lv);
            if (ma != null) ma.setEditing(false);
        }
        @Override public void onDrawerStateChanged(int state) { if (state != 0) refresh(); }
    }

    /** MAUI's ListViewRenderer around the Android ListView (a child of the menu grid). */
    private static View rendererOf(View v) {
        for (ViewParent p = v.getParent(); p instanceof View; p = p.getParent()) {
            if (p.getClass().getName().endsWith(".ListViewRenderer")) return (View) p;
        }
        return null;
    }

    // ---------------------------------------------------------------- header + footer

    /**
     * Re-arranges the menu grid after MAUI did: the header (photo, name, class) gets
     * compact, the list moves up into the freed space and ends above our footer bar.
     */
    static final class MenuLayout implements View.OnLayoutChangeListener {
        private static final float AVATAR_DP = 52;
        private final WeakReference<View> lvr;
        private final MenuViews.FooterBar footer;
        private boolean busy;

        static void install(ViewGroup grid, View lvr, MenuAdapter ma) {
            MenuViews.FooterBar f = new MenuViews.FooterBar(grid.getContext());
            grid.addView(f, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, MenuViews.FooterBar.height(grid.getContext())));
            ma.attachFooter(f);
            MenuLayout ml = new MenuLayout(lvr, f);
            grid.addOnLayoutChangeListener(ml);
            grid.requestLayout();
        }

        private MenuLayout(View lvr, MenuViews.FooterBar footer) {
            this.lvr = new WeakReference<>(lvr);
            this.footer = footer;
        }

        @Override
        public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            if (busy) return;
            busy = true;
            try { arrange((ViewGroup) v); }
            catch (Throwable e) { Log.w("Rector", "menu layout", e); }
            finally { busy = false; }
        }

        private void arrange(ViewGroup grid) {
            View list = lvr.get();
            if (list == null || list.getParent() != grid) return;
            float dp = MenuViews.dp(grid);
            int W = grid.getWidth();
            int listTop = list.getTop(), listBottom = list.getBottom();   // as MAUI placed it

            // header parts: everything above the list that ends where the list starts
            View stack = null;
            List<View> headerParts = new ArrayList<>();
            for (int i = 0; i < grid.getChildCount(); i++) {
                View c = grid.getChildAt(i);
                if (c == list || c == footer || c.getVisibility() != View.VISIBLE) continue;
                if (c.getTop() == 0 && c.getBottom() == listTop) {
                    headerParts.add(c);
                    if (c instanceof ViewGroup && find(c, ImageView.class) != null) stack = c;
                }
            }
            int headerBottom = listTop;
            if (stack instanceof ViewGroup) {
                int h = compactHeader((ViewGroup) stack, dp, W);
                if (h > 0) headerBottom = h;
            }
            if (headerBottom != listTop) {
                for (View c : headerParts) {
                    if (c == stack) continue;          // already done (children placed after it)
                    c.layout(c.getLeft(), 0, c.getRight(), headerBottom);
                }
            }
            int fh = MenuViews.FooterBar.height(grid.getContext());
            footer.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY),
                           View.MeasureSpec.makeMeasureSpec(fh, View.MeasureSpec.EXACTLY));
            footer.layout(0, listBottom - fh, W, listBottom);
            int lb = listBottom - fh;
            list.measure(View.MeasureSpec.makeMeasureSpec(list.getWidth(), View.MeasureSpec.EXACTLY),
                         View.MeasureSpec.makeMeasureSpec(lb - headerBottom, View.MeasureSpec.EXACTLY));
            list.layout(list.getLeft(), headerBottom, list.getRight(), lb);
        }

        /** Photo left (smaller), name + class next to it. Returns the new header height. */
        private int compactHeader(ViewGroup stack, float dp, int W) {
            View avatarGrid = null, name = null, sub = null, topSpacer = null;
            for (int i = 0; i < stack.getChildCount(); i++) {
                View c = stack.getChildAt(i);
                if (c.getVisibility() != View.VISIBLE) continue;
                if (avatarGrid == null) {
                    if (c instanceof ViewGroup && find(c, ImageView.class) != null) avatarGrid = c;
                    else topSpacer = c;
                } else if (name == null) name = c;
                else if (sub == null) { sub = c; break; }
            }
            if (!(avatarGrid instanceof ViewGroup) || name == null) return -1;
            ViewGroup ag = (ViewGroup) avatarGrid;
            View avatar = null, switcher = null;
            for (int i = 0; i < ag.getChildCount(); i++) {
                View c = ag.getChildAt(i);
                if (c.getVisibility() != View.VISIBLE) continue;
                if (avatar == null && find(c, ImageView.class) != null) avatar = c;
                else if (c instanceof TextView) switcher = c;
            }
            if (avatar == null || avatar.getHeight() <= 0) return -1;

            int top = (topSpacer != null ? topSpacer.getTop() : avatarGrid.getTop()) + Math.round(10 * dp);
            float size = AVATAR_DP * dp, k = size / avatar.getHeight();
            // the stack gets its final height first: re-sizing it makes MAUI re-arrange its children
            int nameH = name.getHeight(), subH = sub != null ? sub.getHeight() : 0, gap = Math.round(2 * dp);
            int block = nameH + (subH > 0 ? gap + subH : 0);
            int bottom = top + Math.round(Math.max(size, block)) + Math.round(16 * dp);
            stack.layout(stack.getLeft(), 0, stack.getRight(), bottom);

            int gh = avatarGrid.getHeight();
            avatarGrid.layout(avatarGrid.getLeft(), top, avatarGrid.getRight(), top + gh);
            avatar.setPivotX(0);
            avatar.setPivotY(0);
            avatar.setScaleX(k);
            avatar.setScaleY(k);
            ProfilePhoto.attach(avatar);
            float cy = avatar.getTop() + size / 2f;                       // in avatarGrid
            if (switcher != null) switcher.setTranslationY(cy - (switcher.getTop() + switcher.getBottom()) / 2f);

            int left = avatarGrid.getLeft() + avatar.getLeft() + Math.round(size + 14 * dp);
            int right = switcher != null ? avatarGrid.getLeft() + switcher.getLeft() - Math.round(8 * dp) : W - Math.round(16 * dp);
            int bt = top + Math.round(cy - block / 2f);
            place(name, left, bt, right, nameH);
            if (sub != null && subH > 0) place(sub, left, bt + nameH + gap, right, subH);
            return bottom;
        }

        private static void place(View v, int l, int t, int r, int h) {
            v.measure(View.MeasureSpec.makeMeasureSpec(Math.max(0, r - l), View.MeasureSpec.EXACTLY),
                      View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            v.layout(l, t, r, t + h);
        }
    }

    // ---------------------------------------------------------------- view helpers

    @SuppressWarnings("unchecked")
    static <T> T find(View v, Class<T> cls) {
        if (cls.isInstance(v)) return (T) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                T r = find(g.getChildAt(i), cls);
                if (r != null) return r;
            }
        }
        return null;
    }

    private static final String ABOUT = "Aangepast met Rector, een onofficieel project. Niet van of ondersteund door Sanoma Schoologica.";

    /** "Over deze app" names Magister's publisher: under it, that this copy was changed and not by them. */
    static void aboutRector(View content) {
        View v = CoverPage.byId(content, "MG_Uitgever");
        if (!(v instanceof TextView)) return;
        TextView t = (TextView) v;
        String s = t.getText().toString().trim();
        if (s.isEmpty() || s.endsWith(ABOUT)) return;
        t.setSingleLine(false);
        t.setMaxLines(Integer.MAX_VALUE);
        t.setEllipsize(null);
        t.setText(s + "\n" + ABOUT);
    }

    private static View findToolbar(View v) {
        for (Class<?> c = v.getClass(); c != null; c = c.getSuperclass()) {
            String n = c.getName();
            if (n.equals("androidx.appcompat.widget.Toolbar") || n.equals("android.widget.Toolbar")) return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findToolbar(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private static void collectTexts(View v, List<String> out) {
        if (v.getVisibility() != View.VISIBLE) return;
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 1) out.add(t.toString());
        } else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectTexts(g.getChildAt(i), out);
        }
    }

    /** The menu text of a row: its longest visible text (icons are one glyph, badges a number). */
    static String labelOf(View row) {
        TextView tv = labelView(row);
        return tv == null ? null : canonical(tv.getText().toString().trim());
    }

    /** "Instellingen" is our name for the "Mijn gegevens" row (MenuAdapter). */
    private static String canonical(String l) { return MenuAdapter.INSTELLINGEN.equals(l) ? MenuAdapter.MIJN_GEGEVENS : l; }

    static TextView labelView(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            return t != null && t.toString().trim().length() > 2 ? (TextView) v : null;
        }
        TextView best = null;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView r = labelView(g.getChildAt(i));
                if (r != null && (best == null || r.getText().length() > best.getText().length())) best = r;
            }
        }
        return best;
    }
}

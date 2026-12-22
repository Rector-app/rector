package nl.magistermod;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.drawerlayout.widget.DrawerLayout;

import java.lang.ref.WeakReference;

/**
 * A page of our own over one of the app's pages (Berichten, Bronnen): a view added to
 * the DrawerLayout as a second content child, below MAUI's toolbar, shown while MAUI
 * shows the page(s) it replaces (covers()) and hidden on any other page.
 *
 * While shown it owns the toolbar's title (title(), tappable via onTitleClick()), the
 * navigation button (a hamburger, also when MAUI shows a back arrow there) and Back.
 * DrawerLayout draws its scrim after every content child, so over us too: while we're
 * visible the scrim is halved and we draw the other half ourselves (as SettingsPage).
 */
abstract class CoverPage implements DrawerLayout.DrawerListener {
    private static final int SCRIM = 0x99000000, HALF_SCRIM_ALPHA = 0x5E;

    final Activity act;
    final Context ctx;
    final DrawerLayout drawer;
    final Cover cover;
    final Handler main = new Handler(Looper.getMainLooper());
    private final OnBackPressedCallback back;
    private WeakReference<View> toolbar = new WeakReference<>(null);
    private final MenuDrawable hamburger;
    private final SettingsPage.ArrowDrawable arrow;
    private WeakReference<TextView> boundTitle = new WeakReference<>(null);
    private boolean shown, built;
    int bottomInset = -1;

    float dp;
    boolean dark;
    int cBg, cText, cSub, cLine, cGroup, cCard, cAccent, cOnAccent;
    Typeface sans, sansSemi, faRegular, faSolid;

    CoverPage(Activity a, DrawerLayout d) {
        act = a;
        ctx = a;
        drawer = d;
        style();
        hamburger = new MenuDrawable(dp);
        arrow = new SettingsPage.ArrowDrawable(dp);
        cover = new Cover(ctx);
        Theme.mine(cover);
        cover.setFitsSystemWindows(true);
        cover.setOnApplyWindowInsetsListener((v, in) -> consumed(in));
        cover.setClickable(true);
        cover.setVisibility(View.GONE);
        ViewGroup.MarginLayoutParams lp = new ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        d.addView(cover, Math.min(1, d.getChildCount()), lp);
        d.addDrawerListener(this);
        back = new OnBackPressedCallback(false) {
            @Override public void handleOnBackPressed() {
                if (Sidebar.isDrawerOpen()) { predictive = false; Sidebar.closeDrawer(); return; }
                boolean deeper = predictive || hasLevel();
                predictive = false;
                if (!onBack()) { resetLevel(); Nav.backOrLeave(act); return; }   // our first level: the page before, or leave
                if (deeper) levelIn(false); else resetLevel();
            }
            // predictive back (Android 14+): the page follows the finger while going up a level
            @Override public void handleOnBackStarted(androidx.activity.BackEventCompat e) { predictive = hasLevel() && !Sidebar.isDrawerOpen(); }
            @Override public void handleOnBackProgressed(androidx.activity.BackEventCompat e) {
                if (!predictive) return;
                View v = levelView();
                float p = e.getProgress();
                v.animate().cancel();
                v.setTranslationX((e.getSwipeEdge() == 1 ? -1 : 1) * p * v.getWidth() * 0.22f);
                v.setAlpha(1 - 0.35f * p);
            }
            @Override public void handleOnBackCancelled() {
                if (!predictive) return;
                predictive = false;
                levelView().animate().translationX(0).alpha(1).setDuration(180).start();
            }
        };
        if (a instanceof ComponentActivity) ((ComponentActivity) a).getOnBackPressedDispatcher().addCallback(back);
        alive.put(this, Boolean.TRUE);
    }

    /** Nothing left for the views below (Android 8-10 don't have WindowInsets.CONSUMED). */
    @SuppressWarnings("deprecation")
    static WindowInsets consumed(WindowInsets in) {
        return android.os.Build.VERSION.SDK_INT >= 30 ? WindowInsets.CONSUMED : in.consumeSystemWindowInsets();
    }

    /** The navigation bar or the keyboard, whichever is higher (Android 8-10: one number for both). */
    @SuppressWarnings("deprecation")
    static int bottomInset(WindowInsets wi) {
        return android.os.Build.VERSION.SDK_INT >= 30
            ? Math.max(wi.getInsets(WindowInsets.Type.systemBars()).bottom, wi.getInsets(WindowInsets.Type.ime()).bottom)
            : wi.getSystemWindowInsetBottom();
    }

    // ---------------------------------------------------------------- another account

    private static final java.util.WeakHashMap<CoverPage, Boolean> alive = new java.util.WeakHashMap<>();

    /** Another account was chosen: every page of ours goes; they're made again, empty, when needed. */
    static void dropAll() {
        for (CoverPage p : new java.util.ArrayList<>(alive.keySet())) if (p != null) p.drop();
        alive.clear();
        BerichtenPage.forget();
        BronnenPage.forget();
        CijfersPage.forget();
        ExtraPage.forget();
        StudiewijzerWeek.forget();
    }

    private void drop() {
        try {
            if (shown) { shown = false; giveBack(); drawer.setScrimColor(SCRIM); }
            back.remove();
            drawer.removeDrawerListener(this);
            main.removeCallbacksAndMessages(null);
            if (cover.getParent() instanceof ViewGroup) ((ViewGroup) cover.getParent()).removeView(cover);
        } catch (Throwable t) {
            Log.w("Rector", "drop page", t);
        }
    }

    // ---------------------------------------------------------------- for the page

    /** Does MAUI show (one of) the page(s) we replace? */
    abstract boolean covers(View mauiContent);
    /** Build our views into cover (again after a light/dark switch). */
    abstract void build();
    abstract CharSequence title();
    void onTitleClick() { }
    /** Back on our page: true if handled; false = we're at our first level. */
    boolean onBack() { return false; }
    void onShow() { }
    void onHide() { }
    /** Space needed at the bottom (navigation bar, keyboard) changed. */
    void onInsets(int bottom) { }

    boolean isShown() { return shown; }

    /** The toolbar's title as it is now (the app's, while we're hidden). */
    String toolbarTitle() {
        View tb = toolbar();
        TextView t = tb == null ? null : SettingsPage.biggestText(tb, null);
        return t == null ? "" : t.getText().toString().trim();
    }

    /** Let one Back through to the app's pages (false), or take it again (true). */
    void setBackEnabled(boolean on) { back.setEnabled(on && shown); }

    // ---------------------------------------------------------------- following MAUI

    /** After every layout pass (Sidebar.Hook). */
    private int styledVersion;

    final void update(View mauiContent) {
        try {
            if (styledVersion != Theme.version && built) {      // accent / black changed: build again
                style();
                cover.removeAllViews();
                refreshers.clear();
                pill = null;
                bottomInset = -1;
                built = shown;
                if (shown) build();
            }
            boolean want = mauiContent != null && !SettingsPage.isOpen()
                && (this instanceof ExtraPage || !ExtraPage.anyOpen()) && covers(mauiContent);
            if (want != shown) {
                shown = want;
                if (want && !built) { built = true; build(); }
                cover.setVisibility(want ? View.VISIBLE : View.GONE);
                drawer.setScrimColor(want ? HALF_SCRIM_ALPHA << 24 : SCRIM);
                back.setEnabled(want);
                if (want) { onShow(); if (offline) drawPill(null); } else { giveBack(); onHide(); main.removeCallbacks(pillTick); }
            }
            if (shown) follow();
        } catch (Throwable t) {
            Log.w("Rector", getClass().getSimpleName(), t);
        }
    }

    private void follow() {
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) cover.getLayoutParams();
        int top = toolbarBottom();
        if (lp != null && top > 0 && lp.topMargin != top) { lp.topMargin = top; cover.setLayoutParams(lp); }
        WindowInsets wi = drawer.getRootWindowInsets();
        if (wi != null) {
            int[] dl = new int[2];
            drawer.getLocationInWindow(dl);
            int below = act.getWindow().getDecorView().getHeight() - (dl[1] + drawer.getHeight());
            int need = bottomInset(wi);
            int pad = Math.max(0, need - below);
            if (pad != bottomInset) { bottomInset = pad; onInsets(pad); placePill(); }
        }
        View tb = toolbar();
        if (tb == null) return;
        TextView t = SettingsPage.biggestText(tb, null);
        if (t != null) {
            CharSequence want = title();
            if (want != null && !want.toString().equals(t.getText().toString())) {
                if (!titles.containsKey(t)) titles.put(t, t.getText());          // to give back when we hide
                t.setText(want);
            }
            if (boundTitle.get() != t) {
                TextView old = boundTitle.get();
                if (old != null) unbindTitle(old);
                boundTitle = new WeakReference<>(t);
                t.setOnClickListener(v -> { if (shown) onTitleClick(); });
                Drawable end = titleEnd();
                if (end != null) {
                    end.setBounds(0, 0, end.getIntrinsicWidth(), end.getIntrinsicHeight());
                    t.setCompoundDrawablesRelative(null, null, end, null);
                    t.setCompoundDrawablePadding(px(8));
                }
            }
        }
        hideActions(tb, true);
        ImageButton nb = navButton(tb);
        if (nb != null) {
            Drawable want = navBack() ? arrow : hamburger;
            Drawable cur = nb.getDrawable();
            if (cur != want) {
                int color = t != null ? t.getCurrentTextColor() : Color.WHITE;
                hamburger.setColor(color);
                arrow.setColor(color);
                if (cur != hamburger && cur != arrow) savedNav = cur;           // the app's own
                navRef = new WeakReference<>(nb);
                if (savedDesc == null) savedDesc = nb.getContentDescription();
                nb.setContentDescription(want == arrow ? "Terug" : "Menu openen");
                nb.setImageDrawable(want);
                // a tap opens the menu (or goes back); the app's own click listener stays for when we're gone
                nb.setOnTouchListener((v, e) -> {
                    Drawable d = nb.getDrawable();
                    if (!shown || (d != hamburger && d != arrow)) return false;
                    if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                        if (d == arrow) onBack(); else drawer.openDrawer(Gravity.START);
                    }
                    v.setPressed(e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN);
                    return true;
                });
            }
        }
    }

    /** The app's own toolbar buttons (like "Wijzig") don't belong to our page: hidden while we show. */
    static void hideActions(View tb, boolean hide) {
        if (!(tb instanceof ViewGroup)) return;
        ViewGroup g = (ViewGroup) tb;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getClass().getName().contains("ActionMenuView")) c.setVisibility(hide ? View.INVISIBLE : View.VISIBLE);
        }
    }

    /** A back arrow instead of the menu button (our page is a level deeper). */
    boolean navBack() { return false; }

    /** Toolbar out of date (title, arrow): look again. */
    void refreshToolbar() { if (shown) follow(); }

    private final java.util.WeakHashMap<TextView, CharSequence> titles = new java.util.WeakHashMap<>();
    private WeakReference<ImageButton> navRef = new WeakReference<>(null);
    private Drawable savedNav;
    private CharSequence savedDesc;

    /** Something after the title (an arrow for a dropdown); null for nothing. */
    Drawable titleEnd() { return null; }

    private void unbindTitle(TextView t) {
        t.setOnClickListener(null);
        t.setClickable(false);
        t.setCompoundDrawablesRelative(null, null, null, null);
    }

    /** Hidden: give the toolbar back as the app had it (it may already show its next page). */
    private void giveBack() {
        CharSequence ours = title();
        for (java.util.Map.Entry<TextView, CharSequence> e : new java.util.ArrayList<>(titles.entrySet())) {
            TextView t = e.getKey();
            if (t != null && ours != null && ours.toString().equals(t.getText().toString())) t.setText(e.getValue());
        }
        titles.clear();
        TextView bt = boundTitle.get();
        if (bt != null) unbindTitle(bt);
        boundTitle = new WeakReference<>(null);
        ImageButton nb = navRef.get();
        if (nb != null) {
            nb.setOnTouchListener(null);
            if (savedDesc != null) nb.setContentDescription(savedDesc);
            savedDesc = null;
            if ((nb.getDrawable() == hamburger || nb.getDrawable() == arrow) && savedNav != null) nb.setImageDrawable(savedNav);
        }
        navRef = new WeakReference<>(null);
        savedNav = null;
        View tb = toolbar.get();
        if (tb != null) hideActions(tb, false);
    }

    private View toolbar() {
        View tb = toolbar.get();
        if (tb != null && tb.isAttachedToWindow()) return tb;
        tb = drawer.getChildCount() > 0 ? findToolbar(drawer.getChildAt(0)) : null;
        toolbar = new WeakReference<>(tb);
        return tb;
    }

    private int toolbarBottom() {
        View tb = toolbar();
        if (tb == null || tb.getHeight() == 0) return 0;
        View bar = tb;
        ViewParent p = tb.getParent();
        if (p instanceof View && p.getClass().getName().contains("AppBarLayout")) bar = (View) p;
        int[] a = new int[2], b = new int[2];
        bar.getLocationInWindow(a);
        drawer.getLocationInWindow(b);
        return a[1] + bar.getHeight() - b[1];
    }

    private static ImageButton navButton(View tb) {
        if (!(tb instanceof ViewGroup)) return null;
        ViewGroup g = (ViewGroup) tb;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c instanceof ImageButton && c.getVisibility() == View.VISIBLE && c.getLeft() < g.getWidth() / 3) return (ImageButton) c;
        }
        return null;
    }

    private static View findToolbar(View v) {
        for (Class<?> c = v.getClass(); c != null; c = c.getSuperclass()) {
            String n = c.getName();
            if (n.equals("androidx.appcompat.widget.Toolbar") || n.equals("android.widget.Toolbar")) return v.isShown() ? v : null;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { View r = findToolbar(g.getChildAt(i)); if (r != null) return r; }
        }
        return null;
    }

    /** A view in MAUI's page by its AutomationId (content description), visible. */
    static View byId(View v, String id) {
        if (v == null || v.getVisibility() != View.VISIBLE) return null;
        CharSequence d = v.getContentDescription();
        if (d != null && id.contentEquals(d)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { View r = byId(g.getChildAt(i), id); if (r != null) return r; }
        }
        return null;
    }

    // ---------------------------------------------------------------- levels: slide in and out

    private boolean predictive;

    /** The page has a level to go back to (a subject, a folder, a detail page). */
    boolean hasLevel() { return navBack(); }

    /** What moves when the level changes: the page's content. */
    View levelView() { return cover.getChildCount() > 0 ? cover.getChildAt(0) : cover; }

    /** A new level is shown: it slides in (forward: from the right; back: from the left). */
    void levelIn(boolean forward) {
        View v = levelView();
        v.animate().cancel();
        float w = v.getWidth() > 0 ? v.getWidth() : cover.getWidth();
        float from = v.getTranslationX();
        v.setTranslationX(forward ? w * 0.18f : (from > 0 ? -w * 0.12f : -w * 0.18f));
        v.setAlpha(0.25f);
        v.animate().translationX(0).alpha(1).setDuration(230)
            .setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f)).start();
    }

    private void resetLevel() {
        View v = levelView();
        v.animate().cancel();
        v.setTranslationX(0);
        v.setAlpha(1);
    }

    // ---------------------------------------------------------------- pull to refresh

    private final java.util.ArrayList<androidx.swiperefreshlayout.widget.SwipeRefreshLayout> refreshers = new java.util.ArrayList<>();
    private boolean manualRefresh;

    /** {@code child} (a list or scroll view) with pull-to-refresh, which runs {@code onRefresh}; call refreshDone() after. */
    View refreshable(View child, Runnable onRefresh) {
        // Only a movement that starts downwards pulls: once it went sideways (swiping a message away) the
        // rest of it never does. (SwipeRefreshLayout ignores requestDisallowInterceptTouchEvent for a ListView.)
        androidx.swiperefreshlayout.widget.SwipeRefreshLayout s = new androidx.swiperefreshlayout.widget.SwipeRefreshLayout(ctx) {
            private final int slop = android.view.ViewConfiguration.get(ctx).getScaledTouchSlop();
            private float x0, y0;
            private boolean decided, sideways;

            @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    x0 = e.getX(); y0 = e.getY(); decided = sideways = false;
                } else if (!decided) {
                    float dx = Math.abs(e.getX() - x0), dy = Math.abs(e.getY() - y0);
                    if (dx > slop || dy > slop) { decided = true; sideways = dx >= dy; }
                }
                return !sideways && super.onInterceptTouchEvent(e);
            }
        };
        s.setColorSchemeColors(cAccent);
        s.setProgressBackgroundColorSchemeColor(dark ? 0xFF2A2B33 : 0xFFFFFFFF);
        s.addView(child, new ViewGroup.LayoutParams(-1, -1));
        s.setOnRefreshListener(() -> { manualRefresh = true; MenuViews.tick(s); onRefresh.run(); });
        refreshers.removeIf(r -> !r.isAttachedToWindow() && r.getParent() == null);
        refreshers.add(s);
        return s;
    }

    /** A refresh finished (ok: with fresh data). */
    void refreshDone(boolean ok) {
        for (androidx.swiperefreshlayout.widget.SwipeRefreshLayout r : refreshers) r.setRefreshing(false);
        if (manualRefresh && ok && !offline) flash("Bijgewerkt");
        manualRefresh = false;
    }

    /** Pull-to-refresh on or off (e.g. not in a form). */
    void setRefreshEnabled(View wrapped, boolean on) { if (wrapped != null) wrapped.setEnabled(on); }

    // ---------------------------------------------------------------- offline: one pill, as on the web pages

    private TextView pill;
    private boolean offline;
    /** Why the last request failed, for on the screen ("Geen verbinding", "Magister heeft een storing", …). */
    volatile String problem = "Geen verbinding";

    /** Remember (and log) why a request failed. */
    void failed(String what, Throwable t) {
        problem = Accounts.problem(t);
        Log.i("Rector", what + ": " + t);
    }
    private long offlineSince;
    private final Runnable pillTick = () -> drawPill(null);
    private final Runnable pillHide = () -> { if (!offline && pill != null) pill.animate().alpha(0).setDuration(200).withEndAction(() -> pill.setVisibility(View.GONE)).start(); };

    /**
     * Show (or hide) what's wrong and "· bijgewerkt … geleden" at the bottom, as the web pages
     * do. {@code since}: when the data shown was fetched (0: unknown).
     */
    void setOffline(boolean off, long since) {
        offline = off;
        offlineSince = since;
        main.removeCallbacks(pillHide);
        if (off) drawPill(null);
        else if (pill != null && pill.getVisibility() == View.VISIBLE) pillHide.run();
    }

    /** Briefly show a message in the pill ("Bijgewerkt"). */
    void flash(String text) {
        drawPill(text);
        main.removeCallbacks(pillHide);
        main.postDelayed(pillHide, 1400);
    }

    /** Extra room below the pill (a floating button there). */
    int pillLift() { return 0; }

    private void drawPill(String text) {
        main.removeCallbacks(pillTick);
        if (text == null && !offline) return;
        if (pill == null || pill.getParent() != cover) {
            pill = text("", 13, sansSemi, dark ? 0xFF15171C : 0xFFFFFFFF);
            pill.setSingleLine(true);
            pill.setEllipsize(android.text.TextUtils.TruncateAt.END);
            pill.setPadding(px(14), px(8), px(14), px(8));
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(px(18));
            g.setColor(dark ? 0xF5ECECF0 : 0xF0202126);
            pill.setBackground(g);
            pill.setElevation(px(6));
            pill.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            pill.setMaxWidth(Math.max(px(200), cover.getWidth() - px(32)));
            cover.addView(pill, lp);
        }
        placePill();
        String t = text != null ? text
            : problem
              + (offlineSince > 0 ? " · " + GradeCard.Ago.updated(offlineSince) : "");
        pill.setText(t);
        if (pill.getVisibility() != View.VISIBLE || pill.getAlpha() < 1) {
            pill.setVisibility(View.VISIBLE);
            pill.animate().cancel();
            pill.setAlpha(0);
            pill.animate().alpha(1).setDuration(180).start();
        }
        pill.bringToFront();
        if (offline && text == null) main.postDelayed(pillTick, 30_000);
    }

    private void placePill() {
        if (pill == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) pill.getLayoutParams();
        int want = Math.max(0, bottomInset) + px(16) + pillLift();
        if (lp.bottomMargin != want) { lp.bottomMargin = want; pill.setLayoutParams(lp); }
    }

    // ---------------------------------------------------------------- loading: placeholder rows

    /** Grey placeholder rows that pulse, while the first data loads. */
    final class Skeleton extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();
        private final int rows;
        private float pulse = 1f;
        private android.animation.ValueAnimator anim;

        Skeleton(int rows) { super(ctx); this.rows = rows; setContentDescription("Laden"); }

        // only while it can be seen: hidden, an endless animation still wakes the app on every frame
        @Override public void onVisibilityAggregated(boolean visible) {
            super.onVisibilityAggregated(visible);
            if (anim != null) { anim.cancel(); anim = null; }
            if (!visible) return;
            anim = android.animation.ValueAnimator.ofFloat(1f, 0.45f);
            anim.setDuration(750);
            anim.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            anim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            anim.addUpdateListener(a -> { pulse = (float) a.getAnimatedValue(); invalidate(); });
            anim.start();
        }

        @Override protected void onDetachedFromWindow() { if (anim != null) anim.cancel(); super.onDetachedFromWindow(); }

        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getMode(h) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(h) : px(16) + rows * px(66));
        }

        @Override protected void onDraw(Canvas c) {
            int base = dark ? 0xFF2A2B31 : 0xFFE9EBEE;
            p.setColor(MenuViews.withAlpha(base, pulse));
            float y = px(16), w = getWidth(), rad = px(6);
            for (int i = 0; i < rows && y < getHeight(); i++) {
                float t = 0.45f + 0.25f * ((i * 37) % 10) / 10f;          // varying widths
                r.set(px(16), y, px(16) + (w - px(100)) * t + px(40), y + px(14));
                c.drawRoundRect(r, rad, rad, p);
                r.set(px(16), y + px(22), px(16) + (w - px(100)) * (t * 0.6f), y + px(32));
                c.drawRoundRect(r, rad, rad, p);
                r.set(w - px(52), y + px(4), w - px(16), y + px(26));
                c.drawRoundRect(r, rad, rad, p);
                y += px(66);
            }
        }
    }

    Skeleton skeleton(int rows) { return new Skeleton(rows); }

    // ---------------------------------------------------------------- side menu over us

    @Override public void onDrawerSlide(View v, float off) { cover.scrim = off; cover.invalidate(); }
    @Override public void onDrawerOpened(View v) { hideKeyboard(); }
    @Override public void onDrawerClosed(View v) { cover.scrim = 0; cover.invalidate(); }
    @Override public void onDrawerStateChanged(int state) { }

    final class Cover extends FrameLayout {
        float scrim;
        private final Paint paint = new Paint();
        Cover(Context c) { super(c); setWillNotDraw(false); }

        @Override protected void dispatchDraw(Canvas c) {
            super.dispatchDraw(c);
            if (scrim > 0) {
                paint.setColor(Math.round(HALF_SCRIM_ALPHA * scrim) << 24);
                c.drawRect(0, 0, getWidth(), getHeight(), paint);
            }
        }

        @Override protected void onConfigurationChanged(Configuration c) {
            super.onConfigurationChanged(c);
            boolean d = (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            if (d == dark) return;
            style();
            removeAllViews();
            refreshers.clear();
            pill = null;
            bottomInset = -1;
            built = shown;
            if (shown) build();
        }
    }

    // ---------------------------------------------------------------- looks

    private void style() {
        dp = Scale.dp(ctx);
        dark = (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        boolean blk = dark && Theme.black();
        cBg = blk ? 0xFF000000 : dark ? 0xFF151519 : 0xFFFFFFFF;
        cText = dark ? 0xFFFFFFFF : 0xFF011423;
        cSub = dark ? 0xFFACACAF : 0xFF6E6E71;
        cLine = blk ? 0xFF1C1C21 : dark ? 0xFF2A2A30 : 0xFFE6E8EB;
        cGroup = blk ? 0xFF0E0E11 : dark ? 0xFF1E1E23 : 0xFFF0F0F0;
        cCard = blk ? 0xFF16171B : dark ? 0xFF22232A : 0xFFF1F4F8;
        styledVersion = Theme.version;
        cAccent = dark ? MenuViews.ACCENT_DARK : MenuViews.ACCENT;
        cOnAccent = dark ? 0xFF0B1A2A : Color.WHITE;
        if (sans == null) {
            sans = font("OpenSans-Regular.ttf", Typeface.DEFAULT);
            sansSemi = font("OpenSans-Semibold.ttf", Typeface.DEFAULT_BOLD);
            faRegular = font("fa-regular-400.ttf", Typeface.DEFAULT);
            faSolid = font("fa-solid-900.ttf", Typeface.DEFAULT);
        }
    }

    int px(float v) { return Math.round(v * dp); }

    private Typeface font(String asset, Typeface fallback) {
        try { return Typeface.createFromAsset(ctx.getAssets(), asset); } catch (Throwable t) { return fallback; }
    }

    TextView text(CharSequence s, float sp, Typeface tf, int color) {
        TextView t = new TextView(ctx);
        t.setText(s);
        Scale.text(t, sp);
        t.setTypeface(tf);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** A rounded option, filled when on. */
    TextView chip(String s) {
        TextView t = text(s, 14, sansSemi, cAccent);
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(14), px(7), px(14), px(7));
        setChip(t, false);
        return t;
    }

    void setChip(TextView t, boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(px(16));
        if (on) g.setColor(cAccent); else g.setStroke(px(1.2f), MenuViews.withAlpha(cAccent, 0.55f));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(MenuViews.withAlpha(cAccent, 0.25f)), g, null));
        t.setTextColor(on ? cOnAccent : cAccent);
    }

    Drawable ripple() {
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x22FFFFFF : 0x14000000), null, new ColorDrawable(Color.WHITE));
    }

    void hideKeyboard() {
        View f = act.getCurrentFocus();
        android.view.inputmethod.InputMethodManager imm = ctx.getSystemService(android.view.inputmethod.InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow((f != null ? f : cover).getWindowToken(), 0);
        if (f != null && cover.findFocus() == f) f.clearFocus();
    }

    void toast(String s) { android.widget.Toast.makeText(ctx, s, android.widget.Toast.LENGTH_SHORT).show(); }

    /** Material "menu" (three lines), in the toolbar's text colour. */
    static final class MenuDrawable extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;
        private final float k;
        MenuDrawable(float dp) { size = Math.round(24 * dp); k = dp; p.setColor(Color.WHITE); }
        void setColor(int c) { p.setColor(c); invalidateSelf(); }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float x = b.left + (b.width() - size) / 2f, y = b.top + (b.height() - size) / 2f;
            for (int i = 0; i < 3; i++) c.drawRect(x + 3 * k, y + (6 + 5 * i) * k, x + 21 * k, y + (8 + 5 * i) * k, p);
        }
        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}

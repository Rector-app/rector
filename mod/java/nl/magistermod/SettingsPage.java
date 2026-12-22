package nl.magistermod;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.drawerlayout.widget.DrawerLayout;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

/**
 * "Instellingen" (the side menu's "Mijn gegevens" row) as a page of the app itself.
 *
 * MAUI opens its own Mijn gegevens page, and this covers that page's content (everything
 * below the toolbar) with the settings. The toolbar stays MAUI's: the hamburger opens
 * the side menu as on every page, only the title says "Instellingen". The cover is a
 * content child of the DrawerLayout, so the side menu slides over it like over any page.
 *
 * Sub-pages (Mijn gegevens itself, Afkortingen vakken / docenten) put a back arrow in
 * the toolbar instead of the hamburger, and Android back goes back to Instellingen.
 * When MAUI shows another page (another menu item, a shortcut, ...), its title changes
 * and the cover goes away.
 */
final class SettingsPage implements ViewTreeObserver.OnGlobalLayoutListener, DrawerLayout.DrawerListener {
    static final int ROOT = 0, SUBJ = 1, TEACH = 2, MIJN = 3, SW = 4, SW_EDIT = 5, DEV = 6, LICENSE = 7, NOTICES = 8;
    static final String TITLE = "Instellingen", TITLE_SUBJ = "Afkortingen vakken", TITLE_TEACH = "Afkortingen docenten",
        TITLE_SW = "Indeling studiewijzers", TITLE_SW_EDIT = "Studiewijzer aanpassen", TITLE_DEV = "Testmeldingen",
        TITLE_LICENSE = "Licentie", TITLE_NOTICES = "Open-source licenties";
    /** DrawerLayout's scrim (0x99 black) is drawn after each content child, so over our
     *  cover too: two layers of 0x5E give the same darkness as one of 0x99. */
    private static final int SCRIM = 0x99000000, HALF_SCRIM_ALPHA = 0x5E;
    private static SettingsPage active;

    private final Activity act;
    private final Context ctx;
    private final DrawerLayout drawer;
    private final Cover cover;
    private final ArrayList<Integer> stack = new ArrayList<>();
    private final HashMap<Integer, ScrollView> screens = new HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OnBackPressedCallback back;
    private WeakReference<View> toolbar = new WeakReference<>(null);
    private String mauiTitle;            // MAUI's title of its Mijn gegevens page (null: not there yet)
    private final String preTitle;       // the title of the page before
    private final long openedAt = SystemClock.uptimeMillis();
    private WeakReference<ImageButton> navButton = new WeakReference<>(null);
    private Drawable savedNav;
    private CharSequence savedNavDesc;
    private final ArrowDrawable arrow;
    private int bottomPad = -1;
    private boolean closed;

    private float dp;
    private boolean dark;
    private int cBg, cText, cSub, cLine, cGroup, cAccent;
    private Typeface sans, sansSemi, faRegular, faSolid;
    private LinearLayout list;
    private TextView status;
    private View permissionRow;

    static boolean isOurTitle(String t) {
        if (t == null) return false;
        for (String o : new String[] { TITLE, TITLE_SUBJ, TITLE_TEACH, TITLE_SW, TITLE_SW_EDIT, TITLE_DEV, TITLE_LICENSE, TITLE_NOTICES }) if (o.equalsIgnoreCase(t.trim())) return true;
        return false;
    }

    static boolean isOpen() { return active != null && !active.closed; }

    /** Another page of ours opens (Opdrachten, ...): make way, with the app's title back. */
    static void closeActive() { if (active != null && !active.closed) active.close(true); }

    /**
     * Show Instellingen in activity a. {@code there}: MAUI already shows its Mijn gegevens
     * page (under us, or as our sub-page). False if the page can't be shown (no menu).
     */
    static boolean open(Activity a, boolean there) {
        try {
            DrawerLayout d = Sidebar.drawer();
            if (a == null || d == null || !d.isAttachedToWindow()) return false;
            if (active != null && !active.closed) {
                if (active.drawer == d && active.cover.isAttachedToWindow()) { active.reset(); return true; }
                active.close(false);
            }
            active = new SettingsPage(a, d, there);
            return true;
        } catch (Throwable t) {
            Log.w("Rector", "settings page", t);
            return false;
        }
    }

    private SettingsPage(Activity a, DrawerLayout d, boolean there) {
        act = a;
        ctx = a;
        drawer = d;
        initStyle();
        arrow = new ArrowDrawable(dp);
        cover = new Cover(ctx);
        Theme.mine(cover);
        cover.setFitsSystemWindows(true);           // DrawerLayout then leaves its margins alone
        cover.setOnApplyWindowInsetsListener((v, in) -> CoverPage.consumed(in));
        cover.setClickable(true);
        ViewGroup.MarginLayoutParams lp = new ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.topMargin = toolbarBottom();
        d.addView(cover, Math.min(1, d.getChildCount()), lp);
        d.setScrimColor(HALF_SCRIM_ALPHA << 24);
        d.addDrawerListener(this);
        d.getViewTreeObserver().addOnGlobalLayoutListener(this);

        TextView t = titleView();
        preTitle = t == null ? "" : t.getText().toString();
        if (there) mauiTitle = isOurTitle(preTitle) ? MenuAdapter.MIJN_GEGEVENS : preTitle;

        back = new OnBackPressedCallback(false) {
            @Override public void handleOnBackPressed() { if (Sidebar.isDrawerOpen()) Sidebar.closeDrawer(); else pop(); }
        };
        if (a instanceof ComponentActivity) ((ComponentActivity) a).getOnBackPressedDispatcher().addCallback(back);

        stack.add(ROOT);
        show();
    }

    // ---------------------------------------------------------------- navigation

    private int top() { return stack.get(stack.size() - 1); }

    private void push(int s) {
        if (closed) return;
        stack.add(s);
        show();
    }

    private void pop() {
        if (closed || stack.size() <= 1) return;
        stack.remove(stack.size() - 1);
        show();
    }

    private void reset() {
        while (stack.size() > 1) stack.remove(stack.size() - 1);
        show();
    }

    private void show() {
        int s = top();
        hideKeyboard();
        flushAbbr();
        if (s == MIJN) {
            cover.setVisibility(View.GONE);
        } else {
            ScrollView sv = screens.get(s);
            if (sv == null || s != ROOT) {               // abbreviations: the names seen until now
                sv = build(s);
                screens.put(s, sv);
            }
            if (sv.getParent() != cover) {
                cover.removeAllViews();
                cover.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            bottomPad = -1;
            cover.setVisibility(View.VISIBLE);
            if (s == ROOT) refresh();
        }
        back.setEnabled(stack.size() > 1);
        onGlobalLayout();
    }

    private ScrollView build(int s) {
        ScrollView sv = new ScrollView(ctx);
        sv.setClipToPadding(false);
        sv.setBackgroundColor(cBg);
        list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        if (s == ROOT) build();
        else if (s == SW) buildSw();
        else if (s == SW_EDIT) buildSwEdit(swTitle);
        else if (s == DEV) buildDev();
        else if (s == LICENSE) buildLegal("LICENSE");
        else if (s == NOTICES) buildLegal("THIRD_PARTY_NOTICES");
        else buildAbbr(s == SUBJ ? Abbr.SUBJECTS : Abbr.TEACHERS);
        return sv;
    }

    private String wantedTitle() {
        switch (top()) {
            case SUBJ: return TITLE_SUBJ;
            case TEACH: return TITLE_TEACH;
            case SW: return TITLE_SW;
            case SW_EDIT: return TITLE_SW_EDIT;
            case DEV: return TITLE_DEV;
            case LICENSE: return TITLE_LICENSE;
            case NOTICES: return TITLE_NOTICES;
            case MIJN: return mauiTitle;
            default: return TITLE;
        }
    }

    private void close(boolean restoreTitle) {
        if (closed) return;
        closed = true;
        if (active == this) active = null;
        hideKeyboard();
        flushAbbr();
        try {
            if (cover.getParent() instanceof ViewGroup) ((ViewGroup) cover.getParent()).removeView(cover);
            drawer.removeDrawerListener(this);
            drawer.setScrimColor(SCRIM);
            ViewTreeObserver vto = drawer.getViewTreeObserver();
            if (vto.isAlive()) vto.removeOnGlobalLayoutListener(this);
            back.remove();
            ImageButton nb = navButton.get();
            if (nb != null && nb.getDrawable() == arrow) restoreNav(nb);
            View tb = toolbar.get();
            if (tb != null) CoverPage.hideActions(tb, false);
            TextView t = titleView();
            if (restoreTitle && t != null && mauiTitle != null && isOurTitle(t.getText().toString())) t.setText(mauiTitle);
        } catch (Throwable e) {
            Log.w("Rector", "settings page close", e);
        }
    }

    // ---------------------------------------------------------------- following MAUI

    @Override public void onGlobalLayout() {
        if (closed) return;
        try { follow(); } catch (Throwable t) { Log.w("Rector", "settings page", t); }
    }

    private void follow() {
        if (!cover.isAttachedToWindow() && SystemClock.uptimeMillis() - openedAt > 500) { close(false); return; }
        View tb = toolbar();
        // below the toolbar
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) cover.getLayoutParams();
        int top = toolbarBottom();
        if (lp != null && top > 0 && lp.topMargin != top) { lp.topMargin = top; cover.setLayoutParams(lp); }
        // room for the navigation bar / keyboard at the bottom
        WindowInsets wi = drawer.getRootWindowInsets();
        ScrollView sv = cover.getChildCount() > 0 ? (ScrollView) cover.getChildAt(0) : null;
        if (wi != null && sv != null) {
            int[] dl = new int[2];
            drawer.getLocationInWindow(dl);
            int below = act.getWindow().getDecorView().getHeight() - (dl[1] + drawer.getHeight());
            int need = CoverPage.bottomInset(wi);
            int pad = Math.max(0, need - below);
            if (pad != bottomPad) {
                boolean grew = pad > bottomPad && bottomPad >= 0;
                bottomPad = pad;
                sv.setPadding(0, 0, 0, pad + px(16));
                View f = grew ? sv.findFocus() : null;
                if (f != null) main.post(() -> { Rect r = new Rect(); f.getDrawingRect(r); r.bottom += px(24); f.requestRectangleOnScreen(r, false); });
            }
        }
        if (tb == null) return;
        // the title: ours, or MAUI's going to another page
        TextView t = titleView();
        if (t != null) {
            String cur = t.getText().toString();
            if (mauiTitle == null) {                         // waiting for MAUI's Mijn gegevens page
                if (!isOurTitle(cur) && !cur.equals(preTitle)) mauiTitle = cur;
                else if (SystemClock.uptimeMillis() - openedAt > 4000) mauiTitle = isOurTitle(cur) ? MenuAdapter.MIJN_GEGEVENS : cur;
            } else if (!isOurTitle(cur) && !cur.equals(mauiTitle)) {
                close(false);                                // MAUI shows another page now
                return;
            }
            String want = wantedTitle();
            if (want != null && !cur.equals(want)) t.setText(want);
        }
        // MAUI's buttons of its Mijn gegevens page ("Wijzig") only on that page
        CoverPage.hideActions(tb, top() != MIJN);
        // hamburger or back arrow
        ImageButton nb = navButton(tb);
        if (nb != null) {
            if (stack.size() > 1 && nb.getDrawable() != arrow) {
                savedNav = nb.getDrawable();
                savedNavDesc = nb.getContentDescription();
                arrow.setColor(t != null ? t.getCurrentTextColor() : Color.WHITE);
                nb.setImageDrawable(arrow);
                nb.setContentDescription("Terug");
                nb.setOnClickListener(v -> { if (stack.size() > 1) pop(); else drawer.openDrawer(Gravity.START); });
                // MAUI puts its own click listener back now and then (then the arrow opened the menu): take the tap before it
                nb.setOnTouchListener((v, e) -> {
                    if (closed || stack.size() <= 1 || nb.getDrawable() != arrow) return false;
                    int act = e.getActionMasked();
                    v.setPressed(act == android.view.MotionEvent.ACTION_DOWN || act == android.view.MotionEvent.ACTION_MOVE);
                    if (act == android.view.MotionEvent.ACTION_UP) pop();
                    return true;
                });
            } else if (stack.size() <= 1 && nb.getDrawable() == arrow) {
                restoreNav(nb);
            }
        }
    }

    private void restoreNav(ImageButton nb) {
        nb.setOnTouchListener(null);
        nb.setImageDrawable(savedNav);
        nb.setContentDescription(savedNavDesc);
        nb.setOnClickListener(v -> drawer.openDrawer(Gravity.START));     // what the hamburger does
    }

    private View toolbar() {
        View tb = toolbar.get();
        if (tb != null && tb.isAttachedToWindow()) return tb;
        tb = drawer.getChildCount() > 0 ? findToolbar(drawer.getChildAt(0)) : null;
        toolbar = new WeakReference<>(tb);
        navButton = new WeakReference<>(null);
        return tb;
    }

    /** Where the content below the toolbar (and its app bar) starts, in DrawerLayout coordinates. */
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

    /** The toolbar's title: its biggest text. */
    private TextView titleView() {
        View tb = toolbar();
        return tb == null ? null : biggestText(tb, null);
    }

    static TextView biggestText(View v, TextView best) {
        if (v.getVisibility() != View.VISIBLE) return best;
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            if (t.getText() != null && t.getText().length() > 1 && (best == null || t.getTextSize() > best.getTextSize())) return t;
            return best;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) best = biggestText(g.getChildAt(i), best);
        }
        return best;
    }

    private ImageButton navButton(View tb) {
        ImageButton nb = navButton.get();
        if (nb != null && nb.getParent() == tb) return nb;
        nb = null;
        if (tb instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) tb;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c instanceof ImageButton && c.getVisibility() == View.VISIBLE && c.getLeft() < g.getWidth() / 3) { nb = (ImageButton) c; break; }
            }
        }
        navButton = new WeakReference<>(nb);
        return nb;
    }

    private static View findToolbar(View v) {
        for (Class<?> c = v.getClass(); c != null; c = c.getSuperclass()) {
            String n = c.getName();
            if (n.equals("androidx.appcompat.widget.Toolbar") || n.equals("android.widget.Toolbar")) return v.isShown() ? v : null;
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

    // ---------------------------------------------------------------- side menu over us

    @Override public void onDrawerSlide(View v, float off) { cover.scrim = off; cover.invalidate(); }
    @Override public void onDrawerOpened(View v) { hideKeyboard(); }
    @Override public void onDrawerClosed(View v) { cover.scrim = 0; cover.invalidate(); }
    @Override public void onDrawerStateChanged(int state) { }

    /** Our page: the settings list, the side menu's scrim, theme changes. */
    private final class Cover extends FrameLayout {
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

        @Override public void onWindowFocusChanged(boolean focus) {
            super.onWindowFocusChanged(focus);
            if (focus && !closed && top() == ROOT) refresh();     // e.g. back from the permission dialog
        }

        @Override protected void onConfigurationChanged(Configuration c) {
            super.onConfigurationChanged(c);
            boolean d = (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            if (d == dark || closed) return;
            initStyle();                                       // light <-> dark: build again
            screens.clear();
            cover.removeAllViews();
            show();
        }
    }

    /** Material "arrow back", in the toolbar's text colour. */
    static final class ArrowDrawable extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int size;

        ArrowDrawable(float dp) {
            size = Math.round(24 * dp);
            float k = dp;
            path.moveTo(20 * k, 11 * k); path.lineTo(7.83f * k, 11 * k); path.lineTo(13.42f * k, 5.41f * k);
            path.lineTo(12 * k, 4 * k); path.lineTo(4 * k, 12 * k); path.lineTo(12 * k, 20 * k);
            path.lineTo(13.41f * k, 18.59f * k); path.lineTo(7.83f * k, 13 * k); path.lineTo(20 * k, 13 * k); path.close();
            p.setColor(Color.WHITE);
        }
        void setColor(int c) { p.setColor(c); invalidateSelf(); }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            c.save();
            c.translate(b.left + (b.width() - size) / 2f, b.top + (b.height() - size) / 2f);
            c.drawPath(path, p);
            c.restore();
        }
        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ---------------------------------------------------------------- content

    private void initStyle() {
        dp = Scale.dp(ctx);
        dark = (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        // the app's theme colours (MagisterLoLight / MagisterLoDark)
        boolean blk = dark && Theme.black();
        cBg = blk ? 0xFF000000 : dark ? 0xFF151519 : 0xFFFFFFFF;
        cText = dark ? 0xFFFFFFFF : 0xFF011423;
        cSub = dark ? 0xFFACACAF : 0xFF6E6E71;
        cLine = blk ? 0xFF1C1C21 : dark ? 0xFF2A2A30 : 0xFFE0E0E0;
        cGroup = blk ? 0xFF0E0E11 : dark ? 0xFF1E1E23 : 0xFFF0F0F0;
        cAccent = dark ? MenuViews.ACCENT_DARK : MenuViews.ACCENT;
        if (sans == null) {
            sans = font("OpenSans-Regular.ttf", Typeface.DEFAULT);
            sansSemi = font("OpenSans-Semibold.ttf", Typeface.DEFAULT_BOLD);
            faRegular = font("fa-regular-400.ttf", Typeface.DEFAULT);
            faSolid = font("fa-solid-900.ttf", Typeface.DEFAULT);
        }
        if (cover != null) cover.setBackgroundColor(cBg);
    }

    /** Android's question (13 and up), or its settings page where you can turn them on. */
    private void askNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            // after two refusals Android no longer shows its question: then its settings page
            if (act.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                act.requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 1);
                return;
            }
        }
        openNotificationSettings();
    }

    private void openNotificationSettings() {
        try {
            act.startActivity(new android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.getPackageName()));
        } catch (Throwable t) { toast("Openen lukte niet"); }
    }

    private void refresh() {
        if (permissionRow != null) {
            permissionRow.setVisibility(Notify.allowed(ctx) ? View.GONE : View.VISIBLE);
        }
        updateStatus();
        Checker.ensure(ctx);
    }

    private void hideKeyboard() {
        View f = cover == null ? null : cover.findFocus();
        if (f == null) return;
        android.view.inputmethod.InputMethodManager imm = ctx.getSystemService(android.view.inputmethod.InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
        f.clearFocus();
    }

    private void flushAbbr() {
        main.removeCallbacks(pushAbbr);
        pushAbbr.run();
    }

    private void build() {
        // what Magister itself has, and below it, clearly apart, what Rector adds
        section("Magister", "Uit de gewone Magister-app", false);
        group("Account");
        row("\uf007", "Mijn gegevens", "Je persoonlijke gegevens", chevron(), v -> push(MIJN), false);

        section("Rector", "Toegevoegd door Rector, niet in de gewone Magister-app", true);
        String newer = UpdateReceiver.available(ctx);
        if (newer != null) {
            group("Update");
            row("\uf019", newer, "Tik om de Rector Patcher te openen", chevron(), v -> UpdateReceiver.openPatcher(act), false);
        }
        group("Kleur");
        buildColours();

        group("Weergave");
        buildLooks();

        group("Afkortingen");
        row("\uf02d", "Vakken", "Korte vaknamen in de weekweergave, meldingen en widget", chevron(),
            v -> push(SUBJ), true);
        row("\uf51c", "Docenten", "Korte docentnamen, zoals DOEJ voor John Doe", chevron(),
            v -> push(TEACH), false);

        group("Studiewijzers");
        row("\uf5da", "Vak en periode", "Zet een studiewijzer bij een ander vak of een andere periode", chevron(),
            v -> push(SW), false);

        group("Meldingen");
        permissionRow = (View) row("\uf0f3", "Meldingen staan uit", "Tik om meldingen van Rector toe te staan", null,
            v -> askNotifications(), true).getParent();

        Switch sw = new Switch(ctx);
        sw.setChecked(Store.notifyCancelled(ctx));
        tint(sw);
        sw.setOnCheckedChangeListener((s, on) -> { Store.putSetting(ctx, "cancelled", on); Checker.forgetWhatIsOff(ctx); Checker.schedule(ctx); });
        row("\uf273", "Uitgevallen lessen", "Melding als een les vervalt", sw, v -> sw.toggle(), true);

        // grades: Aan / Uit / Vanaf, and the minimum when "Vanaf"
        LinearLayout gradeCol = new LinearLayout(ctx);
        gradeCol.setOrientation(LinearLayout.VERTICAL);
        Segments seg = new Segments(new String[] { "Aan", "Uit", "Vanaf…" });
        LinearLayout minRow = stepper();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(36));
        lp.topMargin = px(10);
        gradeCol.addView(seg, lp);
        gradeCol.addView(minRow);
        Runnable sync = () -> {
            int m = Store.gradeMode(ctx);
            seg.select(m == Store.GRADES_ON ? 0 : m == Store.GRADES_OFF ? 1 : 2);
            minRow.setVisibility(m == Store.GRADES_ABOVE ? View.VISIBLE : View.GONE);
        };
        seg.onPick = i -> {
            Store.putSetting(ctx, "grades", i == 0 ? Store.GRADES_ON : i == 1 ? Store.GRADES_OFF : Store.GRADES_ABOVE);
            Checker.forgetWhatIsOff(ctx);
            Checker.schedule(ctx);
            MenuViews.tick(seg);
            sync.run();
        };
        sync.run();
        View gr = row("\uf005", "Nieuwe cijfers", "Melding bij een nieuw cijfer", null, null, true);
        ((LinearLayout) ((ViewGroup) gr).getChildAt(1)).addView(gradeCol);

        String[] icons = { "\uf0ec", "\uf46d", "\uf736", "\uf274" };
        for (int k = 0; k < Notify.KINDS.length; k++) {
            final String[] kind = Notify.KINDS[k];
            Switch ks = new Switch(ctx);
            ks.setChecked(Notify.on(ctx, kind[0]));
            tint(ks);
            ks.setOnCheckedChangeListener((x, on) -> { Notify.set(ctx, kind[0], on); Checker.forgetWhatIsOff(ctx); Checker.schedule(ctx); });
            row(icons[k], kind[2], kind[3], ks, v -> ks.toggle(), true);
        }
        row("\uf1de", "Geluid en trillen per soort", "In de meldingsinstellingen van Android", chevron(), v -> {
            Checker.channels(ctx);
            Notify.channels(ctx);
            openNotificationSettings();
        }, true);

        View check = row("\uf2f1", "Nu controleren", "", null, v -> {
            Checker.now(ctx);
            status.setText("Bezig met controleren…");
            main.postDelayed(this::updateStatus, 5000);
            main.postDelayed(this::updateStatus, 12000);
        }, true);
        status = (TextView) ((LinearLayout) ((ViewGroup) check).getChildAt(1)).getChildAt(1);

        TextView how = text("Op schooldagen wordt tussen 6:00 en 8:30 elk kwartier gecontroleerd, daarna elk half uur, "
            + "'s avonds elk uur en 's nachts niet. In het weekend en op dagen zonder lessen om de twee uur.", 13, sans, cSub);
        how.setPadding(px(20), px(14), px(20), px(8));
        list.addView(how);

        group("Back-up");
        row("\uf56e", "Instellingen exporteren", "Naar een bestand, voor een nieuwe telefoon of om te delen", chevron(), v -> exportSettings(), true);
        row("\uf56f", "Instellingen importeren", "Uit een eerder geëxporteerd bestand", chevron(), v -> importSettings(), true);
        TextView bk = text("Back-ups van Android nemen je instellingen ook mee. "
            + "Je inlog en je gegevens van school gaan nooit mee: daarvoor log je na het terugzetten opnieuw in.", 13, sans, cSub);
        bk.setLineSpacing(0, 1.15f);
        bk.setPadding(px(20), px(12), px(20), px(8));
        list.addView(bk);

        group("Over Rector");
        row("\uf15c", "Licentie", "Wat je met Rector mag doen", chevron(), v -> push(LICENSE), true);
        row("\uf121", "Open-source licenties", "Onderdelen van anderen in Rector en de patcher", chevron(), v -> push(NOTICES), false);

        // Ontwikkelaar: hidden until the small link at the very bottom turns it on (remembered)
        android.content.SharedPreferences sp = ctx.getSharedPreferences(Prewarm.PREFS, android.content.Context.MODE_PRIVATE);
        LinearLayout dev = new LinearLayout(ctx), outer = list;
        dev.setOrientation(LinearLayout.VERTICAL);
        list = dev;
        group("Ontwikkelaar");
        row("\uf0c3", "Testmeldingen", "Stuur jezelf een melding van elk soort, met je eigen inhoud", chevron(), v -> push(DEV), false);
        row("\uf4ad", "Feedbackvraag tonen", "De vraag die af en toe verschijnt", null, v -> Feedback.ask(act), true);
        row("\uf53f", "Kleurvraag tonen", "De vraag na een update of de eerste keer", null, v -> Accent.ask(act), false);
        list = outer;
        list.addView(dev);
        boolean on = sp.getBoolean("dev_on", false);
        dev.setVisibility(on ? View.VISIBLE : View.GONE);
        TextView toggle = text(on ? "Ontwikkelaarsopties verbergen" : "Ontwikkelaarsopties", 12, sans, cSub);
        toggle.setAlpha(0.6f);
        toggle.setGravity(android.view.Gravity.CENTER);
        toggle.setPadding(px(20), px(28), px(20), px(20));
        toggle.setOnClickListener(v -> {
            boolean now = dev.getVisibility() != View.VISIBLE;
            sp.edit().putBoolean("dev_on", now).apply();
            dev.setVisibility(now ? View.VISIBLE : View.GONE);
            toggle.setText(now ? "Ontwikkelaarsopties verbergen" : "Ontwikkelaarsopties");
        });
        list.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
    }

    // ---------------------------------------------------------------- licences

    /** A licence file from the public repo (the bundle puts it in assets/mod/), as text. */
    private void buildLegal(String file) {
        String txt;
        try (java.io.InputStream in = ctx.getAssets().open("mod/" + file)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            txt = reflow(out.toString("UTF-8"));
        } catch (Throwable e) {
            txt = "https://github.com/Rector-app/rector/blob/main/" + file;
        }
        TextView t = text(txt, 14, sans, cText);
        t.setLineSpacing(0, 1.2f);
        t.setTextIsSelectable(true);
        t.setPadding(px(20), px(16), px(20), px(24));
        list.addView(t, new LinearLayout.LayoutParams(-1, -2));
    }

    /** The files are wrapped at 72 columns: each paragraph becomes one line again, except where a
     *  list item ("- ", "1. ", "(a) ") or a numbered heading starts. "====" rules are dropped.
     *  Same as the patcher's MainActivity.reflow. */
    static String reflow(String txt) {
        StringBuilder out = new StringBuilder();
        for (String para : txt.trim().split("\\n\\s*\\n")) {
            StringBuilder p = new StringBuilder();
            String prev = "";
            for (String line : para.split("\\n")) {
                String l = line.trim();
                if (l.isEmpty() || l.matches("[=*]+")) continue;
                boolean item = l.matches("(\\([a-z0-9]+\\)|[0-9]+\\.|[-*•]) .*");
                boolean heading = prev.matches("[0-9]+\\. .*[^.,;:]") && prev.length() < 72;
                if (p.length() > 0) p.append(item || heading ? "\n" : " ");
                p.append(l);
                prev = l;
            }
            if (p.length() == 0) continue;
            if (out.length() > 0) out.append("\n\n");
            out.append(p);
        }
        return out.toString();
    }

    // ---------------------------------------------------------------- developer: test notifications

    /** A field of a test notification: typed text, or one of some options. */
    private static final class DevField {
        final String key, label, def;
        final String[] options;
        DevField(String key, String label, String def) { this(key, label, def, null); }
        DevField(String key, String label, String def, String[] options) { this.key = key; this.label = label; this.def = def; this.options = options; }
    }

    private static final String[] DEV_KINDS = { "Uitgevallen les", "Nieuw cijfer", "Roosterwijziging", "Opdracht", "Activiteit", "Afwezigheid" };
    private static final String[] DEV_DAYS = { "Vandaag", "Morgen", "Overmorgen" };
    private static final String[] DEV_ABSENCE = { "Afwezig", "Te laat", "Ziek", "Uitgestuurd", "Huiswerk vergeten", "Materiaal vergeten" };
    private static final int[] DEV_ABSENCE_TYPE = { 1, 2, 3, 4, 8, 7 };
    /** What you typed or chose (kind.key -> value), kept while the app runs. */
    private static final HashMap<String, String> devValues = new HashMap<>();
    private static int devKind, devCount;

    private static DevField[] devFields(int kind) {
        switch (kind) {
            case 0: return new DevField[] { new DevField("vak", "Vak", "Wiskunde B"), new DevField("docent", "Docent", "DOEJ"),
                new DevField("lokaal", "Lokaal", "A204"), new DevField("uur", "Lesuur", "3"), new DevField("tijd", "Begintijd", "10:15"),
                new DevField("dag", "Dag", DEV_DAYS[1], DEV_DAYS) };
            case 1: return new DevField[] { new DevField("vak", "Vak", "Biologie"), new DevField("cijfer", "Cijfer", "7,8"),
                new DevField("wat", "Omschrijving", "Toets hoofdstuk 4"), new DevField("weging", "Weging", "2") };
            case 2: return new DevField[] { new DevField("soort", "Wat veranderde", "Ander lokaal", new String[] { "Ander lokaal", "Andere tijd", "Allebei" }),
                new DevField("vak", "Vak", "Engels"), new DevField("lokaal", "Nieuw lokaal", "B112"), new DevField("oudlokaal", "Oud lokaal", "A204"),
                new DevField("tijd", "Nieuwe begintijd", "11:05"), new DevField("oudtijd", "Oude begintijd", "10:15"),
                new DevField("dag", "Dag", DEV_DAYS[1], DEV_DAYS) };
            case 3: return new DevField[] { new DevField("soort", "Soort", "Nieuw", new String[] { "Nieuw", "Deadline", "Beoordeeld" }),
                new DevField("titel", "Titel", "Verslag practicum"), new DevField("vak", "Vak", "Scheikunde"),
                new DevField("beoordeling", "Beoordeling (bij Beoordeeld; leeg is alleen feedback)", "8,5"),
                new DevField("tijd", "Inleveren om", "23:59"), new DevField("dag", "Dag", DEV_DAYS[1], DEV_DAYS) };
            case 4: return new DevField[] { new DevField("soort", "Soort", "Geopend", new String[] { "Geopend", "Sluit bijna" }),
                new DevField("titel", "Titel", "Keuzemiddag december"), new DevField("tijd", "Inschrijven tot", "16:00"),
                new DevField("dag", "Dag", DEV_DAYS[1], DEV_DAYS) };
            default: return new DevField[] { new DevField("soort", "Soort", DEV_ABSENCE[0], DEV_ABSENCE),
                new DevField("les", "Les", "wiB - DOEJ"), new DevField("uur", "Lesuur", "3"),
                new DevField("geoorloofd", "Geoorloofd", "Nee", new String[] { "Nee", "Ja" }), new DevField("dag", "Dag", DEV_DAYS[0], DEV_DAYS) };
        }
    }

    private static String devGet(int kind, DevField f) {
        String v = devValues.get(kind + "." + f.key);
        return v != null ? v : f.def;
    }

    private void buildDev() {
        TextView how = text("Stuur jezelf een melding zoals Rector die stuurt, om te zien hoe hij eruitziet. "
            + "Tik op de melding om de bijbehorende pagina te openen. Testmeldingen komen ook als dat soort uit staat in Instellingen.", 13, sans, cSub);
        how.setLineSpacing(0, 1.15f);
        how.setPadding(px(20), px(16), px(20), px(8));
        list.addView(how);

        group("Soort melding");
        StudiewijzerOwn.Flow kinds = new StudiewijzerOwn.Flow(ctx, px(8));
        kinds.setPadding(px(20), px(12), px(20), px(14));
        TextView[] kc = new TextView[DEV_KINDS.length];
        list.addView(kinds);

        group("Inhoud");
        Runnable[] fill = new Runnable[1];
        row("\uf522", "Willekeurig invullen", "Een les uit je rooster (vak, docent, lokaal, tijd) en lorem ipsum voor de rest", null, v -> {
            devRandom(devKind);
            MenuViews.tick(v);
            fill[0].run();
        }, true);
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(px(20), px(6), px(20), px(14));
        list.addView(form);

        fill[0] = () -> {
            hideKeyboard();
            for (int i = 0; i < kc.length; i++) setChip(kc[i], i == devKind);
            form.removeAllViews();
            final int kind = devKind;
            for (DevField f : devFields(kind)) {
                TextView lab = text(f.label, 13, sans, cSub);
                lab.setPadding(0, px(12), 0, f.options != null ? px(8) : 0);
                form.addView(lab);
                if (f.options != null) {
                    StudiewijzerOwn.Flow opts = new StudiewijzerOwn.Flow(ctx, px(8));
                    TextView[] oc = new TextView[f.options.length];
                    Runnable sync = () -> { for (int i = 0; i < oc.length; i++) setChip(oc[i], f.options[i].equals(devGet(kind, f))); };
                    for (int i = 0; i < f.options.length; i++) {
                        final String o = f.options[i];
                        oc[i] = chip(o, false);
                        oc[i].setOnClickListener(v -> { devValues.put(kind + "." + f.key, o); MenuViews.tick(v); sync.run(); });
                        opts.addView(oc[i]);
                    }
                    sync.run();
                    form.addView(opts);
                } else {
                    android.widget.EditText e = new android.widget.EditText(ctx);
                    e.setSingleLine(true);
                    Scale.text(e, 16);
                    e.setTypeface(sans);
                    e.setTextColor(cText);
                    e.setText(devGet(kind, f));
                    e.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
                    e.setBackgroundTintList(ColorStateList.valueOf(MenuViews.withAlpha(cAccent, 0.7f)));
                    e.addTextChangedListener(new android.text.TextWatcher() {
                        @Override public void beforeTextChanged(CharSequence x, int a, int b2, int c) { }
                        @Override public void onTextChanged(CharSequence x, int a, int b2, int c) { }
                        @Override public void afterTextChanged(android.text.Editable ed) { devValues.put(kind + "." + f.key, ed.toString()); }
                    });
                    e.setOnEditorActionListener((tv, id, ev) -> { hideKeyboard(); tv.clearFocus(); return true; });
                    form.addView(e);
                }
            }
        };
        for (int i = 0; i < DEV_KINDS.length; i++) {
            final int k = i;
            kc[i] = chip(DEV_KINDS[i], false);
            kc[i].setOnClickListener(v -> { devKind = k; MenuViews.tick(v); fill[0].run(); });
            kinds.addView(kc[i]);
        }
        fill[0].run();

        group("");
        row("\uf1d8", "Stuur testmelding", "Meteen", null, v -> { hideKeyboard(); devSend(0); }, true);
        row("\uf017", "Stuur over 10 seconden", "Tijd om de app te sluiten of je scherm uit te zetten", null, v -> {
            hideKeyboard();
            devSend(10_000);
            toast("Melding komt over 10 seconden");
        }, false);
    }

    private static final String[] LOREM = ("lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor incididunt ut labore "
        + "et dolore magna aliqua enim ad minim veniam quis nostrud exercitation ullamco laboris nisi aliquip ex ea commodo consequat").split(" ");

    private static String lorem(java.util.Random r, int min, int max) {
        int n = min + r.nextInt(max - min + 1);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(i == 0 ? "" : " ").append(LOREM[r.nextInt(LOREM.length)]);
        return Character.toUpperCase(b.charAt(0)) + b.substring(1);
    }

    /** Fill this kind's fields: a random lesson of your timetable, a random room from it, lorem ipsum for the text. */
    private void devRandom(int kind) {
        java.util.Random r = new java.util.Random();
        List<Lessons.L> all = Lessons.load(ctx);
        ArrayList<Lessons.L> lessons = new ArrayList<>();
        java.util.TreeSet<String> rooms = new java.util.TreeSet<>();
        if (all != null) for (Lessons.L l : all) {
            if (!l.subjects.isEmpty()) lessons.add(l);
            if (!l.location.trim().isEmpty()) rooms.add(l.location.trim());
        }
        Abbr.Table abbr = Abbr.table(ctx);
        String subject, subjectShort, teacher, hours = "", time = null;
        if (!lessons.isEmpty()) {
            Lessons.L l = lessons.get(r.nextInt(lessons.size()));
            subject = l.subject;
            subjectShort = abbr.subjects(l.subjects);
            teacher = abbr.teachers(l.teachers);
            hours = l.hours.replaceAll("^\\D*(\\d+).*$", "$1");
            if (!hours.matches("\\d+")) hours = "";
            time = Checker.hm(l.start);
        } else {
            List<String> subs = Abbr.seen(ctx, Abbr.SUBJECTS), teach = Abbr.seen(ctx, Abbr.TEACHERS);
            subject = subs.isEmpty() ? "Wiskunde B" : Checker.cap(subs.get(r.nextInt(subs.size())));
            subjectShort = abbr.subjectOne(subject);
            teacher = teach.isEmpty() ? "DOEJ" : abbr.teacher(teach.get(r.nextInt(teach.size())));
        }
        if (subjectShort.isEmpty()) subjectShort = subject;
        if (teacher.isEmpty()) {                                // lessons from the agenda can come without teachers
            List<String> teach = Abbr.seen(ctx, Abbr.TEACHERS);
            teacher = teach.isEmpty() ? "DOEJ" : abbr.teacher(teach.get(r.nextInt(teach.size())));
        }
        if (hours.isEmpty()) hours = String.valueOf(1 + r.nextInt(8));
        if (time == null) time = String.format(Locale.ROOT, "%d:%02d", 8 + r.nextInt(7), r.nextInt(4) * 15);
        ArrayList<String> roomList = new ArrayList<>(rooms);
        String room = roomList.isEmpty() ? "A" + (100 + r.nextInt(200)) : roomList.get(r.nextInt(roomList.size()));
        String other = room;
        for (int i = 0; i < 10 && other.equals(room) && roomList.size() > 1; i++) other = roomList.get(r.nextInt(roomList.size()));
        if (other.equals(room)) other = "B" + (100 + r.nextInt(200));
        String grade = fmt((40 + r.nextInt(56)) / 10.0);
        int h = Integer.parseInt(time.split(":")[0]), m = Integer.parseInt(time.split(":")[1]);
        String earlier = String.format(Locale.ROOT, "%d:%02d", Math.max(7, h - 1), m);

        HashMap<String, String> v = new HashMap<>();
        v.put("vak", kind == 0 || kind == 2 ? subjectShort : subject);
        v.put("docent", teacher);
        v.put("lokaal", room);
        v.put("oudlokaal", other);
        v.put("uur", hours);
        v.put("tijd", kind == 3 ? "23:59" : time);
        v.put("oudtijd", earlier);
        v.put("cijfer", grade);
        v.put("wat", lorem(r, 2, 5));
        v.put("weging", String.valueOf(1 + r.nextInt(4)));
        v.put("titel", lorem(r, 2, 6));
        v.put("beoordeling", r.nextInt(4) == 0 ? "" : grade);
        v.put("les", subjectShort + (teacher.isEmpty() ? "" : " - " + teacher));
        for (DevField f : devFields(kind)) {
            if (f.options != null) { if (!"dag".equals(f.key)) devValues.put(kind + "." + f.key, f.options[r.nextInt(f.options.length)]); }
            else if (v.containsKey(f.key)) devValues.put(kind + "." + f.key, v.get(f.key));
        }
    }

    /** Post the chosen test notification (after a delay, in ms). */
    private void devSend(long delay) {
        if (!Notify.allowed(ctx)) {
            toast("Meldingen staan uit voor Rector");
            askNotifications();
            return;
        }
        final int kind = devKind;
        HashMap<String, String> v = new HashMap<>();
        for (DevField f : devFields(kind)) v.put(f.key, devGet(kind, f).trim());
        String channel = kind == 0 ? Checker.CH_CANCELLED : kind == 1 ? Checker.CH_GRADES : kind == 2 ? Notify.CH_CHANGES
            : kind == 3 ? Notify.CH_OPDRACHTEN : kind == 4 ? Notify.CH_ACTIVITEITEN : Notify.CH_ABSENCES;
        Checker.channels(ctx);
        Notify.channels(ctx);
        android.app.NotificationManager nm = ctx.getSystemService(android.app.NotificationManager.class);
        android.app.NotificationChannel ch = nm == null ? null : nm.getNotificationChannel(channel);
        if (nm != null && !nm.areNotificationsEnabled() || ch != null && ch.getImportance() == android.app.NotificationManager.IMPORTANCE_NONE) {
            toast("Dit soort meldingen staat uit in Android (Geluid en trillen per soort)");
            return;
        }
        int days = Math.max(0, java.util.Arrays.asList(DEV_DAYS).indexOf(v.getOrDefault("dag", DEV_DAYS[0])));
        long start = devTime(days, v.getOrDefault("tijd", "10:15")), end = start + 50 * 60_000L;
        int id = 0x7e570000 + (devCount++ & 0xffff);
        String soort = v.getOrDefault("soort", "");
        Runnable post = () -> {
            String[] n;
            switch (kind) {
                case 0: {
                    String uur = v.get("uur");
                    n = Checker.cancelledNote(v.get("vak"), v.get("docent"), start, end, uur.isEmpty() ? "" : uur.replaceAll("\\D", "") + "e uur", v.get("lokaal"));
                    Checker.post(ctx, channel, id, n[0], n[1], start);
                    return;
                }
                case 1:
                    n = Checker.gradeNote(v.get("vak"), v.get("cijfer"), v.get("wat"), v.get("weging"));
                    Checker.post(ctx, channel, id, n[0], n[1], 0);
                    return;
                case 2: {
                    boolean room = !"Andere tijd".equals(soort), time = !"Ander lokaal".equals(soort);
                    long old = devTime(days, v.get("oudtijd"));
                    n = Notify.changeNote(v.get("vak"), room, time, start, end, v.get("lokaal"), v.get("oudlokaal"), old);
                    Notify.post(ctx, channel, id, n[0], n[1], "Agenda");
                    return;
                }
                case 3:
                    n = "Deadline".equals(soort) ? Notify.opdrachtDeadlineNote(v.get("vak"), v.get("titel"), start, System.currentTimeMillis())
                        : "Beoordeeld".equals(soort) ? Notify.opdrachtGradedNote(v.get("titel"), v.get("beoordeling"))
                        : Notify.opdrachtNewNote(v.get("vak"), v.get("titel"), start);
                    Notify.post(ctx, channel, id, n[0], n[1], "Opdrachten");
                    return;
                case 4:
                    n = "Sluit bijna".equals(soort) ? Notify.activiteitClosingNote(v.get("titel"), start, System.currentTimeMillis()) : Notify.activiteitOpenNote(v.get("titel"), start);
                    Notify.post(ctx, channel, id, n[0], n[1], "Activiteiten");
                    return;
                default: {
                    int t = DEV_ABSENCE_TYPE[Math.max(0, java.util.Arrays.asList(DEV_ABSENCE).indexOf(soort))];
                    int uur;
                    try { uur = Integer.parseInt(v.get("uur").replaceAll("\\D", "")); } catch (Throwable x) { uur = 0; }
                    n = Notify.absenceNote(t, devTime(days, "0:00"), uur, v.get("les"), "Ja".equals(v.get("geoorloofd")));
                    Notify.post(ctx, channel, id, n[0], n[1], "Afwezigheid");
                }
            }
        };
        if (delay > 0) main.postDelayed(post, delay); else post.run();
        if (delay == 0) MenuViews.tick(list);
    }

    /** That day (0 = today) at "HH:MM" (10:15 when it can't be read). */
    private static long devTime(int days, String hhmm) {
        int h = 10, m = 15;
        try {
            String[] p = hhmm.trim().split("[:.]");
            h = Math.max(0, Math.min(23, Integer.parseInt(p[0].trim())));
            m = p.length > 1 ? Math.max(0, Math.min(59, Integer.parseInt(p[1].trim()))) : 0;
        } catch (Throwable ignored) { }
        return java.time.LocalDate.now().plusDays(days).atTime(h, m).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private androidx.activity.result.ActivityResultLauncher<String> exporter;
    private androidx.activity.result.ActivityResultLauncher<String[]> importer;

    private void exportSettings() {
        try {
            if (exporter == null) exporter = ((androidx.activity.ComponentActivity) act).getActivityResultRegistry().register("mmplus_export",
                new androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json"), uri -> {
                    if (uri == null) return;
                    try { Backup.export(ctx, uri); toast("Instellingen opgeslagen"); }
                    catch (Throwable t) { toast("Opslaan lukte niet: " + t.getMessage()); }
                });
            exporter.launch("rector-instellingen.json");
        } catch (Throwable t) { toast("Opslaan lukte niet"); }
    }

    private void importSettings() {
        try {
            if (importer == null) importer = ((androidx.activity.ComponentActivity) act).getActivityResultRegistry().register("mmplus_import",
                new androidx.activity.result.contract.ActivityResultContracts.OpenDocument(), uri -> {
                    if (uri == null) return;
                    try {
                        Backup.restore(ctx, uri);
                        Inject.pushTheme(ctx);
                        Abbr.changed(ctx);
                        MenuAdapter.reloadAll();
                        Checker.schedule(ctx);
                        if (ThemeMode.supported()) ThemeMode.set(ctx, ThemeMode.get(ctx));
                        toast("Instellingen teruggezet");
                        rebuildAll();
                    } catch (Throwable t) { toast("Terugzetten lukte niet: " + t.getMessage()); }
                });
            importer.launch(new String[] { "application/json", "text/plain", "application/octet-stream" });
        } catch (Throwable t) { toast("Openen lukte niet"); }
    }

    /** True black. */
    private void buildLooks() {
        Switch bl = new Switch(ctx);
        bl.setChecked(Theme.black());
        tint(bl);
        bl.setOnCheckedChangeListener((s, on) -> {
            Theme.setBlack(ctx, on);
            Inject.pushTheme(ctx);
            if (!on) toast("Helemaal terug als je de app opnieuw opent");
            rebuildAll();
        });
        row("\uf186", "Echt zwart", "Zwarte achtergrond in donkere modus (zuiniger op OLED-schermen)", bl, v -> bl.toggle(), false);
    }

    /** Your colour: the circles (a tap uses it right away) and, in the last circle, your own colour. */
    private void buildColours() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(14), px(14), px(14), px(14));
        box.addView(Accent.swatches(ctx, dark, color -> setColour(color),
                () -> Accent.picker(act, Theme.accentColor(), this::setColour)));
        TextView how = text("Tik op een kleur. Het laatste rondje is voor je eigen kleur.", 13, sans, cSub);
        how.setPadding(px(6), px(12), px(6), 0);
        box.addView(how);
        list.addView(box, new LinearLayout.LayoutParams(-1, -2));
        if (!AppIcon.available(ctx)) return;
        Switch ic = new Switch(ctx);
        ic.setChecked(AppIcon.on(ctx));
        ic.setContentDescription("App-icoon in dezelfde kleur");
        tint(ic);
        android.widget.ImageView pic = new android.widget.ImageView(ctx);      // the icon as it will be: blue while the switch is off
        pic.setImageDrawable(AppIcon.preview(ctx, ic.isChecked() ? Theme.accentColor() : Theme.DEFAULT_ACCENT));
        ic.setOnCheckedChangeListener((s, on) -> {
            AppIcon.set(ctx, on);
            pic.setImageDrawable(AppIcon.preview(ctx, on ? Theme.accentColor() : Theme.DEFAULT_ACCENT));
        });
        LinearLayout right = new LinearLayout(ctx);
        right.setGravity(Gravity.CENTER_VERTICAL);
        right.addView(pic, new LinearLayout.LayoutParams(px(36), px(36)));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
        sp.leftMargin = px(12);
        right.addView(ic, sp);
        boolean own = true;
        for (int p : Theme.PRESETS) if (p == Theme.accentColor()) own = false;
        row("\uf3cd", "App-icoon in dezelfde kleur", own ? "In de kleur die er het meest op lijkt. Verandert als je Rector verlaat" : "Verandert zodra je Rector verlaat", right, v -> ic.toggle(), false);
    }

    private void setColour(int color) {
        if (color == Theme.accentColor()) return;
        Accent.apply(act, color);
        rebuildAll();
    }

    /** True black changed: build the screens again in the new colours. */
    private void rebuildAll() {
        main.post(() -> {
            initStyle();
            screens.clear();
            cover.removeAllViews();
            show();
        });
    }

    private void toast(String s) { android.widget.Toast.makeText(ctx, s, android.widget.Toast.LENGTH_LONG).show(); }

    private void updateStatus() {
        if (status == null) return;
        JSONObject st = Store.read(ctx, Store.STATUS);
        long at = st.optLong("at");
        status.setText(at == 0 ? "Nog niet gecontroleerd" : "Laatste controle: " + Checker.day(at).toLowerCase(Locale.ROOT)
            + " " + Checker.hm(at) + ("ok".equals(st.optString("result")) ? "" : " (" + st.optString("result") + ")"));
    }

    // ---------------------------------------------------------------- abbreviations

    private boolean abbrDirty;

    /** Every subject / teacher seen so far, with a field for your own abbreviation. */
    private void buildAbbr(String kind) {
        boolean subj = Abbr.SUBJECTS.equals(kind);
        TextView how = text(subj
            ? "Grijs is de automatische afkorting. Tik erop om je eigen afkorting in te vullen; maak het veld leeg om terug te gaan naar de automatische."
            : "Automatisch: de eerste drie letters van de achternaam en de eerste voorletter (John Doe wordt DOEJ). "
              + "Tik op een afkorting om hem te veranderen; maak het veld leeg om terug te gaan naar de automatische.", 13, sans, cSub);
        how.setLineSpacing(0, 1.15f);
        how.setPadding(px(20), px(16), px(20), px(14));
        list.addView(how);

        // one row per subject (lessons named "biolv - doej - g1.biolv1" count as "biolv")
        java.util.TreeMap<String, String> keys = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String raw : Abbr.seen(ctx, kind)) {
            String k = subj ? Abbr.subjectKey(raw) : Abbr.teacherKey(raw);
            if (!k.isEmpty()) keys.put(subj ? k : sortName(k) + " " + k, k);
        }
        group(subj ? "Vakken" : "Docenten");
        if (keys.isEmpty()) {
            TextView none = text("Nog niets gezien. Open de agenda een keer, dan verschijnen ze hier.", 14, sans, cSub);
            none.setPadding(px(20), px(16), px(20), px(16));
            list.addView(none);
            return;
        }
        int n = 0;
        for (String k : keys.values()) {
            n++;
            String auto = subj ? Abbr.autoSubject(k) : Abbr.autoTeacher(k);
            android.widget.EditText f = new android.widget.EditText(ctx);
            f.setSingleLine(true);
            Scale.text(f, 16);
            f.setTypeface(sansSemi);
            f.setTextColor(cText);
            f.setHintTextColor(MenuViews.withAlpha(cSub, 0.75f));
            f.setHint(auto);
            f.setText(Abbr.own(ctx, kind, k));
            f.setGravity(Gravity.CENTER);
            f.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            f.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            f.setFilters(new android.text.InputFilter[] { new android.text.InputFilter.LengthFilter(8) });
            f.setBackgroundTintList(ColorStateList.valueOf(MenuViews.withAlpha(cAccent, 0.7f)));
            f.setSelectAllOnFocus(true);
            f.setPadding(px(8), px(8), px(8), px(10));
            f.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence x, int a, int b2, int c) { }
                @Override public void onTextChanged(CharSequence x, int a, int b2, int c) { }
                @Override public void afterTextChanged(android.text.Editable e) {
                    Abbr.setOwn(ctx, kind, k, e.toString(), auto);
                    abbrDirty = true;
                    main.removeCallbacks(pushAbbr);
                    main.postDelayed(pushAbbr, 600);
                }
            });
            f.setOnEditorActionListener((tv, id, ev) -> {
                tv.clearFocus();
                android.view.inputmethod.InputMethodManager imm = ctx.getSystemService(android.view.inputmethod.InputMethodManager.class);
                if (imm != null) imm.hideSoftInputFromWindow(tv.getWindowToken(), 0);
                return true;
            });
            String title = k, sub = "";
            if (subj && Abbr.isCode(k)) sub = "Roostercode";
            View r = row(null, title, sub, f, v -> { f.requestFocus(); showKeyboard(f); }, n < keys.size());
            f.setLayoutParams(new LinearLayout.LayoutParams(px(104), ViewGroup.LayoutParams.WRAP_CONTENT));
            r.setMinimumHeight(px(60));
            r.setPadding(px(20), px(6), px(16), px(6));
        }
    }

    // ---------------------------------------------------------------- studiewijzers

    private String swTitle;

    /** Every studiewijzer seen, under the subject it's shown with; tap one to change it. */
    private void buildSw() {
        TextView how = text("Studiewijzers worden aan de hand van hun naam bij een vak en periode gezet. "
            + "Klopt er een niet? Tik erop om het vak of de periode zelf te kiezen.", 13, sans, cSub);
        how.setLineSpacing(0, 1.15f);
        how.setPadding(px(20), px(16), px(20), px(14));
        list.addView(how);
        List<String> titles = StudiewijzerOwn.seen(ctx);
        if (titles.isEmpty()) {
            group("Studiewijzers");
            TextView none = text("Nog niets gezien. Open Studiewijzers een keer, dan verschijnen ze hier.", 14, sans, cSub);
            none.setPadding(px(20), px(16), px(20), px(16));
            list.addView(none);
            return;
        }
        Map<String, StudiewijzerOwn.Own> own = StudiewijzerOwn.all(ctx);
        for (StudiewijzerNames.Group g : StudiewijzerOwn.group(ctx, titles)) {
            group(g.name);
            for (int i = 0; i < g.entries.size(); i++) {
                StudiewijzerNames.Entry e = g.entries.get(i);
                String p = StudiewijzerNames.periodLabel(e);
                String sub = (p != null ? p : "Geen periode") + (own.containsKey(e.title) ? " · zelf gekozen" : "");
                View r = row(null, e.title, sub, chevron(), v -> { swTitle = e.title; push(SW_EDIT); }, i < g.entries.size() - 1);
                r.setMinimumHeight(px(60));
            }
        }
    }

    /** One studiewijzer: its subject (typed, or one of the others) and its period(s). */
    private void buildSwEdit(String title) {
        if (title == null) return;
        List<String> titles = StudiewijzerOwn.seen(ctx);
        StudiewijzerNames.Entry auto = StudiewijzerOwn.auto(ctx, titles, title);
        StudiewijzerOwn.Own own = StudiewijzerOwn.get(ctx, title);
        String autoName = auto == null ? "" : auto.name;
        String autoPeriod = auto == null ? null : StudiewijzerNames.periodLabel(auto);

        TextView head = text(title, 17, sansSemi, cText);
        head.setPadding(px(20), px(18), px(20), px(6));
        list.addView(head);
        TextView autoLine = text("Automatisch: " + autoName + " · " + (autoPeriod != null ? autoPeriod : "geen periode"), 13, sans, cSub);
        autoLine.setPadding(px(20), 0, px(20), px(14));
        list.addView(autoLine);

        // subject
        group("Vak");
        LinearLayout subj = new LinearLayout(ctx);
        subj.setOrientation(LinearLayout.VERTICAL);
        subj.setPadding(px(20), px(10), px(20), px(16));
        android.widget.EditText f = new android.widget.EditText(ctx);
        f.setSingleLine(true);
        Scale.text(f, 16);
        f.setTypeface(sansSemi);
        f.setTextColor(cText);
        f.setHintTextColor(MenuViews.withAlpha(cSub, 0.75f));
        f.setHint(autoName);
        f.setText(own.subject == null ? "" : own.subject);
        f.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        f.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        f.setBackgroundTintList(ColorStateList.valueOf(MenuViews.withAlpha(cAccent, 0.7f)));
        f.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence x, int a, int b2, int c) { }
            @Override public void onTextChanged(CharSequence x, int a, int b2, int c) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                StudiewijzerOwn.Own o = StudiewijzerOwn.get(ctx, title);
                String v = e.toString().trim();
                o.subject = v.isEmpty() || v.equalsIgnoreCase(autoName) ? null : v;
                StudiewijzerOwn.set(ctx, title, o);
            }
        });
        f.setOnEditorActionListener((tv, id, ev) -> { hideKeyboard(); tv.clearFocus(); return true; });
        subj.addView(f);
        TextView pick = text("Of kies een vak:", 13, sans, cSub);
        pick.setPadding(0, px(12), 0, px(8));
        subj.addView(pick);
        StudiewijzerOwn.Flow names = new StudiewijzerOwn.Flow(ctx, px(8));
        java.util.TreeSet<String> all = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (StudiewijzerNames.Group g : StudiewijzerOwn.group(ctx, titles)) all.add(g.name);
        for (String n : all) {
            TextView c = chip(n, false);
            c.setOnClickListener(v -> { f.setText(n.equalsIgnoreCase(autoName) ? "" : n); f.setSelection(f.getText().length()); hideKeyboard(); MenuViews.tick(v); });
            names.addView(c);
        }
        subj.addView(names);
        list.addView(subj);

        // period(s): automatic, none, or any of 1-6
        group("Periode");
        LinearLayout per = new LinearLayout(ctx);
        per.setOrientation(LinearLayout.VERTICAL);
        per.setPadding(px(20), px(12), px(20), px(16));
        StudiewijzerOwn.Flow chips = new StudiewijzerOwn.Flow(ctx, px(8));
        TextView cAuto = chip("Automatisch", false), cNone = chip("Geen", false);
        TextView[] nums = new TextView[6];
        chips.addView(cAuto);
        chips.addView(cNone);
        for (int i = 0; i < nums.length; i++) { nums[i] = chip(String.valueOf(i + 1), false); chips.addView(nums[i]); }
        per.addView(chips);
        String[] words = { "Kwintaal", "Periode", "Semester" };
        Segments word = new Segments(words);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(36));
        wlp.topMargin = px(14);
        per.addView(word, wlp);
        TextView hint = text("Kies meerdere nummers voor een studiewijzer over meer periodes.", 13, sans, cSub);
        hint.setPadding(0, px(12), 0, 0);
        per.addView(hint);
        list.addView(per);

        Runnable sync = () -> {
            StudiewijzerOwn.Own o = StudiewijzerOwn.get(ctx, title);
            int[] shown = o.periods != null ? o.periods : auto == null ? new int[0] : auto.periods;
            setChip(cAuto, o.periods == null);
            setChip(cNone, o.periods != null && o.periods.length == 0);
            for (int i = 0; i < nums.length; i++) {
                boolean on = false;
                for (int p : shown) if (p == i + 1) on = true;
                setChip(nums[i], o.periods != null && on);
                // what automatic means, lightly
                nums[i].setAlpha(o.periods == null && !on ? 0.55f : 1f);
            }
            String w = o.periods != null ? o.word : auto != null && auto.periods.length > 0 ? auto.periodWord : "Periode";
            word.select(Math.max(0, java.util.Arrays.asList(words).indexOf(w)));
            word.setVisibility(shown.length > 0 ? View.VISIBLE : View.GONE);
        };
        cAuto.setOnClickListener(v -> { StudiewijzerOwn.Own o = StudiewijzerOwn.get(ctx, title); o.periods = null; StudiewijzerOwn.set(ctx, title, o); MenuViews.tick(v); sync.run(); });
        cNone.setOnClickListener(v -> { StudiewijzerOwn.Own o = StudiewijzerOwn.get(ctx, title); o.periods = new int[0]; StudiewijzerOwn.set(ctx, title, o); MenuViews.tick(v); sync.run(); });
        for (int i = 0; i < nums.length; i++) {
            final int n = i + 1;
            nums[i].setOnClickListener(v -> {
                StudiewijzerOwn.Own o = StudiewijzerOwn.get(ctx, title);
                java.util.TreeSet<Integer> set = new java.util.TreeSet<>();
                if (o.periods != null) for (int p : o.periods) set.add(p);
                else { if (auto != null) for (int p : auto.periods) set.add(p); o.word = auto == null || auto.periods.length == 0 ? "Periode" : auto.periodWord; }
                if (!set.remove(n)) set.add(n);
                o.periods = set.stream().mapToInt(Integer::intValue).toArray();
                StudiewijzerOwn.set(ctx, title, o);
                MenuViews.tick(v);
                sync.run();
            });
        }
        word.onPick = k -> {
            StudiewijzerOwn.Own o = StudiewijzerOwn.get(ctx, title);
            if (o.periods == null) o.periods = auto == null ? new int[0] : auto.periods.clone();
            o.word = words[k];
            StudiewijzerOwn.set(ctx, title, o);
            MenuViews.tick(word);
            sync.run();
        };
        sync.run();

        group("");
        row("", "Terug naar automatisch", "Vak en periode weer uit de naam halen", null, v -> {
            StudiewijzerOwn.set(ctx, title, null);
            hideKeyboard();
            show();                                     // build this screen again
        }, false);
    }

    /** A small rounded option (filled when chosen). */
    private TextView chip(String s, boolean on) {
        TextView t = text(s, 14, sansSemi, cAccent);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(px(40));
        t.setPadding(px(14), px(8), px(14), px(8));
        setChip(t, on);
        return t;
    }

    private void setChip(TextView t, boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(px(16));
        if (on) g.setColor(cAccent); else g.setStroke(px(1.2f), MenuViews.withAlpha(cAccent, 0.6f));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(MenuViews.withAlpha(cAccent, 0.25f)), g, null));
        t.setTextColor(on ? (dark ? 0xFF0B1A2A : Color.WHITE) : cAccent);
    }

    /** "J. van der Doe" sorts under D. */
    private static String sortName(String name) {
        String a = Abbr.autoTeacher(name);
        return a.length() > 1 ? a.substring(0, a.length() - 1) : name;
    }

    private void showKeyboard(View f) {
        android.view.inputmethod.InputMethodManager imm = ctx.getSystemService(android.view.inputmethod.InputMethodManager.class);
        if (imm != null) imm.showSoftInput(f, 0);
    }

    private final Runnable pushAbbr = this::pushAbbrNow;

    private void pushAbbrNow() {
        if (!abbrDirty) return;
        abbrDirty = false;
        Abbr.changed(ctx);
    }

    // ---------------------------------------------------------------- building blocks

    private int px(float v) { return Math.round(v * dp); }

    private Typeface font(String asset, Typeface fallback) {
        try { return Typeface.createFromAsset(ctx.getAssets(), asset); } catch (Throwable t) { return fallback; }
    }

    private TextView text(String s, float sp, Typeface tf, int color) {
        TextView t = new TextView(ctx);
        t.setText(s);
        Scale.text(t, sp);
        t.setTypeface(tf);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    private void group(String s) {
        TextView t = text(s.toUpperCase(Locale.ROOT), 13, sansSemi, cSub);
        t.setLetterSpacing(0.05f);
        t.setBackgroundColor(cGroup);
        t.setPadding(px(20), px(18), px(20), px(8));
        list.addView(t);
    }

    /** A section above groups: a large title (Magister / Rector) with what it means under it.
     *  Plain text, no background, so it reads as a heading and not as a button. */
    private void section(String name, String what, boolean ours) {
        boolean first = list.getChildCount() == 0;
        if (!first) {                                   // a line right under the last row (no gap: that looked like part of the row)
            View line = new View(ctx);
            line.setBackgroundColor(cLine);
            list.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, px(1))));
        }
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackgroundColor(cGroup);
        l.setPadding(px(20), px(first ? 20 : 40), px(20), 0);
        TextView title = text(name, 24, sansSemi, cText);
        l.addView(title);
        TextView t = text(what, 13, sans, cSub);
        t.setPadding(0, px(4), 0, 0);
        l.addView(t);
        list.addView(l, new LinearLayout.LayoutParams(-1, -2));
    }

    private TextView chevron() {
        TextView c = text("\uf054", 14, faSolid, cSub);
        c.setPadding(px(12), 0, 0, 0);
        return c;
    }

    /** icon | title + subtitle (+ more) | end view; a line underneath. */
    private View row(String icon, String title, String sub, View end, View.OnClickListener click, boolean line) {
        LinearLayout r = new LinearLayout(ctx);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(px(68));
        r.setPadding(icon == null ? px(20) : 0, px(14), px(20), px(14));
        if (icon != null) {
            TextView ic = text(icon, 20, faRegular, cAccent);
            ic.setGravity(Gravity.CENTER);
            r.addView(ic, new LinearLayout.LayoutParams(px(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(title, 16, sans, cText));
        TextView s = text(sub, 13, sans, cSub);
        s.setPadding(0, px(4), 0, 0);
        if (sub.isEmpty() && !"Nu controleren".equals(title)) s.setVisibility(View.GONE);
        col.addView(s);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (end != null) r.addView(end);
        if (click != null) {
            r.setOnClickListener(click);
            r.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x22FFFFFF : 0x14000000), null, new ColorDrawable(Color.WHITE)));
        }
        FrameLayout wrap = new FrameLayout(ctx);
        wrap.addView(r);
        if (line) {
            View l = new View(ctx);
            l.setBackgroundColor(cLine);
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, px(0.7f)), Gravity.BOTTOM);
            flp.leftMargin = px(icon == null ? 20 : 64);
            wrap.addView(l, flp);
        }
        list.addView(wrap);
        return r;
    }

    private void tint(Switch sw) {
        int[][] states = { { android.R.attr.state_checked }, {} };
        sw.setThumbTintList(new ColorStateList(states, new int[] { cAccent, dark ? 0xFFBDBDC2 : 0xFFFFFFFF }));
        sw.setTrackTintList(new ColorStateList(states, new int[] { MenuViews.withAlpha(cAccent, 0.45f), dark ? 0xFF4A4A52 : 0xFFBDBDC2 }));
    }

    /** "Minimaal cijfer  [−] 5,5 [+]" (steps of 0,1; hold to repeat). */
    private LinearLayout stepper() {
        LinearLayout r = new LinearLayout(ctx);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, px(10), 0, 0);
        r.addView(text("Minimaal cijfer", 14, sans, cSub), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView value = text(fmt(Store.gradeMin(ctx)), 16, sansSemi, cText);
        value.setGravity(Gravity.CENTER);
        TextView minus = stepButton("\uf068"), plus = stepButton("\uf067");
        r.addView(minus, new LinearLayout.LayoutParams(px(36), px(36)));
        r.addView(value, new LinearLayout.LayoutParams(px(52), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(plus, new LinearLayout.LayoutParams(px(36), px(36)));
        repeat(minus, () -> stepMin(value, -0.1));
        repeat(plus, () -> stepMin(value, 0.1));
        return r;
    }

    private TextView stepButton(String glyph) {
        TextView t = text(glyph, 14, faSolid, cAccent);
        t.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setStroke(px(1.2f), MenuViews.withAlpha(cAccent, 0.6f));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(MenuViews.withAlpha(cAccent, 0.2f)), g, null));
        return t;
    }

    private void repeat(View v, Runnable step) {
        final Runnable[] loop = new Runnable[1];
        loop[0] = () -> { step.run(); main.postDelayed(loop[0], 90); };
        v.setOnTouchListener((x, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: x.setPressed(true); step.run(); main.postDelayed(loop[0], 450); return true;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: x.setPressed(false); main.removeCallbacks(loop[0]); return true;
                default: return true;
            }
        });
    }

    private void stepMin(TextView value, double d) {
        double v = Math.round((Store.gradeMin(ctx) + d) * 10) / 10.0;
        v = Math.max(1.0, Math.min(10.0, v));
        Store.putSetting(ctx, "gradeMin", v);
        value.setText(fmt(v));
        MenuViews.tick(value);
    }

    private static String fmt(double v) { return String.format(Locale.ROOT, "%.1f", v).replace('.', ','); }

    /** A row of options in a rounded outline, the chosen one filled (like the agenda's view switch). */
    private final class Segments extends LinearLayout {
        private final TextView[] items;
        java.util.function.IntConsumer onPick;

        Segments(String[] labels) {
            super(ctx);
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(px(18));
            g.setStroke(px(1.2f), MenuViews.withAlpha(cAccent, 0.6f));
            setBackground(g);
            setPadding(px(3), px(3), px(3), px(3));
            items = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int k = i;
                TextView t = text(labels[i], 14, sansSemi, cAccent);
                t.setGravity(Gravity.CENTER);
                t.setOnClickListener(v -> { if (onPick != null) onPick.accept(k); });
                items[i] = t;
                addView(t, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            }
        }

        void select(int k) {
            for (int i = 0; i < items.length; i++) {
                boolean on = i == k;
                GradientDrawable g = new GradientDrawable();
                g.setCornerRadius(px(15));
                g.setColor(on ? cAccent : Color.TRANSPARENT);
                items[i].setBackground(g);
                items[i].setTextColor(on ? (dark ? 0xFF0B1A2A : Color.WHITE) : cAccent);
            }
        }
    }
}

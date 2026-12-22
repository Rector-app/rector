package io.github.rector_app.patcher;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import io.github.rector_app.engine.Patcher;

import java.io.InputStream;
import java.io.OutputStream;

/** All screens: intro, home, how it works, progress/result, settings. Built in code, like Rector's own pages. */
public final class MainActivity extends Activity implements State.Listener {
    static volatile boolean visible;
    /** Android's install confirmation, if it couldn't be shown from the background. */
    static volatile Intent pendingConfirm;

    private static final int REQ_NOTIF = 3;
    private enum Screen { INTRO, HOME, HOW, SETTINGS, FEATURES, LEGAL }
    private Screen featuresFrom = Screen.HOME;
    /** The asset the LEGAL screen shows: LICENSE or THIRD_PARTY_NOTICES (from public/). */
    private String legalFile = "LICENSE";
    private static boolean updating;
    static final String GITHUB = UpdateCheck.REPO;   // the public page: download + explanation

    private Ui ui;
    private LinearLayout content;
    private ScrollView scroll;
    private LinearLayout footer;                 // fixed at the bottom (home: the install button and links)
    private int[] insets = new int[4];
    private View backArrow;                      // top right on every sub-page, stays there while scrolling
    private Screen screen = Screen.HOME;
    private boolean waitingForInstallPermission;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ui = new Ui(this);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = ui.column();
        scroll.addView(content);
        footer = ui.column();
        footer.setBackgroundColor(ui.color(R.color.bg));
        footer.setVisibility(View.GONE);
        LinearLayout root = ui.column();
        android.widget.FrameLayout page = new android.widget.FrameLayout(this);
        page.addView(scroll, new android.widget.FrameLayout.LayoutParams(-1, -1));
        backArrow = backArrow();
        page.addView(backArrow, new android.widget.FrameLayout.LayoutParams(ui.dp(48), ui.dp(48), android.view.Gravity.TOP | android.view.Gravity.END));
        root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(footer, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            int t, bt, l, r;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets s = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                t = s.top; bt = s.bottom; l = s.left; r = s.right;
            } else {
                t = in.getSystemWindowInsetTop(); bt = in.getSystemWindowInsetBottom();
                l = in.getSystemWindowInsetLeft(); r = in.getSystemWindowInsetRight();
            }
            insets = new int[] { l, t, r, bt };
            pad();
            return in;
        });
        if (!prefs().getBoolean("introDone", false)) screen = Screen.INTRO;
        if (b != null) {                                 // built again (light/dark), or Android had stopped us
            try {
                screen = Screen.valueOf(b.getString("screen", screen.name()));
                featuresFrom = Screen.valueOf(b.getString("from", featuresFrom.name()));
            } catch (IllegalArgumentException ignored) { }
            legalFile = b.getString("legal", legalFile);
            waitingForInstallPermission = b.getBoolean("waiting");
        }
        State.listen(this);
        UpdateCheck.schedule(this);
    }

    @Override
    protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putString("screen", screen.name());
        b.putString("from", featuresFrom.name());
        b.putString("legal", legalFile);
        b.putBoolean("waiting", waitingForInstallPermission);   // (Android stops the app when you allow installing)
    }

    @Override
    protected void onDestroy() {
        State.unlisten(this);
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        getSystemService(android.app.NotificationManager.class).cancel(PatchService.N_RESULT);     // the screen says it
        checkSoon();
        Intent confirm = pendingConfirm;
        if (confirm != null && State.phase == State.Phase.INSTALLING) {
            pendingConfirm = null;
            try { startActivity(confirm); } catch (RuntimeException e) { State.log("confirm: " + e); }
        }
        if (waitingForInstallPermission && getPackageManager().canRequestPackageInstalls()) {
            waitingForInstallPermission = false;
            startPatch();
        }
        render();
    }

    @Override
    protected void onPause() {
        visible = false;
        super.onPause();
    }

    @Override public void changed() { render(); }

    /** Where back goes from the current screen; false: nowhere inside the app (Android closes it). */
    private boolean back() {
        if (State.phase == State.Phase.DONE || State.phase == State.Phase.FAILED) { State.phase = State.Phase.IDLE; render(); return true; }
        if (State.phase != State.Phase.IDLE) return false;
        switch (screen) {
            case FEATURES: show(featuresFrom); return true;
            case LEGAL: show(Screen.SETTINGS); return true;
            case HOW: case SETTINGS: show(Screen.HOME); return true;
            case INTRO: if (prefs().getBoolean("introDone", false)) { show(Screen.HOME); return true; } return false;
            default: return false;
        }
    }

    private boolean canGoBack() {
        if (State.phase == State.Phase.DONE || State.phase == State.Phase.FAILED) return true;
        if (State.phase != State.Phase.IDLE) return false;
        return screen == Screen.FEATURES || screen == Screen.LEGAL || screen == Screen.HOW || screen == Screen.SETTINGS
                || (screen == Screen.INTRO && prefs().getBoolean("introDone", false));
    }

    // Android 13+ with predictive back (always on for apps targeting 16) no longer calls onBackPressed:
    // a callback is registered while there's a screen to go back to, so on Home the system's own
    // "close" animation still works.
    private android.window.OnBackInvokedCallback backCallback;
    private boolean backRegistered;

    private void updateBack() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (backCallback == null) backCallback = this::back;
        boolean want = canGoBack();
        if (want == backRegistered) return;
        if (want) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        else getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        backRegistered = want;
    }

    @Override
    public void onBackPressed() {                         // Android 8-12
        if (!back()) super.onBackPressed();
    }

    /** Content padding from the system bars; the bottom bar's inset goes to the footer when it shows. */
    private void pad() {
        int l = insets[0], t = insets[1], r = insets[2], bt = insets[3];
        boolean f = footer.getVisibility() == View.VISIBLE;
        scroll.setPadding(0, t, 0, 0);                   // clipped below the status bar (clipToPadding)
        android.widget.FrameLayout.LayoutParams ap = (android.widget.FrameLayout.LayoutParams) backArrow.getLayoutParams();
        ap.topMargin = t + ui.dp(18);
        ap.setMarginEnd(r + ui.dp(16));
        backArrow.setLayoutParams(ap);
        content.setPadding(l + ui.dp(24), ui.dp(28), r + ui.dp(24), f ? ui.dp(16) : bt + ui.dp(24));
        footer.setPadding(l + ui.dp(24), ui.dp(12), r + ui.dp(24), bt + ui.dp(8));
    }

    /** Besides the daily job: look on GitHub when the app is opened (at most once an hour), so a new
     *  Rector shows up right away. Silent; offline or no release is fine. */
    private void checkSoon() {
        SharedPreferences up = UpdateCheck.prefs(this);
        long now = System.currentTimeMillis();
        if (!UpdateCheck.auto(this) || now - up.getLong("lastOpenCheck", 0) < 3600_000L) return;
        up.edit().putLong("lastOpenCheck", now).apply();
        new Thread(() -> {
            boolean found;
            try { found = UpdateCheck.check(this); } catch (Exception e) { found = false; }
            if (found) runOnUiThread(() -> { if (State.phase == State.Phase.IDLE && screen == Screen.HOME) render(); });
        }, "update-open").start();
    }

    private SharedPreferences prefs() { return getSharedPreferences("app", MODE_PRIVATE); }

    private void show(Screen s) {
        screen = s;
        render();
        scroll.scrollTo(0, 0);
    }

    private void render() {
        content.removeAllViews();
        footer.removeAllViews();
        footer.setVisibility(View.GONE);
        try { renderScreen(); } finally {
            boolean sub = State.phase == State.Phase.IDLE && canGoBack();
            backArrow.setVisibility(sub ? View.VISIBLE : View.GONE);
            View first = content.getChildAt(0);              // the title: not under the arrow
            if (sub && first instanceof TextView) first.setPadding(first.getPaddingLeft(), first.getPaddingTop(), ui.dp(52), first.getPaddingBottom());
            pad();
            updateBack();
        }
    }

    private View backArrow() {
        android.widget.ImageView v = new android.widget.ImageView(this);
        android.graphics.drawable.Drawable d = getDrawable(R.drawable.ic_back).mutate();
        d.setTint(ui.color(R.color.accent));
        v.setImageDrawable(d);
        v.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(ui.color(R.color.accent_soft));
        v.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33000000), g, null));
        v.setContentDescription(getString(R.string.back_home));
        v.setOnClickListener(x -> back());
        return v;
    }

    private void renderScreen() {
        switch (State.phase) {
            case WORKING: case INSTALLING: working(); return;
            case DONE: done(); return;
            case FAILED: failed(); return;
            default:
        }
        switch (screen) {
            case INTRO: intro(); break;
            case HOW: how(); break;
            case FEATURES: features(); break;
            case SETTINGS: settings(); break;
            case LEGAL: legal(); break;
            default: home();
        }
    }

    // ---- screens ------------------------------------------------------------------------------

    private void intro() {
        content.addView(logo());
        content.addView(ui.title(R.string.intro_title), ui.gap(20));
        content.addView(ui.body(getString(R.string.intro_body)));
        content.addView(ui.link(R.string.features, v -> showFeatures()));
        content.addView(infoCard(R.string.intro_why_title, R.string.intro_why), ui.gap(20));
        content.addView(infoCard(R.string.intro_how_title, R.string.intro_how), ui.gap(12));
        content.addView(infoCard(R.string.intro_unofficial_title, R.string.intro_unofficial), ui.gap(12));
        content.addView(infoCard(R.string.intro_ai_title, R.string.intro_ai), ui.gap(12));
        content.addView(infoCard(R.string.intro_privacy_title, R.string.intro_privacy), ui.gap(12));
        content.addView(spacer());
        content.addView(ui.primary(R.string.intro_next, v -> {
            prefs().edit().putBoolean("introDone", true).apply();
            show(Screen.HOME);
        }), ui.gap(24));
    }

    private void home() {
        LinearLayout head = new LinearLayout(this);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        head.addView(logo());
        LinearLayout names = ui.column();
        names.setPadding(ui.dp(14), 0, 0, 0);
        names.addView(ui.text(getString(R.string.rector), 26, R.color.text, true));
        names.addView(ui.text(getString(R.string.home_subtitle), 15, R.color.sub, false));
        head.addView(names, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView sh = ui.link(R.string.share, v -> share());
        android.graphics.drawable.Drawable icon = getDrawable(R.drawable.ic_share).mutate();
        icon.setTint(ui.color(R.color.accent));
        sh.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
        sh.setCompoundDrawablePadding(ui.dp(6));
        sh.setGravity(android.view.Gravity.CENTER_VERTICAL);
        head.addView(sh);
        content.addView(head);

        io.github.rector_app.engine.Bundle bundle;
        try { bundle = Bundles.best(this); } catch (Exception e) { bundle = null; }

        // Magister
        PackageInfo m = Apps.info(this, Apps.MAGISTER);
        LinearLayout mc = ui.card();
        Apps.Support support = Apps.support(m, bundle);
        mc.addView(ui.cardHead(getString(R.string.magister), m == null ? R.color.bad : support == Apps.Support.OK ? R.color.ok : R.color.warn));
        TextView mt = ui.body(m == null ? getString(R.string.magister_missing)
                : support == Apps.Support.OK ? getString(R.string.magister_ok, m.versionName)
                : support == Apps.Support.OLD ? getString(R.string.magister_old, m.versionName)
                : getString(R.string.magister_new, m.versionName));
        mc.addView(mt, ui.gap(6));
        if (m == null || support == Apps.Support.OLD) mc.addView(ui.secondary(R.string.open_play, v -> openPlay()), ui.gap(12));
        if (m != null && support != Apps.Support.OK) mc.addView(ui.link(R.string.mail_me, v -> mail()), ui.gap(4));
        content.addView(mc, ui.gap(28));

        // Rector
        int installed = Apps.rectorBundle(this), avail = bundle == null ? 0 : bundle.version;
        boolean update = installed >= 0 && avail > installed;
        LinearLayout rc = ui.card();
        rc.addView(ui.cardHead(getString(R.string.rector), installed < 0 ? R.color.line : update ? R.color.orange : R.color.ok));
        String rs = installed < 0 ? getString(R.string.rector_missing)
                : update ? getString(R.string.rector_update, io.github.rector_app.engine.Bundle.name(installed), io.github.rector_app.engine.Bundle.name(avail))
                : getString(R.string.rector_installed, io.github.rector_app.engine.Bundle.name(Math.max(installed, 1)));
        rc.addView(ui.body(rs), ui.gap(6));
        String notes = bundle == null ? null : (String) bundle.info.get("notes");
        if (update && notes != null && !notes.isEmpty()) rc.addView(ui.body(getString(R.string.rector_news, notes)), ui.gap(6));
        content.addView(rc, ui.gap(12));

        // a newer installer (from the update check)
        int pv = UpdateCheck.prefs(this).getInt("patcherVersion", 0);
        String purl = UpdateCheck.prefs(this).getString("patcherUrl", null);
        if (pv > PatchService.versionCode(this) && purl != null) {
            LinearLayout pc = ui.card();
            pc.addView(ui.body(getString(R.string.patcher_update)));
            pc.addView(ui.secondary(R.string.download, v -> open(purl)), ui.gap(12));
            content.addView(pc, ui.gap(12));
        }

        // what Rector can do (assets/FEATURES.md), under the status cards
        TextView fh = ui.text(getString(R.string.features), 20, R.color.text, true);
        content.addView(fh, ui.gap(32));
        featureCards(false);

        footer.setVisibility(View.VISIBLE);
        int label = installed < 0 ? R.string.btn_install : update ? R.string.btn_update : R.string.btn_reinstall;
        android.widget.Button go = ui.primary(label, v -> startPatch());
        go.setEnabled(support == Apps.Support.OK);            // never patch a Magister the bundle isn't made for
        go.setAlpha(go.isEnabled() ? 1f : 0.4f);
        footer.addView(go, ui.gap(0));
        LinearLayout links = new LinearLayout(this);
        links.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        links.addView(ui.link(R.string.intro_again, v -> show(Screen.INTRO)));
        links.addView(ui.body("   ·   "));
        links.addView(ui.link(R.string.how, v -> show(Screen.HOW)));
        links.addView(ui.body("   ·   "));
        links.addView(ui.link(R.string.settings, v -> show(Screen.SETTINGS)));
        // very large text: below each other instead of a word per letter
        links.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        if (links.getMeasuredWidth() > getResources().getDisplayMetrics().widthPixels - insets[0] - insets[2] - ui.dp(48)) {
            links.setOrientation(LinearLayout.VERTICAL);
            for (int i = links.getChildCount() - 1; i >= 0; i--) if (i % 2 == 1) links.removeViewAt(i); else links.getChildAt(i).setPadding(0, ui.dp(6), 0, ui.dp(6));
        }
        footer.addView(links, ui.gap(2));
    }

    /** Android's share menu with a short message and the GitHub page. */
    private void share() {
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, getString(R.string.share_text, GITHUB));
        startActivity(Intent.createChooser(i, getString(R.string.share)));
    }

    private void showFeatures() {
        featuresFrom = screen;
        show(Screen.FEATURES);
    }

    /** "Wat zit erin?": assets/FEATURES.md (the same text as on GitHub). Understands "# title",
     *  "## group" (a card), and text lines or "- item" lines with **bold** in that card. */
    private void features() {
        featureCards(true);
        content.addView(ui.secondary(R.string.back_home, v -> show(featuresFrom)), ui.gap(20));
    }

    /** The cards from FEATURES.md into content; withTitle: also its "# " title as the page title. */
    private void featureCards(boolean withTitle) {
        String md;
        try (InputStream in = getAssets().open("FEATURES.md")) {
            md = new String(PatchService.readAll(in), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            md = "";
        }
        LinearLayout card = null;
        for (String line : md.split("\n")) {
            line = line.trim();
            if (line.startsWith("# ")) {
                if (!withTitle) continue;
                TextView t = ui.text(line.substring(2), 26, R.color.text, true);
                t.setPadding(0, 0, 0, ui.dp(12));
                content.addView(t);
            } else if (line.startsWith("## ")) {
                card = ui.card();
                card.addView(ui.text(line.substring(3), 16, R.color.text, true));
                content.addView(card, ui.gap(12));
            } else if (!line.isEmpty()) {
                if (card == null) {                      // items without a "## group": one card for all
                    card = ui.card();
                    content.addView(card, ui.gap(12));
                }
                boolean bullet = line.startsWith("- ");
                String h = (bullet ? line.substring(2) : line).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                        .replaceAll("\\*\\*(.+?)\\*\\*", "<b>$1</b>");
                card.addView(ui.text(android.text.Html.fromHtml((bullet ? "•&nbsp;&nbsp;" : "") + h, android.text.Html.FROM_HTML_MODE_LEGACY),
                        15, R.color.text, false), ui.gap(card.getChildCount() == 0 ? 0 : 8));
            }
        }
    }

    private void how() {
        content.addView(ui.title(R.string.how_title));
        LinearLayout c = ui.card();
        c.addView(ui.html(R.string.how_body));
        content.addView(c, ui.gap(8));
        content.addView(ui.secondary(R.string.back_home, v -> show(Screen.HOME)), ui.gap(20));
    }

    private void working() {
        content.addView(ui.title(R.string.working_title));
        content.addView(ui.body(getString(R.string.working_hint)));
        int total = Patcher.STEPS.length + 1;
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(total * 10);
        bar.setProgress(Math.min(total, State.step) * 10 + 5);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(ui.color(R.color.accent)));
        content.addView(bar, ui.gap(20));
        int[] names = { R.string.step_check, R.string.step_merge, R.string.step_code, R.string.step_resources,
                R.string.step_manifest, R.string.step_sign, R.string.step_install };
        LinearLayout c = ui.card();
        for (int i = 0; i < names.length; i++) {
            boolean doneStep = i < State.step, now = i == State.step;
            TextView t = ui.text((doneStep ? "✓  " : now ? "●  " : "○  ") + getString(names[i]), 16,
                    doneStep ? R.color.ok : now ? R.color.text : R.color.sub, now);
            t.setPadding(0, ui.dp(7), 0, ui.dp(7));
            c.addView(t);
        }
        content.addView(c, ui.gap(16));
        if (State.phase == State.Phase.INSTALLING) {
            content.addView(ui.body(getString(R.string.install_confirm)), ui.gap(16));
            Intent ask = State.confirm;
            if (ask != null) {                           // you may have left Android's window without answering
                content.addView(spacer());
                content.addView(ui.primary(R.string.install_again, v -> {
                    try { startActivity(ask); } catch (RuntimeException e) { State.log("confirm: " + e); }
                }), ui.gap(20));
                content.addView(ui.secondary(R.string.cancel, v -> {
                    State.phase = State.Phase.IDLE;
                    State.confirm = null;
                    State.cancelled = State.session;
                    try { getPackageManager().getPackageInstaller().abandonSession(State.session); } catch (RuntimeException ignored) { }
                    show(Screen.HOME);
                }), ui.gap(10));
            }
        } else {
            content.addView(spacer());
            content.addView(ui.secondary(R.string.cancel, v -> { State.cancel = true; v.setEnabled(false); }), ui.gap(20));
        }
    }

    private void done() {
        content.addView(logo());
        content.addView(ui.title(updating ? R.string.done_title_update : R.string.done_title), ui.gap(20));
        content.addView(ui.body(getString(updating ? R.string.done_body_update : R.string.done_body)));
        content.addView(spacer());
        content.addView(ui.primary(R.string.open_rector, v -> {
            Intent i = getPackageManager().getLaunchIntentForPackage(Apps.RECTOR);
            if (i != null) startActivity(i);
        }), ui.gap(24));
        content.addView(ui.secondary(R.string.back_home, v -> { State.phase = State.Phase.IDLE; show(Screen.HOME); }), ui.gap(10));
    }

    private void failed() {
        content.addView(ui.title(R.string.error_title));
        String msg = State.errorArg != null ? getString(State.errorText, State.errorArg) : getString(State.errorText);
        content.addView(ui.body(msg));
        content.addView(spacer());
        if (State.conflict) {
            content.addView(ui.primary(R.string.uninstall_old, v ->
                    startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + Apps.RECTOR)))), ui.gap(24));
            content.addView(ui.secondary(R.string.retry, v -> { State.phase = State.Phase.IDLE; startPatch(); }), ui.gap(10));
        } else {
            content.addView(ui.primary(R.string.retry, v -> { State.phase = State.Phase.IDLE; startPatch(); }), ui.gap(24));
        }
        content.addView(ui.secondary(R.string.back_home, v -> { State.phase = State.Phase.IDLE; show(Screen.HOME); }), ui.gap(10));
        TextView copy = ui.link(R.string.copy_details, v -> {
            String log;
            synchronized (State.class) { log = State.log.toString(); }
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Rector", log));
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
        });
        copy.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        content.addView(copy, ui.gap(8));
    }

    private void settings() {
        content.addView(ui.title(R.string.settings_title));

        LinearLayout u = ui.card();
        u.addView(ui.text(getString(R.string.updates_title), 18, R.color.text, true));
        Switch auto = new Switch(this);
        auto.setText(R.string.updates_auto);
        auto.setTextColor(ui.color(R.color.text));
        auto.setChecked(UpdateCheck.auto(this));
        auto.setEnabled(!UpdateCheck.testVersion(this));
        auto.setOnCheckedChangeListener((b, on) -> {
            UpdateCheck.prefs(this).edit().putBoolean("auto", on).apply();
            UpdateCheck.schedule(this);
        });
        u.addView(auto, ui.gap(10));
        u.addView(ui.secondary(R.string.updates_now, v -> {
            v.setEnabled(false);
            new Thread(() -> {
                int res;
                try { res = UpdateCheck.check(this) ? R.string.updates_found : R.string.updates_none; }
                catch (Exception e) { res = R.string.updates_failed; }
                int r = res;
                runOnUiThread(() -> { v.setEnabled(true); Toast.makeText(this, r, Toast.LENGTH_LONG).show(); });
            }).start();
        }), ui.gap(10));
        content.addView(u, ui.gap(12));

        LinearLayout a = ui.card();
        a.addView(ui.text(getString(R.string.about_title), 18, R.color.text, true));
        PackageInfo m = Apps.info(this, Apps.MAGISTER);
        int rb = Apps.rectorBundle(this);
        a.addView(ui.body(getString(R.string.about_versions, PatchService.version(this), io.github.rector_app.engine.Bundle.name(Bundles.bestVersion(this)),
                m == null ? getString(R.string.not_installed) : m.versionName + " (" + Apps.versionCode(m) + ")",
                rb < 0 ? getString(R.string.not_installed) : io.github.rector_app.engine.Bundle.name(Math.max(rb, 1)))), ui.gap(6));
        a.addView(ui.body(getString(R.string.about_unofficial)), ui.gap(10));
        a.addView(ui.link(R.string.about_github, v -> open(GITHUB)));
        a.addView(ui.link(R.string.license_rector, v -> showLegal("LICENSE")));
        a.addView(ui.link(R.string.license_others, v -> showLegal("THIRD_PARTY_NOTICES")));
        content.addView(a, ui.gap(12));
        content.addView(ui.secondary(R.string.back_home, v -> show(Screen.HOME)), ui.gap(20));
    }

    private void showLegal(String file) {
        legalFile = file;
        show(Screen.LEGAL);
    }

    /** A licence file from the repo for a phone screen: the files are wrapped at 72 columns, so each
     *  paragraph becomes one line again, except where a list item ("- ", "1. ", "(a) ") starts.
     *  The "====" rules around headings are dropped. */
    static String reflow(String txt) {
        StringBuilder out = new StringBuilder();
        for (String para : txt.trim().split("\\n\\s*\\n")) {
            StringBuilder p = new StringBuilder();
            String prev = "";
            for (String line : para.split("\\n")) {
                String l = line.trim();
                if (l.isEmpty() || l.matches("[=*]+")) continue;
                boolean item = l.matches("(\\([a-z0-9]+\\)|[0-9]+\\.|[-*•]) .*");
                boolean heading = prev.matches("[0-9]+\\. .*[^.,;:]") && prev.length() < 72;   // "1. Gebruiken mag"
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

    /** A licence text from the public repo (assets, copied at build time), in a card. */
    private void legal() {
        String txt;
        try (InputStream in = getAssets().open(legalFile)) {
            txt = new String(PatchService.readAll(in), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            txt = GITHUB + "/blob/main/" + legalFile;
        }
        content.addView(ui.text(getString(legalFile.equals("LICENSE") ? R.string.license_rector : R.string.license_others),
                24, R.color.text, true), ui.gap(8));
        LinearLayout card = ui.card();
        TextView t = ui.text(reflow(txt), 13, R.color.text, false);
        t.setTextIsSelectable(true);
        card.addView(t);
        content.addView(card, ui.gap(12));
        content.addView(ui.secondary(R.string.back_home, v -> show(Screen.SETTINGS)), ui.gap(20));
    }

    // ---- actions ------------------------------------------------------------------------------

    private void startPatch() {
        updating = Apps.rectorBundle(this) >= 0;           // for the done screen: installed or updated
        io.github.rector_app.engine.Bundle best;
        try { best = Bundles.best(this); } catch (Exception e) { best = null; }
        if (Apps.support(Apps.info(this, Apps.MAGISTER), best) != Apps.Support.OK) { render(); return; }
        if (!getPackageManager().canRequestPackageInstalls()) {
            dialog()
                    .setTitle(R.string.perm_title)
                    .setMessage(R.string.perm_body)
                    .setPositiveButton(R.string.perm_go, (d, w) -> {
                        waitingForInstallPermission = true;
                        startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !prefs().getBoolean("notifAsked", false)) {
            prefs().edit().putBoolean("notifAsked", true).apply();
            dialog()
                    .setTitle(R.string.notif_title)
                    .setMessage(R.string.notif_body)
                    .setPositiveButton(R.string.notif_yes, (d, w) -> requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQ_NOTIF))
                    .setNegativeButton(R.string.notif_no, (d, w) -> PatchService.start(this))
                    .setCancelable(false)
                    .show();
            return;
        }
        PatchService.start(this);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        if (req == REQ_NOTIF) PatchService.start(this);
    }

    private void openPlay() {
        try { open("market://details?id=" + Apps.MAGISTER); }
        catch (RuntimeException e) { open("https://play.google.com/store/apps/details?id=" + Apps.MAGISTER); }
    }

    private void mail() {
        Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + getString(R.string.email)));
        PackageInfo m = Apps.info(this, Apps.MAGISTER);
        i.putExtra(Intent.EXTRA_SUBJECT, "Rector en Magister " + (m == null ? "" : m.versionName));
        try { startActivity(i); } catch (RuntimeException e) { Toast.makeText(this, getString(R.string.email), Toast.LENGTH_LONG).show(); }
    }

    private void open(String url) { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }

    // ---- bits ----------------------------------------------------------------------------------

    private View logo() {
        android.widget.ImageView i = new android.widget.ImageView(this);
        i.setImageResource(R.mipmap.ic_launcher);
        i.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)));
        return i;
    }

    /** System dialogs in the current light/dark look (the activity theme's dialogs are the old Material ones). */
    private AlertDialog.Builder dialog() {
        boolean night = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        return new AlertDialog.Builder(this, night ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert);
    }

    private LinearLayout infoCard(int title, int body) {
        LinearLayout c = ui.card();
        c.addView(ui.text(getString(title), 16, R.color.text, true));
        c.addView(ui.body(getText(body)), ui.gap(4));            // getText keeps <b>
        return c;
    }

    /** Pushes the buttons below it to the bottom when the screen is taller than the content. */
    private View spacer() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, 0, 1f));
        return v;
    }
}

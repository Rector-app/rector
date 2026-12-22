package nl.magistermod;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.text.Html;
import android.text.method.LinkMovementMethod;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.webkit.MimeTypeMap;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import androidx.drawerlayout.widget.DrawerLayout;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * A page of ours that the app doesn't have at all (Opdrachten, Activiteiten): it gets its
 * own row in the side menu (MenuAdapter) and opens over whatever page the app shows.
 *
 * It stays while the app stays on that page: when the app goes somewhere else (another
 * menu item, a notification, a shortcut), the toolbar gets another title and we close.
 * Back on our first level closes us too, back to the app's page below.
 */
abstract class ExtraPage extends CoverPage {
    static final String OPDRACHTEN = "Opdrachten", ACTIVITEITEN = "Activiteiten",
        HUISWERK = "Huiswerk", AFWEZIGHEID = "Afwezigheid", MEDEDELINGEN = "Mededelingen";
    /** Rows we add to the menu (when the app has no such item). */
    static final String[] LABELS = { OPDRACHTEN, ACTIVITEITEN };
    /** The app's own items that open our page instead (its page stays reachable from ours). */
    static final String[] TAKEOVER = { HUISWERK, AFWEZIGHEID, MEDEDELINGEN };

    static boolean isTakeover(String l) {
        for (String x : TAKEOVER) if (x.equalsIgnoreCase(l)) return true;
        return false;
    }

    private static final WeakHashMap<DrawerLayout, List<ExtraPage>> byDrawer = new WeakHashMap<>();

    private boolean open;
    private String under;                          // the title of the app's page below us
    private final Set<String> ours = new HashSet<>();   // titles we've put in the toolbar

    ExtraPage(Activity a, DrawerLayout d) { super(a, d); }

    abstract String label();
    /** Opened (again) from the menu: start at the first level. */
    void onOpen() { }
    /** Back within our page (a level deeper): true if handled. */
    boolean back() { return false; }

    // ---------------------------------------------------------------- open / close

    static boolean isLabel(String l) {
        for (String x : LABELS) if (x.equalsIgnoreCase(l)) return true;
        return isTakeover(l);
    }

    /** The label as we spell it. */
    static String canonical(String l) {
        for (String x : LABELS) if (x.equalsIgnoreCase(l)) return x;
        for (String x : TAKEOVER) if (x.equalsIgnoreCase(l)) return x;
        return l;
    }

    /** "Pagina van Magister": let the app open its own page for this item. */
    void openAppPage() {
        MenuAdapter ma = MenuAdapter.last();
        close();
        if (ma != null) ma.openAppItem(label());
    }

    static boolean anyOpen() {
        for (List<ExtraPage> l : byDrawer.values()) for (ExtraPage p : l) if (p.open) return true;
        return false;
    }

    /** The label of the open page, or null. */
    static String openLabel() {
        for (List<ExtraPage> l : byDrawer.values()) for (ExtraPage p : l) if (p.open) return p.label();
        return null;
    }

    /** The app goes to one of its own pages: we make way. */
    static void closeAll() {
        for (List<ExtraPage> l : byDrawer.values()) for (ExtraPage p : new ArrayList<>(l)) if (p.open) p.close();
    }

    /** Show our page with this menu label. */
    static boolean open(Activity a, String label) {
        DrawerLayout d = Sidebar.drawer();
        if (a == null || d == null || !d.isAttachedToWindow() || d.getChildCount() < 2) return false;
        List<ExtraPage> pages = byDrawer.computeIfAbsent(d, k -> new ArrayList<>());
        ExtraPage page = null;
        for (ExtraPage p : pages) if (p.label().equals(label)) page = p;
        if (page == null) {
            page = label.equals(OPDRACHTEN) ? new OpdrachtenPage(a, d) : label.equals(ACTIVITEITEN) ? new ActiviteitenPage(a, d)
                : label.equals(HUISWERK) ? new HuiswerkPage(a, d) : label.equals(AFWEZIGHEID) ? new AfwezigheidPage(a, d)
                : label.equals(MEDEDELINGEN) ? new MededelingenPage(a, d) : null;
            if (page == null) return false;
            pages.add(page);
        }
        for (ExtraPage p : pages) if (p != page && p.open) p.close();
        SettingsPage.closeActive();                     // Instellingen hides every page of ours while it's open
        page.open = true;
        page.onOpen();
        if (page.isShown()) page.refreshToolbar();
        Sidebar.closeDrawer();
        d.requestLayout();
        return true;
    }

    private void close() {
        open = false;
        ours.clear();
        under = null;
        hideKeyboard();
        drawer.requestLayout();
    }

    /** After every layout pass (Sidebar.Hook). */
    static void followAll(View mauiContent) {
        for (java.util.Map.Entry<DrawerLayout, List<ExtraPage>> e : byDrawer.entrySet()) {
            if (e.getKey() == null || !e.getKey().isAttachedToWindow()) continue;
            // first the ones that go away: they give the toolbar its own title back, which the next one remembers
            for (ExtraPage p : e.getValue()) if (!p.open) p.update(mauiContent);
            for (ExtraPage p : e.getValue()) if (p.open) p.update(mauiContent);
        }
    }

    // ---------------------------------------------------------------- CoverPage

    @Override final boolean covers(View m) {
        if (!open) return false;
        String t = toolbarTitle();
        if (!isShown()) {                       // about to show: what's below is the app's page
            if (!ours.contains(t)) under = t;
            return true;
        }
        CharSequence now = title();
        if (now != null) ours.add(now.toString().trim());
        if (t.isEmpty() || ours.contains(t) || t.equals(under)) return true;
        // the app went to another page
        open = false;
        ours.clear();
        under = null;
        return false;
    }

    @Override final boolean onBack() {
        if (back()) { refreshToolbar(); return true; }
        return false;                                   // first level: Nav (the page before, or leave)
    }

    /** Back to {@code label}: if that's the app's page below our open page, close ours (true). */
    static boolean closeOver(String label) {
        MenuAdapter ma = MenuAdapter.last();
        for (List<ExtraPage> l : byDrawer.values()) for (ExtraPage p : new ArrayList<>(l)) {
            if (!p.open || p.under == null || ma == null) continue;
            String below = ma.findLabel(p.under);
            if (MenuAdapter.MIJN_GEGEVENS.equals(below)) below = MenuAdapter.INSTELLINGEN;
            if (!label.equals(below)) continue;
            p.close();
            if (MenuAdapter.INSTELLINGEN.equals(label)) {          // the app's Mijn gegevens below: Instellingen over it again
                SettingsPage.open(p.act, true);
                ma.setCurrent(MenuAdapter.MIJN_GEGEVENS);
            } else ma.setCurrent(below);
            return true;
        }
        return false;
    }

    @Override void refreshToolbar() {
        CharSequence t = title();
        if (t != null) ours.add(t.toString().trim());
        super.refreshToolbar();
    }

    // ---------------------------------------------------------------- menu counts

    /** The count shown on our menu row (null: none). */
    static String badge(Context c, String label) {
        if (isTakeover(label)) return null;               // the app's own count stays
        boolean o = OPDRACHTEN.equals(label);
        if (!o && !ACTIVITEITEN.equals(label)) return null;
        // the menu asks for every row it draws, and these lists hold a whole school year: count again only
        // when they changed (or a minute later: deadlines pass)
        String stamp = (o ? Store.stamp(c, Opdrachten.FILE) : Store.stamp(c, Activiteiten.FILE, Activiteiten.VIEWED)) + System.currentTimeMillis() / 60_000;
        int i = o ? 0 : 1;
        if (!stamp.equals(countFor[i])) { counts[i] = o ? Opdrachten.openCount(c) : Activiteiten.openCount(c); countFor[i] = stamp; }
        return counts[i] > 0 ? String.valueOf(counts[i]) : null;
    }

    private static final String[] countFor = new String[2];
    private static final int[] counts = new int[2];

    static final ExecutorService IO = Executors.newFixedThreadPool(2);
    /** Opening a page right after the menu fetched its list for the count: that one will do. */
    static final long FRESH_ENOUGH = 60_000;
    private static long countsAt;

    /** Another account (CoverPage.dropAll took the pages away). */
    static void forget() { byDrawer.clear(); countsAt = 0; OpdrachtenPage.writing = false; }

    /** Refresh the lists behind the counts (at most every 10 minutes), then run {@code done} on the main thread. */
    static void refreshCounts(Context c, Runnable done) {
        long now = android.os.SystemClock.uptimeMillis();
        if (countsAt != 0 && now - countsAt < 10 * 60 * 1000) return;
        countsAt = now;
        final Context app = c.getApplicationContext();
        IO.execute(() -> {
            try { Opdrachten.fetch(app, 10 * 60_000); } catch (Throwable t) { Log.i("Rector", "opdrachten: " + t.getMessage()); }
            try { Activiteiten.fetch(app, 10 * 60_000); } catch (Throwable t) { Log.i("Rector", "activiteiten: " + t.getMessage()); }
            new android.os.Handler(android.os.Looper.getMainLooper()).post(done);
        });
    }

    // ---------------------------------------------------------------- looks

    static String fmtDate(long t, boolean time) {
        if (t <= 0) return "";
        ZonedDateTime z = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault());
        LocalDate d = z.toLocalDate(), today = LocalDate.now();
        String day;
        if (d.equals(today)) day = "vandaag";
        else if (d.equals(today.plusDays(1))) day = "morgen";
        else if (d.equals(today.minusDays(1))) day = "gisteren";
        else {
            String[] wd = { "ma", "di", "wo", "do", "vr", "za", "zo" };
            String[] mn = { "jan", "feb", "mrt", "apr", "mei", "jun", "jul", "aug", "sep", "okt", "nov", "dec" };
            day = wd[d.getDayOfWeek().getValue() - 1] + " " + d.getDayOfMonth() + " " + mn[d.getMonthValue() - 1]
                + (d.getYear() != today.getYear() ? " " + d.getYear() : "");
        }
        return time ? day + " " + String.format(Locale.ROOT, "%d:%02d", z.getHour(), z.getMinute()) : day;
    }

    TextView sectionTitle(String s) {
        TextView t = text(s.toUpperCase(Locale.ROOT), 13, sansSemi, cSub);
        t.setLetterSpacing(0.05f);
        t.setPadding(px(16), px(18), px(16), px(6));
        return t;
    }

    /** Text from the server's HTML (descriptions), with working links. */
    TextView html(String h, float sp, int color) {
        TextView t = text("", sp, sans, color);
        CharSequence cs = Html.fromHtml(h == null ? "" : h, Html.FROM_HTML_MODE_COMPACT);
        int end = cs.length();
        while (end > 0 && Character.isWhitespace(cs.charAt(end - 1))) end--;
        t.setText(cs.subSequence(0, end));
        t.setLineSpacing(0, 1.25f);
        t.setLinkTextColor(cAccent);
        t.setMovementMethod(LinkMovementMethod.getInstance());
        t.setTextIsSelectable(false);
        return t;
    }

    static boolean emptyHtml(String h) {
        return h == null || Html.fromHtml(h, Html.FROM_HTML_MODE_COMPACT).toString().trim().isEmpty();
    }

    /** A wide button; {@code primary}: filled. */
    TextView button(String label, boolean primary) {
        TextView b = text(label, 15, sansSemi, primary ? cOnAccent : cAccent);
        b.setGravity(Gravity.CENTER);
        b.setPadding(px(18), px(12), px(18), px(12));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(px(22));
        if (primary) g.setColor(cAccent); else g.setStroke(px(1.2f), MenuViews.withAlpha(cAccent, 0.6f));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(MenuViews.withAlpha(primary ? cOnAccent : cAccent, 0.25f)), g, null));
        return b;
    }

    void setEnabledLook(TextView b, boolean on) {
        b.setEnabled(on);
        b.setAlpha(on ? 1f : 0.45f);
    }

    /** A small coloured label ("Te laat", "Ingeleverd"). */
    TextView pill(String s, int color) {
        TextView t = text(s, 12, sansSemi, color);
        t.setPadding(px(8), px(3), px(8), px(3));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(px(10));
        g.setColor(MenuViews.withAlpha(color, dark ? 0.22f : 0.12f));
        t.setBackground(g);
        return t;
    }

    int green() { return dark ? GradeColors.GREEN_DARK : GradeColors.GREEN; }
    int red() { return dark ? GradeColors.RED_DARK : GradeColors.RED; }
    int orange() { return dark ? 0xFFFFA657 : 0xFFC25E00; }

    // ---------------------------------------------------------------- attachments

    private final Map<String, Integer> progress = new HashMap<>();

    /** A list of attachments (BijlageDto: Naam, Grootte, ContentType, Links[Contents], Url, BronSoort). */
    LinearLayout attachments(JSONArray list) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject b = list.optJSONObject(i);
            if (b != null) col.addView(attachmentRow(b));
        }
        return col;
    }

    private View attachmentRow(JSONObject b) {
        String name = Opdrachten.str(b, "Naam");
        LinearLayout r = new LinearLayout(ctx);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(16), px(10), px(16), px(10));
        r.setBackground(ripple());
        TextView icon = text(fileIcon(name, b.optInt("BronSoort", 1)), 20, faRegular, fileColor(name));
        icon.setGravity(Gravity.CENTER);
        r.addView(icon, new LinearLayout.LayoutParams(px(32), -2));
        LinearLayout tx = new LinearLayout(ctx);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(px(12), 0, 0, 0);
        TextView n = text(name.isEmpty() ? "Bijlage" : name, 15, sans, cText);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        tx.addView(n);
        long size = b.optLong("Grootte");
        TextView sub = text(size > 0 ? BronnenPage.size(size) : "", 12, sans, cSub);
        sub.setPadding(0, px(2), 0, 0);
        if (size > 0) tx.addView(sub);
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        r.setOnClickListener(v -> openAttachment(b, sub));
        return r;
    }

    static String fileIcon(String name, int soort) {
        if (soort == 3 || soort == 2) return "\uf0c1";
        String e = ext(name);
        switch (e) {
            case "pdf": return "\uf1c1";
            case "doc": case "docx": case "odt": case "rtf": return "\uf1c2";
            case "xls": case "xlsx": case "ods": case "csv": return "\uf1c3";
            case "ppt": case "pptx": case "odp": return "\uf1c4";
            case "png": case "jpg": case "jpeg": case "gif": case "webp": case "heic": return "\uf1c5";
            case "zip": case "rar": case "7z": return "\uf1c6";
            case "mp3": case "wav": case "m4a": return "\uf1c7";
            case "mp4": case "mov": case "avi": case "mkv": return "\uf1c8";
            default: return "\uf15b";
        }
    }

    int fileColor(String name) {
        switch (ext(name)) {
            case "pdf": return dark ? 0xFFFF7B72 : 0xFFD93025;
            case "doc": case "docx": return dark ? 0xFF79B8FF : 0xFF2B579A;
            case "xls": case "xlsx": case "csv": return dark ? 0xFF56D364 : 0xFF217346;
            case "ppt": case "pptx": return dark ? 0xFFFFA657 : 0xFFC43E1C;
            default: return cSub;
        }
    }

    static String ext(String name) {
        int i = name == null ? -1 : name.lastIndexOf('.');
        return i > 0 && i >= name.length() - 6 ? name.substring(i + 1).toLowerCase(Locale.ROOT) : "";
    }

    /** Download (to cache/downloads/mm/b<id>/<name>) and open with another app; links in the browser. */
    void openAttachment(JSONObject b, TextView status) {
        String name = Opdrachten.str(b, "Naam");
        String url = Opdrachten.str(b, "Url");
        String href = Opdrachten.link(b.optJSONArray("Links"), "Contents");
        int soort = b.optInt("BronSoort", 1);
        if ((soort == 3 || soort == 2) && url.startsWith("http")) { browse(url); return; }
        if (href == null || href.isEmpty()) { if (url.startsWith("http")) browse(url); else toast("Deze bijlage kan niet worden geopend"); return; }
        String key = href;
        if (progress.containsKey(key)) return;
        String safe = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (safe.isEmpty()) safe = "bijlage";
        int id = b.optInt("Id");
        final File target = new File(new File(ctx.getCacheDir(), "downloads/mm/b" + (id != 0 ? id : Math.abs(href.hashCode()))), safe);
        final String type = Opdrachten.str(b, "ContentType");
        if (target.isFile() && target.length() > 0) { view(target, type, name); return; }
        progress.put(key, 0);
        final CharSequence before = status.getText();
        status.setText("Downloaden…");
        final long total = b.optLong("Grootte");
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            String err = null;
            try {
                Accounts.Session s = Accounts.require(app);
                final long[] last = { 0 };
                s.download(href, target, done -> {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (total <= 0 || now - last[0] < 200) return;
                    last[0] = now;
                    int pct = (int) Math.min(99, done * 100 / total);
                    main.post(() -> status.setText("Downloaden… " + pct + "%"));
                });
            } catch (Throwable t) {
                err = Accounts.problem(t);
                failed("bijlage", t);
            }
            final boolean ok = err == null;
            main.post(() -> {
                progress.remove(key);
                status.setText(before);
                if (ok) view(target, type, name); else toast("Downloaden lukte niet: " + problem);
            });
        });
    }

    void view(File f, String type, String name) {
        try {
            File base = new File(ctx.getCacheDir(), "downloads");
            String rel = f.getCanonicalPath().substring(base.getCanonicalPath().length() + 1);
            StringBuilder p = new StringBuilder();
            for (String part : rel.split("/")) p.append('/').append(Uri.encode(part));
            Uri uri = Uri.parse("content://" + ctx.getPackageName() + ".fileprovider/magister_downloads" + p);
            if (type == null || type.isEmpty()) type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext(name));
            if (PdfViewer.isPdf(type, name) && PdfViewer.show(act, f, name, uri)) return;
            Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, type == null ? "*/*" : type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(Intent.createChooser(i, name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException e) {
            toast("Geen app om dit bestand te openen");
        } catch (Throwable t) {
            Log.w("Rector", "bijlage view", t);
            toast("Openen lukte niet");
        }
    }

    void browse(String url) {
        try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (ActivityNotFoundException e) { toast("Geen browser gevonden"); }
    }
}

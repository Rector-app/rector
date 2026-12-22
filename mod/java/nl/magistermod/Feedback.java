package nl.magistermod;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Feedback: an email to the maker (the sidebar's feedback button), and now and then a question that
 * points to that button. The question comes at most once per app start, only after Rector has been
 * used for a while: 7 days after the first start and at least 5 starts, then again 60 days after the
 * last time; never again after "Nooit meer tonen".
 */
final class Feedback {
    static final String EMAIL = "pyxelflux@fastmail.com";
    static final String SUBJECT = "Feedback over Rector";
    static final String TEXT = "Als jij iets zou kunnen veranderen aan Rector, wat zou het zijn? Laat het weten via de "
            + "feedback-knop, ik doe mijn best om iedereen blij te maken.";
    private static final long DAY = 24L * 3600 * 1000, FIRST_AFTER = 7 * DAY, AGAIN_AFTER = 60 * DAY;
    private static final int MIN_STARTS = 5;
    private static boolean checked;              // once per process

    private Feedback() { }

    /** A new email to the maker in the phone's mail app; without one, the address is copied. */
    static void open(Context c) {
        Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
                .putExtra(Intent.EXTRA_EMAIL, new String[] { EMAIL })
                .putExtra(Intent.EXTRA_SUBJECT, SUBJECT);
        if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(i);
        } catch (Throwable t) {                  // no mail app
            Log.w("Rector", "feedback", t);
            try {
                ((ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("e-mail", EMAIL));
                Toast.makeText(c, "Geen mail-app gevonden. Het adres is gekopieerd: " + EMAIL, Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) { }
        }
    }

    /** Called when the app's menu is ready; asks a few seconds later if it's time. */
    static void maybeAsk(Activity a) {
        if (checked) return;
        checked = true;
        SharedPreferences p = prefs(a);
        if (p.getBoolean("fb_never", false) || !Accent.promptsOn(a)) return;     // "Nooit meer tonen" (or, in Rector 1.2, "Nooit meer zulke popups")
        long now = System.currentTimeMillis(), first = p.getLong("fb_first", 0), last = p.getLong("fb_last", 0);
        int starts = p.getInt("fb_starts", 0) + 1;
        SharedPreferences.Editor e = p.edit().putInt("fb_starts", starts);
        if (first == 0) e.putLong("fb_first", first = now);
        e.apply();
        boolean due = starts >= MIN_STARTS && now - first >= FIRST_AFTER && (last == 0 || now - last >= AGAIN_AFTER);
        if (!due || Accent.shownThisRun) return;                                // one question per start
        a.getWindow().getDecorView().postDelayed(() -> {
            if (a.isFinishing() || !a.hasWindowFocus()) return;    // not now (another app, a dialog): next start
            p.edit().putLong("fb_last", System.currentTimeMillis()).apply();
            ask(a);
        }, 5000);
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(Prewarm.PREFS, Context.MODE_PRIVATE); }

    /** The question: a rounded card with "Feedback geven", "Later" and "Nooit meer tonen". */
    static void ask(Activity a) {
        float dp = a.getResources().getDisplayMetrics().density;
        boolean dark = (a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int bg = dark ? 0xFF24262B : Color.WHITE, text = dark ? 0xFFF1F3F5 : 0xFF1B1D21, sub = dark ? 0xFFB4B9C2 : 0xFF5F6670;
        int accent = MenuViews.accent(dark);
        Dialog d = new Dialog(a);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(24 * dp);
        box.setPadding(pad, pad, pad, Math.round(12 * dp));
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(bg);
        shape.setCornerRadius(28 * dp);
        box.setBackground(shape);

        TextView title = new TextView(a);
        title.setText("Wat zou jij veranderen aan Rector?");
        title.setTextColor(text);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        box.addView(title);

        TextView msg = new TextView(a);
        msg.setText(TEXT);
        msg.setTextColor(sub);
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        msg.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, -2);
        mp.topMargin = Math.round(10 * dp);
        box.addView(msg, mp);

        TextView go = button(a, "Feedback geven", Color.WHITE, dp);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(accent);
        pill.setCornerRadius(24 * dp);
        go.setBackground(pill);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, Math.round(48 * dp));
        gp.topMargin = Math.round(22 * dp);
        box.addView(go, gp);

        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER);
        TextView never = button(a, "Nooit meer tonen", sub, dp), later = button(a, "Later", accent, dp);
        row.addView(never, new LinearLayout.LayoutParams(0, Math.round(48 * dp), 1f));
        row.addView(later, new LinearLayout.LayoutParams(0, Math.round(48 * dp), 1f));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.topMargin = Math.round(4 * dp);
        box.addView(row, rp);

        go.setOnClickListener(v -> { d.dismiss(); open(a); });
        later.setOnClickListener(v -> d.dismiss());
        never.setOnClickListener(v -> { prefs(a).edit().putBoolean("fb_never", true).apply(); d.dismiss(); });

        d.setContentView(box);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = Math.min(a.getResources().getDisplayMetrics().widthPixels - Math.round(48 * dp), Math.round(400 * dp));
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
    }

    private static TextView button(Context c, String label, int color, float dp) {
        TextView b = new TextView(c);
        b.setText(label);
        b.setTextColor(color);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setGravity(Gravity.CENTER);
        TypedValue tv = new TypedValue();
        if (c.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) b.setBackgroundResource(tv.resourceId);
        b.setClickable(true);
        return b;
    }
}

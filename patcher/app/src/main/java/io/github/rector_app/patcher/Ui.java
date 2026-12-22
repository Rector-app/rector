package io.github.rector_app.patcher;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.text.Html;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small view builders so every screen looks the same. */
final class Ui {
    final Context c;

    Ui(Context c) { this.c = c; }

    int dp(float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }
    int color(int res) { return c.getColor(res); }

    LinearLayout column() {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    TextView text(CharSequence s, float sp, int colorRes, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color(colorRes));
        t.setLineSpacing(0, 1.15f);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    TextView title(int res) {
        TextView t = text(c.getString(res), 26, R.color.text, true);
        t.setPadding(0, 0, 0, dp(12));
        return t;
    }

    TextView body(CharSequence s) { return text(s, 15, R.color.sub, false); }

    TextView html(int res) {
        TextView t = text(Html.fromHtml(c.getString(res).replace("\n", "<br>"), Html.FROM_HTML_MODE_LEGACY), 15, R.color.text, false);
        return t;
    }

    LinearLayout card() {
        LinearLayout l = column();
        GradientDrawable g = new GradientDrawable();
        g.setColor(color(R.color.card));
        g.setCornerRadius(dp(16));
        l.setBackground(g);
        l.setPadding(dp(18), dp(16), dp(18), dp(16));
        return l;
    }

    /** A card title with a coloured status dot. */
    LinearLayout cardHead(String name, int dotColor) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(c);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color(dotColor));
        dot.setBackground(g);
        row.addView(dot, new LinearLayout.LayoutParams(dp(10), dp(10)));
        TextView t = text(name, 18, R.color.text, true);
        t.setPadding(dp(10), 0, 0, 0);
        row.addView(t);
        return row;
    }

    Button primary(int res, View.OnClickListener l) {
        Button b = button(c.getString(res), R.color.accent, 0xFFFFFFFF);
        b.setOnClickListener(l);
        return b;
    }

    Button secondary(int res, View.OnClickListener l) {
        Button b = button(c.getString(res), R.color.accent_soft, color(R.color.accent));
        b.setOnClickListener(l);
        return b;
    }

    private Button button(String s, int bgRes, int fg) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTextColor(fg);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(52));
        GradientDrawable g = new GradientDrawable();
        g.setColor(color(bgRes));
        g.setCornerRadius(dp(26));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000), g, null));
        return b;
    }

    TextView link(int res, View.OnClickListener l) {
        TextView t = text(c.getString(res), 15, R.color.accent, true);
        t.setPadding(0, dp(12), 0, dp(12));
        t.setOnClickListener(l);
        return t;
    }

    LinearLayout.LayoutParams gap(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(topDp);
        return p;
    }
}

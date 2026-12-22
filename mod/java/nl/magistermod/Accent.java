package nl.magistermod;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Your colour: the circles to pick from (Instellingen and the first-start question), the colour picker
 * for your own colour, and the question itself.
 *
 * The question comes once, the first time the menu is ready after installing or updating to a Rector
 * with colours.
 */
final class Accent {
    private static final String ASKED = "accent_asked", PROMPTS_OFF = "prompts_off";
    /** The colour question was shown in this run: the feedback question waits for another start. */
    static boolean shownThisRun;
    private static boolean checked;

    private Accent() { }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(Prewarm.PREFS, Context.MODE_PRIVATE); }

    /** False for who chose "Nooit meer zulke popups" (or turned them off in Instellingen) in Rector 1.2, which had that: still respected. */
    static boolean promptsOn(Context c) { return !prefs(c).getBoolean(PROMPTS_OFF, false); }

    /** Use this colour everywhere, now. */
    static void apply(Activity a, int color) {
        Theme.setAccent(a, color);
        Inject.pushTheme(a);
        MenuAdapter.recolourAll();
        Theme.paint(a);
        DayWidget.refresh(a);
    }

    // ---------------------------------------------------------------- the question

    /** Called when the app's menu is ready: the colour question, once, a moment later. */
    static void maybeAsk(Activity a) {
        if (checked) return;
        checked = true;
        SharedPreferences p = prefs(a);
        if (p.getBoolean(ASKED, false) || !promptsOn(a)) return;
        shownThisRun = true;                                   // the feedback question waits for another start
        a.getWindow().getDecorView().postDelayed(() -> {
            if (a.isFinishing() || !a.hasWindowFocus()) { checked = false; return; }   // not now: the next time the menu is ready
            p.edit().putBoolean(ASKED, true).apply();
            ask(a);
        }, 1500);
    }

    /** "Kies je kleur": the circles (a tap uses the colour right away) and Klaar. */
    static void ask(Activity a) {
        Style st = new Style(a);
        Dialog d = new Dialog(a);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout box = st.card();
        box.setPadding(st.px(24), st.px(24), st.px(24), st.px(24));     // (the last thing in it is a filled button)
        box.addView(st.title("Kies je kleur"));
        box.addView(st.body("Geef Rector je eigen kleur, of houd het blauw van Magister. Je kunt dit altijd veranderen in Instellingen."), st.below(10));

        TextView done = st.button("", Color.WHITE);
        IconRow icon = new IconRow(a, st, AppIcon.on(a));
        icon.onChange = on -> AppIcon.set(a, on);
        Runnable label = () -> {
            icon.sw.setChecked(AppIcon.on(a));
            icon.show(Theme.accentColor());
            done.setText(Theme.accentColor() == Theme.DEFAULT_ACCENT ? "Blauw houden" : "Klaar");
            done.setBackground(st.pill(MenuViews.accent(st.dark)));
        };
        View grid = swatches(a, st.dark, color -> { apply(a, color); label.run(); },
                () -> picker(a, Theme.accentColor(), color -> { apply(a, color); label.run(); }));
        box.addView(grid, st.below(18));
        if (AppIcon.available(a)) box.addView(icon, st.below(16));
        label.run();
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, st.px(48));
        gp.topMargin = st.px(20);
        box.addView(done, gp);
        done.setOnClickListener(v -> d.dismiss());
        st.show(d, box);
    }

    // ---------------------------------------------------------------- the circles

    interface Pick { void pick(int color); }

    /**
     * The preset colours and a last circle for your own colour, in rows of five. onPick gets the colour
     * (the circles follow the setting by themselves); onCustom opens the picker.
     */
    static View swatches(Context c, boolean dark, Pick onPick, Runnable onCustom) {
        LinearLayout grid = new LinearLayout(c);
        grid.setOrientation(LinearLayout.VERTICAL);
        int n = Theme.PRESETS.length + 1, perRow = 5;
        Swatch[] all = new Swatch[n];
        LinearLayout row = null;
        for (int i = 0; i < n; i++) {
            if (i % perRow == 0) {
                row = new LinearLayout(c);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) rp.topMargin = Math.round(10 * c.getResources().getDisplayMetrics().density);
                grid.addView(row, rp);
            }
            boolean custom = i == n - 1;
            Swatch s = new Swatch(c, custom ? 0 : Theme.PRESETS[i], custom, dark);
            s.setContentDescription(custom ? "Eigen kleur kiezen" : Theme.PRESET_NAMES[i]);
            all[i] = s;
            s.setOnClickListener(v -> {
                if (custom) onCustom.run();
                else onPick.pick(s.color);
            });
            row.addView(s, new LinearLayout.LayoutParams(0, Math.round(48 * c.getResources().getDisplayMetrics().density), 1f));
        }
        for (int i = n; i % perRow != 0; i++) row.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
        // the check mark follows the setting, also after the picker or another screen changed it
        Runnable sync = () -> {
            int cur = Theme.accentColor();
            boolean preset = false;
            for (int i = 0; i < n - 1; i++) { boolean on = all[i].color == cur; all[i].setSelectedColour(on); preset |= on; }
            all[n - 1].setColour(preset ? 0 : cur);
            all[n - 1].setSelectedColour(!preset);
        };
        sync.run();
        final android.view.ViewTreeObserver.OnPreDrawListener follow = () -> { sync.run(); return true; };
        grid.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { v.getViewTreeObserver().addOnPreDrawListener(follow); }
            @Override public void onViewDetachedFromWindow(View v) { v.getViewTreeObserver().removeOnPreDrawListener(follow); }
        });
        return grid;
    }

    /** One circle: a preset colour, or (custom) a colour wheel with your own colour in the middle. */
    static final class Swatch extends View {
        int color;
        final boolean custom, dark;
        private boolean on;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path check = new Path();

        Swatch(Context c, int color, boolean custom, boolean dark) {
            super(c);
            this.color = color;
            this.custom = custom;
            this.dark = dark;
            setClickable(true);
            TypedValue tv = new TypedValue();
            if (c.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) setBackgroundResource(tv.resourceId);
        }

        void setSelectedColour(boolean on) { if (this.on != on) { this.on = on; invalidate(); } }

        void setColour(int c) { if (color != c) { color = c; invalidate(); } }

        @Override protected void onDraw(Canvas cv) {
            float dp = getResources().getDisplayMetrics().density;
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(Math.min(getWidth(), getHeight()) / 2f - 2 * dp, 20 * dp);
            int shown = custom ? (color == 0 ? 0 : (dark ? Theme.onDark(color) : Theme.onLight(color)))
                    : (dark ? (color == Theme.DEFAULT_ACCENT ? MenuViews.ACCENT_DARK_DEFAULT : Theme.onDark(color)) : Theme.onLight(color));
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            float inner = on ? r - 5 * dp : r;
            if (custom) {
                p.setShader(new SweepGradient(cx, cy, new int[] { 0xFFFF3B30, 0xFFFFCC00, 0xFF34C759, 0xFF00C7BE, 0xFF007AFF, 0xFFAF52DE, 0xFFFF3B30 }, null));
                cv.drawCircle(cx, cy, inner, p);
                p.setShader(null);
                if (shown != 0) {
                    p.setColor(shown);
                    cv.drawCircle(cx, cy, inner - 4 * dp, p);
                } else {                                                  // a "+" on the wheel
                    p.setColor(Color.WHITE);
                    cv.drawCircle(cx, cy, inner - 4 * dp, p);
                    p.setColor(0xFF5F6670);
                    p.setStrokeWidth(2 * dp);
                    p.setStyle(Paint.Style.STROKE);
                    float a = 5.5f * dp;
                    cv.drawLine(cx - a, cy, cx + a, cy, p);
                    cv.drawLine(cx, cy - a, cx, cy + a, p);
                    p.setStyle(Paint.Style.FILL);
                }
            } else {
                p.setColor(shown);
                cv.drawCircle(cx, cy, inner, p);
            }
            if (on) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2.5f * dp);
                p.setColor(custom && shown == 0 ? (dark ? 0xFFB4B9C2 : 0xFF5F6670) : shown);
                cv.drawCircle(cx, cy, r - 1.25f * dp, p);
                if (!custom || shown != 0) {                              // a check mark in the middle
                    p.setColor(Theme.hsl(shown)[2] > 0.62f ? 0xFF0B1A2A : Color.WHITE);
                    p.setStrokeWidth(2.4f * dp);
                    p.setStrokeCap(Paint.Cap.ROUND);
                    p.setStrokeJoin(Paint.Join.ROUND);
                    check.reset();
                    check.moveTo(cx - 5.5f * dp, cy + 0.5f * dp);
                    check.lineTo(cx - 1.5f * dp, cy + 4.5f * dp);
                    check.lineTo(cx + 6 * dp, cy - 4 * dp);
                    cv.drawPath(check, p);
                }
                p.setStyle(Paint.Style.FILL);
            }
        }
    }

    // ---------------------------------------------------------------- the picker

    /** Your own colour: a saturation/brightness square, a hue bar, a preview on light and dark, and #hex. */
    static void picker(Activity a, int start, Pick onPick) {
        Style st = new Style(a);
        Dialog d = new Dialog(a);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout box = st.card();
        box.addView(st.title("Eigen kleur"));

        float[] hsv = new float[3];
        Color.colorToHSV(start, hsv);
        SvPanel sv = new SvPanel(a);
        HueBar hue = new HueBar(a);
        LinearLayout.LayoutParams svp = new LinearLayout.LayoutParams(-1, st.px(170));
        svp.topMargin = st.px(16);
        box.addView(sv, svp);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, st.px(32));
        hp.topMargin = st.px(14);
        box.addView(hue, hp);

        // preview: a button and a word in the colour, on a light and on a dark card
        LinearLayout previews = new LinearLayout(a);
        previews.setOrientation(LinearLayout.HORIZONTAL);
        Preview light = new Preview(a, false), darkP = new Preview(a, true);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, st.px(64), 1f);
        lp1.rightMargin = st.px(6);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, st.px(64), 1f);
        lp2.leftMargin = st.px(6);
        previews.addView(light, lp1);
        previews.addView(darkP, lp2);
        box.addView(previews, st.below(16));

        EditText hex = new EditText(a);
        hex.setSingleLine(true);
        hex.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        hex.setFilters(new InputFilter[] { new InputFilter.LengthFilter(7) });
        hex.setTextColor(st.text);
        hex.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        hex.setTypeface(Typeface.MONOSPACE);
        hex.setGravity(Gravity.CENTER);
        hex.setBackground(st.field());
        hex.setPadding(st.px(12), st.px(8), st.px(12), st.px(8));
        LinearLayout.LayoutParams xp = new LinearLayout.LayoutParams(st.px(140), -2);
        xp.topMargin = st.px(14);
        xp.gravity = Gravity.CENTER_HORIZONTAL;
        box.addView(hex, xp);
        // (your own colour: the nearest of the icons there are)
        IconRow icon = new IconRow(a, st, AppIcon.on(a));
        if (AppIcon.available(a)) box.addView(icon, st.below(12));

        boolean[] typing = { false };
        Runnable update = () -> {
            int c = Color.HSVToColor(hsv);
            sv.set(hsv[0], hsv[1], hsv[2]);
            hue.set(hsv[0]);
            light.set(c);
            darkP.set(c);
            icon.show(c);
            if (!typing[0]) {
                String h = String.format(Locale.ROOT, "#%06X", c & 0xFFFFFF);
                if (!h.contentEquals(hex.getText())) hex.setText(h);
            }
        };
        sv.listener = (s, v) -> { hsv[1] = s; hsv[2] = v; update.run(); };
        hue.listener = h -> { hsv[0] = h; update.run(); };
        hex.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st0, int c, int af) { }
            @Override public void onTextChanged(CharSequence s, int st0, int b, int c) { }
            @Override public void afterTextChanged(Editable e) {
                String t = e.toString().trim();
                if (!t.startsWith("#")) t = "#" + t;
                if (!t.matches("#[0-9a-fA-F]{6}")) return;
                int c = Color.parseColor(t);
                float[] n = new float[3];
                Color.colorToHSV(c, n);
                if (Color.HSVToColor(n) == Color.HSVToColor(hsv)) return;
                System.arraycopy(n, 0, hsv, 0, 3);
                typing[0] = true;
                update.run();
                typing[0] = false;
            }
        });
        update.run();

        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER);
        TextView cancel = st.button("Annuleren", st.sub), ok = st.button("Kiezen", MenuViews.accent(st.dark));
        row.addView(cancel, new LinearLayout.LayoutParams(0, st.px(48), 1f));
        row.addView(ok, new LinearLayout.LayoutParams(0, st.px(48), 1f));
        box.addView(row, st.below(14));
        cancel.setOnClickListener(v -> d.dismiss());
        ok.setOnClickListener(v -> {
            d.dismiss();
            AppIcon.set(a, icon.sw.isChecked());
            onPick.pick(Color.HSVToColor(hsv));
        });
        st.show(d, box);
    }

    /** "App-icoon in dezelfde kleur": the icon as it will be (blue while the switch is off) and a switch. */
    private static final class IconRow extends LinearLayout {
        final android.widget.Switch sw;
        private final android.widget.ImageView pic;
        private int shown = -1, color = Theme.DEFAULT_ACCENT;
        java.util.function.Consumer<Boolean> onChange;

        IconRow(Activity a, Style st, boolean on) {
            super(a);
            setGravity(Gravity.CENTER_VERTICAL);
            pic = new android.widget.ImageView(a);
            addView(pic, new LayoutParams(st.px(40), st.px(40)));
            TextView t = st.body("App-icoon in dezelfde kleur");
            t.setTextColor(st.text);
            LayoutParams tp = new LayoutParams(0, -2, 1f);
            tp.leftMargin = st.px(12);
            tp.rightMargin = st.px(8);
            addView(t, tp);
            sw = new android.widget.Switch(a);
            sw.setChecked(on);
            addView(sw);
            sw.setContentDescription("App-icoon in dezelfde kleur");
            setOnClickListener(v -> sw.toggle());
            sw.setOnCheckedChangeListener((s, now) -> {
                picture();
                if (onChange != null) onChange.accept(now);
            });
            tint(sw, MenuViews.accent(st.dark), st.dark);
        }

        void show(int color) {
            tint(sw, MenuViews.accent(((getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)),
                (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
            this.color = color;
            picture();
        }

        private void picture() {
            int c = sw.isChecked() ? color : Theme.DEFAULT_ACCENT, i = AppIcon.nearest(c);
            if (i == shown) return;
            shown = i;
            pic.setImageDrawable(AppIcon.preview(getContext(), c));
        }

        private static void tint(android.widget.Switch s, int accent, boolean dark) {
            int[][] states = { { android.R.attr.state_checked }, { } };
            s.setThumbTintList(new android.content.res.ColorStateList(states, new int[] { accent, dark ? 0xFFBDBDC2 : 0xFFFFFFFF }));
            s.setTrackTintList(new android.content.res.ColorStateList(states, new int[] { MenuViews.withAlpha(accent, 0.45f), dark ? 0xFF55565C : 0xFFC4C7CC }));
        }
    }

    interface SvListener { void changed(float s, float v); }
    interface HueListener { void changed(float h); }

    /** Saturation (left to right) and brightness (top to bottom) for one hue. */
    static final class SvPanel extends View {
        SvListener listener;
        private float h, s, v;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clip = new Path();
        private final RectF r = new RectF();

        SvPanel(Context c) {
            super(c);
            ring.setStyle(Paint.Style.STROKE);
            setLayerType(LAYER_TYPE_SOFTWARE, null);         // the ring's shadow
        }

        void set(float h, float s, float v) { this.h = h; this.s = s; this.v = v; invalidate(); }

        @Override protected void onDraw(Canvas cv) {
            float dp = getResources().getDisplayMetrics().density, w = getWidth(), ht = getHeight();
            r.set(0, 0, w, ht);
            clip.reset();
            clip.addRoundRect(r, 14 * dp, 14 * dp, Path.Direction.CW);
            cv.save();
            cv.clipPath(clip);
            p.setShader(null);
            p.setColor(Color.HSVToColor(new float[] { h, 1, 1 }));
            cv.drawRect(r, p);
            p.setShader(new LinearGradient(0, 0, w, 0, Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP));
            cv.drawRect(r, p);
            p.setShader(new LinearGradient(0, 0, 0, ht, 0x00000000, Color.BLACK, Shader.TileMode.CLAMP));
            cv.drawRect(r, p);
            cv.restore();
            float x = s * w, y = (1 - v) * ht;
            ring.setStrokeWidth(3 * dp);
            ring.setColor(Color.WHITE);
            ring.setShadowLayer(3 * dp, 0, 1 * dp, 0x66000000);
            cv.drawCircle(x, y, 10 * dp, ring);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            getParent().requestDisallowInterceptTouchEvent(true);
            float ns = Math.max(0, Math.min(1, e.getX() / getWidth())), nv = 1 - Math.max(0, Math.min(1, e.getY() / getHeight()));
            if (listener != null) listener.changed(ns, nv);
            return true;
        }
    }

    /** The hue, red to red. */
    static final class HueBar extends View {
        HueListener listener;
        private float h;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        HueBar(Context c) {
            super(c);
            ring.setStyle(Paint.Style.STROKE);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        void set(float h) { this.h = h; invalidate(); }

        @Override protected void onDraw(Canvas cv) {
            float dp = getResources().getDisplayMetrics().density, w = getWidth(), ht = getHeight(), pad = 12 * dp;
            int[] cols = new int[7];
            for (int i = 0; i < 7; i++) cols[i] = Color.HSVToColor(new float[] { i * 60f % 360, 1, 1 });
            cols[6] = Color.HSVToColor(new float[] { 359.9f, 1, 1 });
            r.set(pad, ht / 2 - 7 * dp, w - pad, ht / 2 + 7 * dp);
            p.setShader(new LinearGradient(r.left, 0, r.right, 0, cols, null, Shader.TileMode.CLAMP));
            cv.drawRoundRect(r, 7 * dp, 7 * dp, p);
            p.setShader(null);
            float x = r.left + h / 360f * r.width();
            p.setColor(Color.HSVToColor(new float[] { h, 1, 1 }));
            cv.drawCircle(x, ht / 2, 10 * dp, p);
            ring.setStrokeWidth(3 * dp);
            ring.setColor(Color.WHITE);
            ring.setShadowLayer(3 * dp, 0, 1 * dp, 0x66000000);
            cv.drawCircle(x, ht / 2, 10 * dp, ring);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            getParent().requestDisallowInterceptTouchEvent(true);
            float pad = 12 * getResources().getDisplayMetrics().density;
            float t = Math.max(0, Math.min(1, (e.getX() - pad) / (getWidth() - 2 * pad)));
            if (listener != null) listener.changed(Math.min(359.9f, t * 360));
            return true;
        }
    }

    /** How the colour will look: a button and a word, on a light or a dark card (the colour as Rector uses it). */
    static final class Preview extends View {
        private final boolean dark;
        private int color;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), t = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        Preview(Context c, boolean dark) {
            super(c);
            this.dark = dark;
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }

        void set(int c) { color = c; invalidate(); }

        @Override protected void onDraw(Canvas cv) {
            float dp = getResources().getDisplayMetrics().density, w = getWidth(), h = getHeight();
            int acc = dark ? Theme.onDark(color) : Theme.onLight(color);
            r.set(0, 0, w, h);
            p.setColor(dark ? 0xFF1A1C20 : 0xFFF1F4F8);
            cv.drawRoundRect(r, 14 * dp, 14 * dp, p);
            float ph = 30 * dp, pw = Math.min(w * 0.42f, 64 * dp);
            r.set(12 * dp, (h - ph) / 2, 12 * dp + pw, (h + ph) / 2);
            p.setColor(acc);
            cv.drawRoundRect(r, ph / 2, ph / 2, p);
            t.setTextSize(13 * dp);
            t.setColor(Theme.hsl(acc)[2] > 0.62f ? 0xFF0B1A2A : Color.WHITE);
            t.setTextAlign(Paint.Align.CENTER);
            cv.drawText("Ok", r.centerX(), r.centerY() + 4.5f * dp, t);
            t.setTextAlign(Paint.Align.LEFT);
            t.setColor(acc);
            t.setTextSize(15 * dp);
            float tx = r.right + 10 * dp;
            if (tx + t.measureText("Agenda") < w - 6 * dp) cv.drawText("Agenda", tx, h / 2 + 5 * dp, t);
        }
    }

    // ---------------------------------------------------------------- dialog style (like Feedback's)

    private static final class Style {
        final Activity a;
        final float dp;
        final boolean dark;
        final int bg, text, sub;

        Style(Activity a) {
            this.a = a;
            dp = a.getResources().getDisplayMetrics().density;
            dark = (a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            bg = dark ? 0xFF24262B : Color.WHITE;
            text = dark ? 0xFFF1F3F5 : 0xFF1B1D21;
            sub = dark ? 0xFFB4B9C2 : 0xFF5F6670;
        }

        int px(float v) { return Math.round(v * dp); }

        LinearLayout card() {
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(px(24), px(24), px(24), px(12));
            GradientDrawable shape = new GradientDrawable();
            shape.setColor(bg);
            shape.setCornerRadius(28 * dp);
            box.setBackground(shape);
            return box;
        }

        TextView title(String s) {
            TextView t = new TextView(a);
            t.setText(s);
            t.setTextColor(text);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            return t;
        }

        TextView body(String s) {
            TextView t = new TextView(a);
            t.setText(s);
            t.setTextColor(sub);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            t.setLineSpacing(0, 1.2f);
            return t;
        }

        LinearLayout.LayoutParams below(int topDp) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = px(topDp);
            return lp;
        }

        TextView button(String label, int color) {
            TextView b = new TextView(a);
            b.setText(label);
            b.setTextColor(color);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            TypedValue tv = new TypedValue();
            if (a.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) b.setBackgroundResource(tv.resourceId);
            b.setClickable(true);
            return b;
        }

        GradientDrawable pill(int color) {
            GradientDrawable g = new GradientDrawable();
            g.setColor(color);
            g.setCornerRadius(24 * dp);
            return g;
        }

        GradientDrawable field() {
            GradientDrawable g = new GradientDrawable();
            g.setColor(dark ? 0xFF1A1C20 : 0xFFF1F4F8);
            g.setCornerRadius(12 * dp);
            return g;
        }

        void show(Dialog d, View box) {
            android.widget.ScrollView sc = new android.widget.ScrollView(a);    // big fonts: the card scrolls
            sc.addView(box);
            d.setContentView(sc);
            android.view.Window w = d.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                int width = Math.min(a.getResources().getDisplayMetrics().widthPixels - px(48), px(400));
                w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            d.show();
        }
    }
}

package nl.magistermod;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.Arrays;
import java.util.List;
import java.util.WeakHashMap;

/** Drawing and small views for the side menu. */
final class MenuViews {
    static int ACCENT = 0xFF1F97F9;             // Theme: your accent
    static final int RED = 0xFFD32F2F, RED_DARK = 0xFFFF6B6B;
    static final int ACCENT_DARK_DEFAULT = 0xFF6CB8FF;
    static int ACCENT_DARK = ACCENT_DARK_DEFAULT;   // the accent on a dark menu

    static int accent(boolean darkMenu) { return darkMenu ? ACCENT_DARK : ACCENT; }

    // row geometry, measured from MAUI's rows (defaults in dp until then)
    static float rowHeight = -1, iconCenterX = -1, labelLeft = -1, labelSize = -1;
    static int textColor = 0xFF616161;

    static float dp(View v) { return v.getResources().getDisplayMetrics().density; }
    /** dp for drawing inside a round footer button: smaller when the button is below 48dp. */
    static float scaledDp(View v) {
        float dp = dp(v), side = Math.min(v.getWidth(), v.getHeight());
        return side <= 0 ? dp : dp * Math.min(1f, side / (48f * dp));
    }

    /** Light haptic tick (respects the system's touch feedback setting). */
    static void tick(View v) {
        v.performHapticFeedback(android.os.Build.VERSION.SDK_INT >= 34
            ? android.view.HapticFeedbackConstants.SEGMENT_TICK : android.view.HapticFeedbackConstants.CLOCK_TICK);
    }

    static int withAlpha(int color, float a) {
        return (Math.round(Color.alpha(color) * a) << 24) | (color & 0xFFFFFF);
    }

    static boolean isDark(int text) {
        return (0.299 * Color.red(text) + 0.587 * Color.green(text) + 0.114 * Color.blue(text)) / 255.0 > 0.5;
    }

    /** The pill shape: flat against the left edge, round on the right. */
    static void pill(Path p, Rect b, float dp) {
        RectF r = new RectF(b.left, b.top + 3 * dp, b.right - 10 * dp, b.bottom - 3 * dp);
        float rad = r.height() / 2;
        float[] radii = new float[8];
        radii[2] = radii[3] = radii[4] = radii[5] = rad;
        p.reset();
        p.addRoundRect(r, radii, Path.Direction.CW);
    }

    /** Pressed effect of the list rows: a ripple in the pill shape. */
    static Drawable selector(ListView lv) {
        final float dp = dp(lv);
        Drawable mask = new Shape() {
            final Path p = new Path();
            final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override public void draw(Canvas c) { paint.setColor(Color.BLACK); pill(p, getBounds(), dp); c.drawPath(p, paint); }
        };
        return new RippleDrawable(ColorStateList.valueOf(withAlpha(ACCENT, 0.15f)), null, mask);
    }

    /** Remember where MAUI puts the icon and the label in a row. */
    static void measureRow(View row) {
        if (row.getHeight() <= 0) return;
        TextView label = Sidebar.labelView(row), icon = iconView(row);
        if (label == null) return;
        rowHeight = row.getHeight();
        labelLeft = offsetIn(label, row);
        labelSize = label.getTextSize();
        // textColor: MenuAdapter.normalTextColor() (the most common row colour; one row may be MAUI's selected one)
        if (icon != null) iconCenterX = offsetIn(icon, row) + icon.getWidth() / 2f;
    }

    static float offsetIn(View v, View ancestor) {
        float x = 0;
        for (View c = v; c != null && c != ancestor; c = c.getParent() instanceof View ? (View) c.getParent() : null) x += c.getLeft();
        return x;
    }

    /** The icon of a row: a visible one-glyph TextView (not the badge). */
    static TextView iconView(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            return t != null && t.length() >= 1 && t.length() <= 2 && !TextUtils.isDigitsOnly(t) ? (TextView) v : null;
        }
        if (!(v instanceof ViewGroup) || v.getClass().getName().contains("FrameRenderer")) return null;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            TextView r = iconView(g.getChildAt(i));
            if (r != null) return r;
        }
        return null;
    }

    private abstract static class Shape extends Drawable {
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ------------------------------------------------------------------ rows

    /**
     * Foreground of a menu row: the count badge (a blue pill) and, in edit mode, the
     * hide (eye-slash) / show (eye) button.
     */
    static final class RowDecor extends Shape {
        private final float dp;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path eye = new Path();
        private final RectF pillRect = new RectF();
        private boolean selected, hidden, dark, editing;
        private int text;
        private String badge;
        private float edit;                       // 0..1: eye button fading in/out
        private android.animation.ValueAnimator anim;

        RowDecor(float density) {
            dp = density;
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            textPaint.setTextAlign(Paint.Align.CENTER);
        }

        void set(boolean selected, boolean hidden, int text, boolean dark, boolean editing, String badge) {
            boolean same = selected == this.selected && hidden == this.hidden && text == this.text && dark == this.dark
                && java.util.Objects.equals(badge, this.badge);
            this.selected = selected; this.hidden = hidden; this.text = text; this.dark = dark; this.badge = badge;
            if (editing != this.editing) {
                this.editing = editing;
                if (anim != null) anim.cancel();
                anim = android.animation.ValueAnimator.ofFloat(edit, editing ? 1 : 0);
                anim.setDuration(180);
                anim.addUpdateListener(a -> { edit = (float) a.getAnimatedValue(); invalidateSelf(); });
                anim.start();
            } else if (!same) {
                invalidateSelf();
            }
        }

        /** Width of the tap area for the button at the right end of a row. */
        static float buttonZone(float dp) { return 52 * dp; }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float cy = b.centerY();
            if (edit > 0) {
                drawEye(c, eye, paint, b.right - 30 * dp, cy, 20 * dp, withAlpha(text, (hidden ? 0.75f : 0.45f) * edit), !hidden, dp);
            }
            if (badge != null && !badge.isEmpty()) {
                textPaint.setTextSize(12 * dp);
                float tw = textPaint.measureText(badge), h = 20 * dp, w = Math.max(h, tw + 13 * dp);
                float right = b.right - 18 * dp - 34 * dp * edit;
                pillRect.set(right - w, cy - h / 2, right, cy + h / 2);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(accent(dark));
                c.drawRoundRect(pillRect, h / 2, h / 2, paint);
                textPaint.setColor(dark ? 0xFF0B1A2A : Color.WHITE);
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                c.drawText(badge, pillRect.centerX(), cy - (fm.ascent + fm.descent) / 2, textPaint);
            }
        }
    }

    /** MAUI's count badge in a row (a Frame with a number): hide it, return its text. */
    static String takeBadge(View row) {
        View frame = findFrame(row);
        if (frame == null) return null;
        TextView t = firstText(frame);
        String s = t == null || frame.getVisibility() != View.VISIBLE || t.getVisibility() != View.VISIBLE
            ? null : t.getText().toString().trim();
        if (frame.getAlpha() != 0f) frame.setAlpha(0f);
        return s == null || s.isEmpty() || "0".equals(s) ? null : s;
    }

    private static View findFrame(View v) {
        if (v.getClass().getName().contains("FrameRenderer")) return v;
        if (!(v instanceof ViewGroup)) return null;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            View r = findFrame(g.getChildAt(i));
            if (r != null) return r;
        }
        return null;
    }

    private static TextView firstText(View v) {
        if (v instanceof TextView) return (TextView) v;
        if (!(v instanceof ViewGroup)) return null;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            TextView r = firstText(g.getChildAt(i));
            if (r != null) return r;
        }
        return null;
    }

    /** Footer: pencil (edit the menu) / check mark while editing. */
    static final class EditButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path p = new Path();
        private boolean on;

        EditButton(Context c) { super(c); setContentDescription("Menu aanpassen"); }

        void setOn(boolean on) {
            this.on = on;
            setContentDescription(on ? "Klaar met aanpassen" : "Menu aanpassen");
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float dp = scaledDp(this), cx = getWidth() / 2f, cy = getHeight() / 2f;
            boolean darkMenu = isDark(textColor);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            if (on) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(accent(darkMenu));
                c.drawCircle(cx, cy, 15 * dp, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2.2f * dp);
                paint.setColor(darkMenu ? 0xFF0B1A2A : Color.WHITE);
                p.reset();
                p.moveTo(cx - 6 * dp, cy + 0.5f * dp);
                p.lineTo(cx - 1.5f * dp, cy + 5 * dp);
                p.lineTo(cx + 6.5f * dp, cy - 4.5f * dp);
                c.drawPath(p, paint);
                return;
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.8f * dp);
            paint.setColor(textColor);
            // pencil, pointing to the bottom left
            c.save();
            c.rotate(45, cx, cy);
            float w = 3.4f * dp, top = cy - 9 * dp, bottom = cy + 5 * dp;
            p.reset();
            p.moveTo(cx - w, top + 2 * dp);
            p.lineTo(cx - w, bottom);
            p.lineTo(cx, bottom + 4.5f * dp);
            p.lineTo(cx + w, bottom);
            p.lineTo(cx + w, top + 2 * dp);
            p.quadTo(cx + w, top, cx, top);
            p.quadTo(cx - w, top, cx - w, top + 2 * dp);
            p.close();
            c.drawPath(p, paint);
            c.drawLine(cx - w, top + 4.5f * dp, cx + w, top + 4.5f * dp, paint);
            c.restore();
        }
    }

    /** Eye (show) or crossed-out eye (hide), size s, centred on (cx, cy). */
    static void drawEye(Canvas c, Path p, Paint paint, float cx, float cy, float s, int color, boolean slash, float dp) {
        float k = s / 24f, x = cx - s / 2, y = cy - s / 2;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.7f * dp);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        p.reset();
        p.moveTo(x + 2 * k, y + 12 * k);
        p.cubicTo(x + 5 * k, y + 6 * k, x + 8.5f * k, y + 4.5f * k, x + 12 * k, y + 4.5f * k);
        p.cubicTo(x + 15.5f * k, y + 4.5f * k, x + 19 * k, y + 6 * k, x + 22 * k, y + 12 * k);
        p.cubicTo(x + 19 * k, y + 18 * k, x + 15.5f * k, y + 19.5f * k, x + 12 * k, y + 19.5f * k);
        p.cubicTo(x + 8.5f * k, y + 19.5f * k, x + 5 * k, y + 18 * k, x + 2 * k, y + 12 * k);
        p.close();
        c.drawPath(p, paint);
        c.drawCircle(x + 12 * k, y + 12 * k, 3.2f * k, paint);
        if (slash) c.drawLine(x + 4 * k, y + 3 * k, x + 20 * k, y + 21 * k, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /** Thema button: Systeem (half-filled circle) / Licht (sun) / Donker (moon). */
    static final class ThemeButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path a = new Path(), b = new Path();
        private int mode = -1, prev = -1, color = textColor;
        private float t = 1;          // 0..1: prev turns out, mode turns in

        ThemeButton(Context c) { super(c); setContentDescription("Thema"); }

        void set(int mode, int color, boolean animate) {
            if (color != this.color) { this.color = color; invalidate(); }
            if (mode == this.mode) return;
            prev = animate ? this.mode : -1;
            this.mode = mode;
            setContentDescription("Thema: " + ThemeMode.NAMES[mode]);
            if (prev < 0) { t = 1; invalidate(); return; }
            android.animation.ValueAnimator an = android.animation.ValueAnimator.ofFloat(0, 1);
            an.setDuration(240);
            an.setInterpolator(new android.view.animation.DecelerateInterpolator());
            an.addUpdateListener(v -> { t = (float) v.getAnimatedValue(); invalidate(); });
            an.start();
        }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            if (prev >= 0 && t < 1) icon(c, prev, cx, cy, 90 * t, 1 - t);
            if (mode >= 0) icon(c, mode, cx, cy, prev >= 0 ? -90 * (1 - t) : 0, prev >= 0 ? t : 1);
        }

        private void icon(Canvas c, int m, float cx, float cy, float rot, float alpha) {
            float dp = scaledDp(this);
            c.save();
            c.rotate(rot, cx, cy);
            paint.setColor(withAlpha(color, alpha));
            paint.setStrokeWidth(1.8f * dp);
            paint.setStrokeCap(Paint.Cap.ROUND);
            if (m == ThemeMode.LIGHT) {
                paint.setStyle(Paint.Style.STROKE);
                c.drawCircle(cx, cy, 4.6f * dp, paint);
                for (int i = 0; i < 8; i++) {
                    double ang = i * Math.PI / 4;
                    float s = (float) Math.sin(ang), co = (float) Math.cos(ang);
                    c.drawLine(cx + co * 7.6f * dp, cy + s * 7.6f * dp, cx + co * 9.8f * dp, cy + s * 9.8f * dp, paint);
                }
            } else if (m == ThemeMode.DARK) {
                paint.setStyle(Paint.Style.FILL);
                a.reset(); b.reset();
                a.addCircle(cx, cy, 8.5f * dp, Path.Direction.CW);
                b.addCircle(cx + 5 * dp, cy - 4.2f * dp, 7.2f * dp, Path.Direction.CW);
                a.op(b, Path.Op.DIFFERENCE);
                c.rotate(-10, cx, cy);
                c.drawPath(a, paint);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                c.drawCircle(cx, cy, 8.5f * dp, paint);
                paint.setStyle(Paint.Style.FILL);
                c.drawArc(new RectF(cx - 8.5f * dp, cy - 8.5f * dp, cx + 8.5f * dp, cy + 8.5f * dp), -90, 180, true, paint);
            }
            c.restore();
        }
    }

    /** "Verborgen (n)": opens/closes the hidden items below it. */
    static final class HiddenRow extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path chevron = new Path();
        private String text = "";
        private float turn;           // 0 = closed (pointing down), 1 = open (pointing up)
        private boolean open;

        HiddenRow(Context c) { super(c); }

        void set(int count, boolean open) {
            String t = "Verborgen (" + count + ")";
            if (!t.equals(text)) { text = t; invalidate(); }
            if (open != this.open) {
                this.open = open;
                android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(turn, open ? 1 : 0);
                a.setDuration(200);
                a.addUpdateListener(an -> { turn = (float) an.getAnimatedValue(); invalidate(); });
                a.start();
            }
        }

        void setOpenNow(boolean open) { this.open = open; turn = open ? 1 : 0; invalidate(); }

        @Override protected void onMeasure(int w, int h) {
            float dp = dp(this);
            setMeasuredDimension(MeasureSpec.getSize(w), Math.round(rowHeight > 0 ? rowHeight : 52 * dp));
        }

        @Override protected void onDraw(Canvas c) {
            float dp = dp(this);
            boolean night = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            int ink = night || isDark(textColor) ? 0xFFB4B4BC : withAlpha(textColor, 0.6f);
            float cx = iconCenterX > 0 ? iconCenterX : 30 * dp, cy = getHeight() / 2f, s = 5 * dp;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2 * dp);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(ink);
            c.save();
            c.rotate(180 * turn, cx, cy);
            chevron.reset();
            chevron.moveTo(cx - s, cy - s / 2);
            chevron.lineTo(cx, cy + s / 2);
            chevron.lineTo(cx + s, cy - s / 2);
            c.drawPath(chevron, paint);
            c.restore();
            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(labelSize > 0 ? labelSize * 0.9f : 16 * getResources().getDisplayMetrics().scaledDensity);
            Paint.FontMetrics fm = paint.getFontMetrics();
            c.drawText(text, labelLeft > 0 ? labelLeft : 77 * dp, cy - (fm.ascent + fm.descent) / 2, paint);
        }
    }

    /**
     * A menu row of our own (Opdrachten, Activiteiten): an icon and a label where the app's
     * rows have theirs, in their font, size and colour (copied from one of the app's rows).
     */
    static final class ExtraRow extends ViewGroup {
        final String label;
        final TextView icon, text;

        ExtraRow(Context c, String label, String glyph) {
            super(c);
            this.label = label;
            icon = new TextView(c);
            icon.setText(glyph);
            icon.setIncludeFontPadding(false);
            icon.setGravity(android.view.Gravity.CENTER);
            text = new TextView(c);
            text.setText(label);
            text.setSingleLine(true);
            text.setIncludeFontPadding(false);
            addView(icon);
            addView(text);
        }

        /** Take the looks of one of the app's rows (its icon and label). */
        void styleFrom(TextView appIcon, TextView appLabel, Typeface fallbackIcon) {
            if (appLabel != null) {
                text.setTypeface(appLabel.getTypeface());
                text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, appLabel.getTextSize());
                text.setTextColor(TextTint.original(appLabel));
            } else {
                text.setTextSize(16);
                text.setTextColor(textColor);
            }
            if (appIcon != null) {
                icon.setTypeface(fallbackIcon);              // the app's rows can use its own icon font (ico.ttf), which lacks our glyphs
                icon.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, appIcon.getTextSize());
                icon.setTextColor(appIcon.getCurrentTextColor());
            } else {
                icon.setTypeface(fallbackIcon);
                icon.setTextSize(18);
                icon.setTextColor(withAlpha(textColor, 0.8f));
            }
        }

        @Override protected void onMeasure(int w, int h) {
            float dp = dp(this);
            int width = MeasureSpec.getSize(w);
            int height = Math.round(rowHeight > 0 ? rowHeight : 52 * dp);
            int un = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            icon.measure(un, un);
            int left = Math.round(labelLeft > 0 ? labelLeft : 77 * dp);
            text.measure(MeasureSpec.makeMeasureSpec(Math.max(0, width - left - Math.round(80 * dp)), MeasureSpec.AT_MOST), un);
            setMeasuredDimension(width, height);
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            float dp = dp(this);
            int h = b - t;
            float cx = iconCenterX > 0 ? iconCenterX : 30 * dp;
            int iw = icon.getMeasuredWidth(), ih = icon.getMeasuredHeight();
            icon.layout(Math.round(cx - iw / 2f), (h - ih) / 2, Math.round(cx - iw / 2f) + iw, (h - ih) / 2 + ih);
            int left = Math.round(labelLeft > 0 ? labelLeft : 77 * dp);
            int tw = text.getMeasuredWidth(), th = text.getMeasuredHeight();
            text.layout(left, (h - th) / 2, left + tw, (h - th) / 2 + th);
        }
    }

    /**
     * The current page: a short accent bar against the left edge of its row. When the
     * current page changes it slides from the old row to the new one; otherwise it
     * follows its row (scrolling, rows sliding after hide/show).
     */
    static final class AccentBar extends Shape {
        private final MenuAdapter ma;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private float y = Float.NaN, h, alpha;          // what is drawn
        private float fromY = Float.NaN, fromH, k = 1;  // slide: from there, k = progress
        private android.animation.ValueAnimator anim;
        private int color;

        AccentBar(MenuAdapter ma) { this.ma = ma; }

        /** The current page changed: slide over from where the bar is now. */
        void slide() {
            fromY = alpha > 0 ? y : Float.NaN;
            fromH = h;
            if (anim != null) anim.cancel();
            anim = android.animation.ValueAnimator.ofFloat(0, 1);
            anim.setDuration(300);
            anim.setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f));
            anim.addUpdateListener(a -> { k = (float) a.getAnimatedValue(); track(); });
            k = 0;
            anim.start();
        }

        /** Called before every frame; only redraws when the bar moved. */
        void track() {
            View row = ma.currentRow();
            float ny = y, nh = h, na;
            if (row == null) {
                na = 0;
            } else {
                float ty = row.getTop() + row.getTranslationY(), th = row.getHeight();
                if (k < 1 && !Float.isNaN(fromY)) { ny = fromY + (ty - fromY) * k; nh = fromH + (th - fromH) * k; na = 1; }
                else { ny = ty; nh = th; na = k < 1 ? k : 1; }
            }
            int c = accent(isDark(textColor));
            if (ny != y || nh != h || na != alpha || c != color) {
                y = ny; h = nh; alpha = na; color = c;
                invalidateSelf();
            }
        }

        @Override public void draw(Canvas c) {
            if (alpha <= 0 || Float.isNaN(y)) return;
            float dp = dp(ma.lv), barH = Math.max(20 * dp, h * 0.5f), w = 4 * dp, top = y + (h - barH) / 2;
            float[] r = { 0, 0, w / 2, w / 2, w / 2, w / 2, 0, 0 };
            path.reset();
            path.addRoundRect(new RectF(0, top, w, top + barH), r, Path.Direction.CW);
            paint.setColor(withAlpha(color, alpha));
            c.drawPath(path, paint);
        }
    }

    /**
     * Lines between the groups of the list (main | reference | account | hidden),
     * full width, drawn over the list and following the rows while they slide.
     */
    static final class Dividers extends Shape {
        private final MenuAdapter ma;
        private final Paint paint = new Paint();
        private float[] ys = new float[0];
        private float[] th = new float[0];
        private int color;

        Dividers(MenuAdapter ma) { this.ma = ma; }

        /** Called before every frame; only redraws when a line moved. */
        void track() {
            ListView lv = ma.lv;
            int[] at = ma.boundaries;
            float dp = dp(lv);
            float[] ny = new float[at.length], nt = new float[at.length];
            int h = lv.getHeaderViewsCount(), first = lv.getFirstVisiblePosition();
            for (int k = 0; k < at.length; k++) {
                ny[k] = Float.NaN;
                nt[k] = dp;
                for (int i = 0; i < lv.getChildCount(); i++) {
                    int p = first + i - h;
                    View v = lv.getChildAt(i);
                    if (p == at[k]) { ny[k] = v.getTop() + v.getTranslationY(); break; }
                    if (p == at[k] - 1) ny[k] = v.getBottom() + v.getTranslationY();
                }
            }
            int c = withAlpha(textColor, 0.2f);
            if (!Arrays.equals(ny, ys) || !Arrays.equals(nt, th) || c != color) {
                ys = ny; th = nt; color = c;
                invalidateSelf();
            }
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            for (int k = 0; k < ys.length; k++) {
                if (Float.isNaN(ys[k])) continue;
                paint.setColor(color);
                canvas.drawRect(b.left, ys[k] - th[k] / 2, b.right, ys[k] + th[k] / 2, paint);
            }
        }
    }

    // ------------------------------------------------------------------ footer

    /** Bottom of the menu: Uitloggen (red) on the left, Thema's and Over deze app as icons. */
    static final class FooterBar extends LinearLayout {
        final TextView logout;
        final ThemeButton themes;
        final EditButton edit;
        final TextView about;
        final TextView feedback;
        private final Paint line = new Paint();

        FooterBar(Context c) {
            super(c);
            float dp = c.getResources().getDisplayMetrics().density;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setWillNotDraw(false);
            logout = new TextView(c);
            logout.setGravity(Gravity.CENTER_VERTICAL);
            logout.setPadding(Math.round(16 * dp), 0, Math.round(20 * dp), 0);
            logout.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            logout.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            logout.setSingleLine(true);
            logout.setBackground(roundRipple(c, false));
            addView(logout, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            View gap = new View(c);
            addView(gap, new LayoutParams(0, 1, 1f));
            feedback = iconButton(c, dp);
            feedback.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            feedback.setContentDescription("Feedback");
            try { feedback.setTypeface(Typeface.createFromAsset(c.getAssets(), "fa-solid-900.ttf")); } catch (Throwable ignored) { }
            feedback.setText("\uf4ad");                                     // comment-dots
            addView(feedback, new LayoutParams(Math.round(48 * dp), Math.round(48 * dp)));
            edit = new EditButton(c);
            edit.setBackground(roundRipple(c, true));
            addView(edit, new LayoutParams(Math.round(48 * dp), Math.round(48 * dp)));
            themes = new ThemeButton(c);
            themes.setBackground(roundRipple(c, true));
            about = iconButton(c, dp);
            addView(themes, new LayoutParams(Math.round(48 * dp), Math.round(48 * dp)));
            LayoutParams lp = new LayoutParams(Math.round(48 * dp), Math.round(48 * dp));
            lp.rightMargin = Math.round(10 * dp);
            addView(about, lp);
        }

        static int height(Context c) { return Math.round(60 * c.getResources().getDisplayMetrics().density); }

        // With a big font or display size the row can get wider than the sidebar: then "Uitloggen" shows
        // only its icon, and if that's still too wide the round buttons shrink (all the same size).
        // Icon glyphs are sized from the button, not from the font size, so they always fit their circle.
        private CharSequence logoutFull, logoutIcon;
        private boolean compact;
        private int btn = -1;

        @Override protected void onMeasure(int wSpec, int hSpec) {
            int avail = MeasureSpec.getSize(wSpec);
            if (MeasureSpec.getMode(wSpec) != MeasureSpec.UNSPECIFIED && avail > 0) fit(avail);
            super.onMeasure(wSpec, hSpec);
        }

        private void fit(int avail) {
            float dp = getResources().getDisplayMetrics().density;
            int full = Math.round(48 * dp), margin = Math.round(10 * dp), min = Math.round(30 * dp);
            View[] icons = { feedback, edit, themes, about };
            int n = 0;
            for (View v : icons) if (v.getVisibility() != GONE) n++;
            boolean wantCompact = false;
            if (logout.getVisibility() != GONE && logoutFull != null) {
                setLogoutText(logoutFull);
                logout.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(full, MeasureSpec.AT_MOST));
                wantCompact = logout.getMeasuredWidth() + n * full + margin > avail && logoutIcon != null;
                if (wantCompact) setLogoutText(logoutIcon);
            }
            compact = wantCompact;
            int lw = 0;
            if (logout.getVisibility() != GONE) {
                logout.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(full, MeasureSpec.AT_MOST));
                lw = logout.getMeasuredWidth();
            }
            int size = n == 0 ? full : Math.max(min, Math.min(full, (avail - margin - lw) / n));
            if (size != btn) {
                btn = size;
                for (View v : icons) {
                    ViewGroup.LayoutParams lp = v.getLayoutParams();
                    if (lp != null) { lp.width = size; lp.height = size; }
                }
                feedback.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * 0.375f);    // 18 of 48
                about.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * 0.42f);        // 20 of 48
            }
        }

        private void setLogoutText(CharSequence t) {
            if (logout.getText() != t) logout.setText(t);
            logout.setPadding(Math.round((t == logoutIcon ? 14 : 16) * getResources().getDisplayMetrics().density), 0,
                    Math.round((t == logoutIcon ? 14 : 20) * getResources().getDisplayMetrics().density), 0);
        }

        private static TextView iconButton(Context c, float dp) {
            TextView t = new TextView(c);
            t.setGravity(Gravity.CENTER);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            t.setBackground(roundRipple(c, true));
            return t;
        }

        private static Drawable roundRipple(Context c, boolean circle) {
            final float dp = c.getResources().getDisplayMetrics().density;
            Drawable mask = new Shape() {
                final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override public void draw(Canvas cv) {
                    p.setColor(Color.BLACK);
                    Rect b = getBounds();
                    float r = circle ? Math.min(b.width(), b.height()) / 2f : 24 * dp;
                    RectF rf = circle ? new RectF(b.centerX() - r, b.centerY() - r, b.centerX() + r, b.centerY() + r)
                                      : new RectF(b.left + 4 * dp, b.top + 6 * dp, b.right, b.bottom - 6 * dp);
                    cv.drawRoundRect(rf, r, r, p);
                }
            };
            return new RippleDrawable(ColorStateList.valueOf(0x22000000), null, mask);
        }

        /** Copy icon glyph and font from MAUI's row for that item (null: hide). */
        void bind(TextView target, View row, String label, boolean withText, int color) {
            if (row == null && label == null) { target.setVisibility(GONE); return; }
            target.setVisibility(VISIBLE);
            target.setContentDescription(label);
            TextView icon = iconView(row);
            CharSequence glyph = icon != null ? icon.getText() : null;
            if (withText) {
                android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
                android.text.SpannableStringBuilder only = null;
                if (glyph != null) {
                    sb.append(glyph);
                    sb.setSpan(new FontSpan(icon.getTypeface(), icon.getTextSize() * 0.9f), 0, sb.length(), 0);
                    only = new android.text.SpannableStringBuilder(sb);
                    sb.append("   ");
                }
                sb.append(label);
                if (target == logout) {                // fit() picks one of the two
                    logoutFull = sb;
                    logoutIcon = only;
                    setLogoutText(compact && only != null ? only : sb);
                    requestLayout();
                } else {
                    target.setText(sb);
                }
            } else if (glyph != null) {
                target.setText(glyph);
                target.setTypeface(icon.getTypeface());
            } else {
                target.setText(label.substring(0, 1));
            }
            target.setTextColor(color);
        }

        @Override protected void onDraw(Canvas c) {
            line.setColor(withAlpha(textColor, 0.14f));
            c.drawRect(0, 0, getWidth(), Math.max(1, getResources().getDisplayMetrics().density), line);
        }
    }

    /** Font + size for the icon glyph inside "Uitloggen". */
    static final class FontSpan extends android.text.style.MetricAffectingSpan {
        private final Typeface tf;
        private final float size;
        FontSpan(Typeface tf, float size) { this.tf = tf; this.size = size; }
        @Override public void updateMeasureState(android.text.TextPaint p) { apply(p); }
        @Override public void updateDrawState(android.text.TextPaint p) { apply(p); }
        private void apply(android.text.TextPaint p) { if (tf != null) p.setTypeface(tf); if (size > 0) p.setTextSize(size); }
    }

    // ------------------------------------------------------------------ text colours

    /** Selected item: label and icon in another colour; restores MAUI's colours after. */
    static final class TextTint {
        private static final WeakHashMap<TextView, ColorStateList> orig = new WeakHashMap<>();
        private static final WeakHashMap<TextView, Typeface> origFace = new WeakHashMap<>();

        /** The selected item's label in bold (MAUI's own typeface restored after). */
        static void bold(TextView tv, boolean on) {
            if (tv == null) return;
            if (on) {
                if (!origFace.containsKey(tv)) origFace.put(tv, tv.getTypeface());
                Typeface bold = Typeface.create(origFace.get(tv), Typeface.BOLD);
                if (tv.getTypeface() != bold) tv.setTypeface(bold);
            } else if (origFace.containsKey(tv)) {
                tv.setTypeface(origFace.remove(tv));
            }
        }

        static int original(TextView tv) {
            ColorStateList c = orig.get(tv);
            return (c != null ? c : tv.getTextColors()).getDefaultColor();
        }

        static void apply(View row, int color, boolean on) {
            java.util.ArrayList<TextView> tvs = new java.util.ArrayList<>();
            cellTexts(row, tvs);
            for (TextView tv : tvs) {
                if (on) {
                    if (!orig.containsKey(tv)) orig.put(tv, tv.getTextColors());
                    if (tv.getCurrentTextColor() != color) tv.setTextColor(color);
                } else {
                    ColorStateList c = orig.remove(tv);
                    if (c != null) tv.setTextColor(c);
                }
            }
        }

        /** Label and icon TextViews of a row (not the badge, which sits in its own frame). */
        private static void cellTexts(View v, List<TextView> out) {
            if (v instanceof TextView) { out.add((TextView) v); return; }
            if (!(v instanceof ViewGroup)) return;
            if (v.getClass().getName().contains("FrameRenderer")) return;
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) cellTexts(g.getChildAt(i), out);
        }
    }

    private MenuViews() { }
}

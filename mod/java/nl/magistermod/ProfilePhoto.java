package nl.magistermod;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Your photo in the side menu: a tap enlarges it, with a switch under it to hide it. Hidden, a drawn person in
 * your colour takes its place (Settings "hidePhoto").
 */
final class ProfilePhoto {
    private static final String KEY = "hidePhoto";

    static boolean hidden(Context c) { return Store.read(c, Store.SETTINGS).optBoolean(KEY, false); }

    /** After the menu's header was laid out. */
    static void attach(View avatar) {
        cover(avatar);
        if (avatar.hasOnClickListeners() && avatar.getContentDescription() != null) return;
        avatar.setContentDescription("Profielfoto vergroten");
        avatar.setOnClickListener(ProfilePhoto::open);
    }

    private static int coveredFor = -1;

    private static void cover(View avatar) {
        boolean hide = hidden(avatar.getContext());
        Drawable now = avatar.getForeground();
        if (!hide) { if (now instanceof Person) avatar.setForeground(null); return; }
        if (now instanceof Person && coveredFor == Theme.version && ((Person) now).dark == dark(avatar.getContext())) return;
        coveredFor = Theme.version;
        avatar.setForeground(new Person(dark(avatar.getContext()), true));
    }

    private static boolean dark(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    // ---------------------------------------------------------------- the large one

    private static void open(View avatar) {
        Activity a = BackHandler.activityOf(avatar.getContext());
        if (a == null) return;
        boolean dark = dark(a);
        float dp = a.getResources().getDisplayMetrics().density;
        int bg = dark ? 0xFF24262B : Color.WHITE, text = dark ? 0xFFF1F3F5 : 0xFF1B1D21;
        View decor = a.getWindow().getDecorView();
        int side = Math.min(decor.getWidth(), decor.getHeight()) * 2 / 3;

        FrameLayout screen = new FrameLayout(a);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(bg);
        card.setClickable(true);                                  // (a tap beside it closes)
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), 20 * dp); }
        });
        FrameLayout square = new FrameLayout(a);
        ImageView pic = new ImageView(a) {
            /** Filling the square; of an upright photo the top stays (the head). */
            private void fit() {
                Drawable d = getDrawable();
                if (d == null || d.getIntrinsicWidth() <= 0 || getWidth() == 0) return;
                float w = d.getIntrinsicWidth(), h = d.getIntrinsicHeight(), k = Math.max(getWidth() / w, getHeight() / h);
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setScale(k, k);
                m.postTranslate((getWidth() - w * k) / 2, 0);
                setImageMatrix(m);
            }
            @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); fit(); }
            @Override public void setImageDrawable(Drawable d) { super.setImageDrawable(d); fit(); }
        };
        pic.setScaleType(ImageView.ScaleType.MATRIX);
        View person = new View(a);
        person.setBackground(new Person(dark, false));
        square.addView(pic, new FrameLayout.LayoutParams(-1, -1));
        square.addView(person, new FrameLayout.LayoutParams(-1, -1));
        card.addView(square, new LinearLayout.LayoutParams(side, side));

        LinearLayout bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Math.round(16 * dp), Math.round(6 * dp), Math.round(12 * dp), Math.round(6 * dp));
        bar.setMinimumHeight(Math.round(52 * dp));
        TextView t = new TextView(a);
        t.setText("Foto verbergen");
        t.setTextColor(text);
        Scale.text(t, 15);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        Switch sw = new Switch(a);
        sw.setContentDescription("Foto verbergen");
        int acc = MenuViews.accent(dark);
        int[][] st = { { android.R.attr.state_checked }, { } };
        sw.setThumbTintList(new ColorStateList(st, new int[] { acc, dark ? 0xFFBDBDC2 : 0xFFFFFFFF }));
        sw.setTrackTintList(new ColorStateList(st, new int[] { MenuViews.withAlpha(acc, 0.45f), dark ? 0xFF55565C : 0xFFBDBDC2 }));
        sw.setChecked(hidden(a));
        bar.addView(sw);
        bar.setOnClickListener(v -> sw.toggle());
        card.addView(bar, new LinearLayout.LayoutParams(side, -2));
        screen.addView(card, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        Drawable small = picture(avatar);
        pic.setImageDrawable(small);
        person.setAlpha(sw.isChecked() || small == null ? 1f : 0f);
        sw.setOnCheckedChangeListener((s, on) -> {
            Store.putSetting(a, KEY, on);
            cover(avatar);
            person.animate().alpha(on || pic.getDrawable() == null ? 1f : 0f).setDuration(180).start();
        });
        sharper(a, small, pic);

        Dialog d = new Dialog(a, android.R.style.Theme_Translucent_NoTitleBar);
        d.setContentView(screen);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(-1, -1);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.55f);
            w.setWindowAnimations(0);
            // under the status bar too, or that turns black
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                WindowManager.LayoutParams at = w.getAttributes();
                at.layoutInDisplayCutoutMode = android.os.Build.VERSION.SDK_INT >= 30 ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(at);
            }
        }
        Rect from = new Rect();
        int[] pos = new int[2];
        avatar.getLocationOnScreen(pos);
        from.set(pos[0], pos[1], pos[0] + Math.round(avatar.getWidth() * avatar.getScaleX()), pos[1] + Math.round(avatar.getHeight() * avatar.getScaleY()));
        boolean[] closing = { false };
        Runnable close = () -> {
            if (closing[0]) return;
            closing[0] = true;
            grow(card, from, false, () -> { try { d.dismiss(); } catch (Throwable ignored) { } });
        };
        screen.setOnClickListener(v -> close.run());
        d.setOnKeyListener((x, code, e) -> {
            if (code != android.view.KeyEvent.KEYCODE_BACK) return false;
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) close.run();
            return true;
        });
        card.setAlpha(0f);
        d.show();
        card.post(() -> grow(card, from, true, null));
    }

    /** The card grows out of the small photo, or goes back to it. */
    private static void grow(View card, Rect from, boolean open, Runnable after) {
        int[] at = new int[2];
        card.setScaleX(1f); card.setScaleY(1f); card.setTranslationX(0); card.setTranslationY(0);
        card.getLocationOnScreen(at);
        float k = from.width() / (float) Math.max(1, card.getWidth()), dx = from.left - at[0], dy = from.top - at[1];
        card.setPivotX(0);
        card.setPivotY(0);
        ValueAnimator v = ValueAnimator.ofFloat(open ? 0f : 1f, open ? 1f : 0f);
        v.setDuration(open ? 260 : 190);
        v.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f));
        v.addUpdateListener(x -> {
            float f = (float) x.getAnimatedValue();
            card.setScaleX(k + (1 - k) * f);
            card.setScaleY(k + (1 - k) * f);
            card.setTranslationX(dx * (1 - f));
            card.setTranslationY(dy * (1 - f));
            card.setAlpha(Math.min(1f, f * 4));
        });
        if (after != null) v.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator an) { after.run(); }
        });
        v.start();
    }

    private static Drawable picture(View avatar) {
        ImageView iv = Sidebar.find(avatar, ImageView.class);
        Drawable d = iv == null ? null : iv.getDrawable();
        if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) return new BitmapDrawable(avatar.getResources(), ((BitmapDrawable) d).getBitmap());
        return d == null || d.getConstantState() == null ? null : d.getConstantState().newDrawable();
    }

    private static Bitmap large;
    private static String largeOf, askedFor;            // whose

    /** The menu's photo is small. The original comes from the server: once, when you look at it. */
    private static void sharper(Activity a, Drawable small, ImageView pic) {
        String who = String.valueOf(Accounts.chosenId(a));
        if (who.equals(largeOf) && large != null) { pic.setImageBitmap(large); return; }
        if (small == null || who.equals(askedFor)) return;      // no photo at all, or this is the largest there is
        askedFor = who;
        final Context app = a.getApplicationContext();
        final int have = small.getIntrinsicWidth();
        ExtraPage.IO.execute(() -> {
            try {
                Accounts.Session s = Accounts.fresh(app);
                if (s == null) return;
                byte[] b = s.bytes("/api/leerlingen/" + s.personId + "/foto", 8 << 20);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(b, 0, b.length, o);
                o.inSampleSize = 1;
                while (Math.min(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= 1000) o.inSampleSize *= 2;
                o.inJustDecodeBounds = false;
                Bitmap m = BitmapFactory.decodeByteArray(b, 0, b.length, o);
                Log.i("Rector", "photo " + have + " -> " + (m == null ? 0 : m.getWidth()));
                if (m == null || m.getWidth() <= have) return;
                pic.post(() -> { large = m; largeOf = who; pic.setImageBitmap(m); });
            } catch (Throwable t) {
                askedFor = null;
                Log.i("Rector", "photo: " + t.getMessage());
            }
        });
    }

    /** A person: a head and shoulders in your colour, on a circle (in the menu) or filling the square. */
    static final class Person extends Drawable {
        final boolean dark, round;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path body = new Path();

        Person(boolean dark, boolean round) {
            this.dark = dark;
            this.round = round;
            // drawn in a box of 178 x 199
            body.moveTo(18, 199);
            body.cubicTo(6, 199, 0, 189, 0, 178);
            body.cubicTo(0, 151, 17, 116, 31, 102);
            body.cubicTo(37, 97, 47, 97, 54, 102);
            body.cubicTo(65, 108, 76, 112, 88, 112);
            body.cubicTo(101, 112, 114, 107, 124, 101);
            body.cubicTo(131, 96, 141, 97, 147, 103);
            body.cubicTo(164, 121, 178, 151, 178, 178);
            body.cubicTo(178, 190, 171, 199, 160, 199);
            body.close();
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            int acc = MenuViews.accent(dark);
            p.setColor(Theme.mix(dark ? 0xFF1C1D21 : 0xFFFFFFFF, acc, dark ? 0.14f : 0.12f));
            if (round) c.drawCircle(b.exactCenterX(), b.exactCenterY(), Math.min(b.width(), b.height()) / 2f, p); else c.drawRect(b, p);
            float k = b.height() * (round ? 0.56f : 0.60f) / 199f;
            c.save();
            c.translate(b.exactCenterX() - 89 * k, b.exactCenterY() - 104 * k);
            c.scale(k, k);
            p.setColor(acc);
            c.drawCircle(89, 50, 50, p);
            c.drawPath(body, p);
            c.restore();
        }

        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private ProfilePhoto() { }
}

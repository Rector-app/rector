package nl.magistermod;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;

/**
 * Switching the theme makes the app restyle and re-lay out every view, which shakes
 * things around for a moment. Hide that: put a picture of the screen (old theme) over
 * the window, with a hole for the theme button so its icon can turn; switch; wait until
 * layout has calmed down; then let the new theme grow out of the button in a circle.
 */
final class ThemeFade {
    /** Ready = the app has the new theme and laid nothing out for QUIET ms (a web page needs a moment to
     *  draw: WEB). NOTHING: no change by then, so the theme was the same already. */
    private static final long QUIET = 40, WEB = 120, NOTHING = 220, MAX_WAIT = 1200, REVEAL_MS = 300;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Cover active;
    private static boolean capturing;
    /** Just before the new theme shows: the menu takes over its new colours. */
    static Runnable onReady;

    /** dark: what the change leads to, 1 / 0, or -1 when not known. */
    static void run(Activity a, View anchor, int dark, Runnable change) {
        if (active == null && a != null && dark >= 0 && ThemeMode.darkNow(a) == (dark == 1)) { change.run(); return; }   // looks the same
        if (active != null && !active.revealing) { active.changed(); change.run(); return; }
        if (active != null) active.remove();
        Window w = a == null ? null : a.getWindow();
        View decor = w == null ? null : w.getDecorView();
        if (capturing || decor == null || decor.getWidth() == 0 || decor.getHeight() == 0) { change.run(); return; }
        try {
            Bitmap bmp = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
            capturing = true;
            PixelCopy.request(w, bmp, result -> {
                capturing = false;
                if (result == PixelCopy.SUCCESS && decor.isAttachedToWindow()) {
                    active = new Cover(decor, bmp, anchor);
                } else {
                    bmp.recycle();
                }
                change.run();
                if (active != null) active.changed();
            }, main);
        } catch (Throwable t) {
            capturing = false;
            Log.w("Rector", "theme fade", t);
            change.run();
        }
    }

    private static final class Cover extends Drawable implements ViewTreeObserver.OnGlobalLayoutListener {
        private final View decor;
        private final Bitmap bmp;
        private final Path hole = new Path();
        private final float cx, cy, r0, rMax;
        private float r;
        private long changedAt, lastLayout, themedAt;
        private boolean wasDark;
        boolean revealing;

        Cover(View decor, Bitmap bmp, View anchor) {
            this.decor = decor;
            this.bmp = bmp;
            float dp = decor.getResources().getDisplayMetrics().density;
            int[] at = new int[2], d = new int[2];
            anchor.getLocationInWindow(at);
            decor.getLocationInWindow(d);
            cx = at[0] - d[0] + anchor.getWidth() / 2f;
            cy = at[1] - d[1] + anchor.getHeight() / 2f;
            r0 = r = Math.min(anchor.getWidth(), anchor.getHeight()) / 2f + 2 * dp;
            float w = decor.getWidth(), h = decor.getHeight();
            rMax = (float) Math.max(Math.max(Math.hypot(cx, cy), Math.hypot(w - cx, cy)),
                                    Math.max(Math.hypot(cx, h - cy), Math.hypot(w - cx, h - cy)));
            setBounds(0, 0, decor.getWidth(), decor.getHeight());
            wasDark = ThemeMode.darkNow(decor.getContext());
            decor.getOverlay().add(this);
            decor.getViewTreeObserver().addOnGlobalLayoutListener(this);
        }

        /** The theme was (re)set just now: wait for the app to settle again. */
        void changed() {
            changedAt = lastLayout = SystemClock.uptimeMillis();
            themedAt = 0;
            wasDark = ThemeMode.darkNow(decor.getContext());
            main.removeCallbacks(check);
            main.postDelayed(check, 16);
        }

        @Override public void onGlobalLayout() { lastLayout = SystemClock.uptimeMillis(); }

        private final Runnable check = this::check;

        private void check() {
            long now = SystemClock.uptimeMillis();
            if (themedAt == 0 && ThemeMode.darkNow(decor.getContext()) != wasDark) themedAt = lastLayout = now;
            boolean ready = themedAt == 0 ? now - changedAt > NOTHING
                : now - lastLayout >= QUIET && now - themedAt >= (BackHandler.visibleWebView() != null ? WEB : QUIET);
            if (!ready && now - changedAt < MAX_WAIT) { main.postDelayed(check, 16); return; }
            Log.i("Rector", "theme shown after " + (now - changedAt) + " ms (new theme at " + (themedAt == 0 ? -1 : themedAt - changedAt) + ")");
            reveal();
        }

        private void reveal() {
            if (onReady != null) try { onReady.run(); } catch (Throwable t) { Log.w("Rector", "theme", t); }
            revealing = true;
            decor.getViewTreeObserver().removeOnGlobalLayoutListener(this);
            ValueAnimator a = ValueAnimator.ofFloat(r0, rMax);
            a.setDuration(REVEAL_MS);
            a.setInterpolator(new DecelerateInterpolator(1.5f));
            a.addUpdateListener(v -> { r = (float) v.getAnimatedValue(); invalidateSelf(); });
            a.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator an) { remove(); }
            });
            a.start();
        }

        void remove() {
            main.removeCallbacks(check);
            decor.getViewTreeObserver().removeOnGlobalLayoutListener(this);
            decor.getOverlay().remove(this);
            if (active == this) active = null;
            main.post(bmp::recycle);
        }

        @Override public void draw(Canvas c) {
            if (bmp.isRecycled()) return;
            c.save();
            hole.reset();
            hole.addCircle(cx, cy, r, Path.Direction.CW);
            c.clipOutPath(hole);
            c.drawBitmap(bmp, 0, 0, null);
            c.restore();
        }

        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(ColorFilter cf) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private ThemeFade() { }
}

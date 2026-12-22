package nl.magistermod;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * PDFs (attachments, bronnen) in the app itself: the pages under each other, pinch to zoom,
 * with "Openen met…" and "Delen" for another app. Pages are drawn with Android's PdfRenderer
 * as they come into view (a small cache keeps memory in check).
 */
final class PdfViewer {
    private static final ExecutorService DRAW = Executors.newSingleThreadExecutor();

    static boolean isPdf(String type, String name) {
        return "application/pdf".equalsIgnoreCase(type) || (name != null && name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf"));
    }

    /** Show the pdf; false if it can't be opened here (then use another app). */
    static boolean show(Activity a, File f, String name, Uri shareUri) {
        final PdfRenderer r;
        final ParcelFileDescriptor fd;
        try {
            fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            r = new PdfRenderer(fd);
        } catch (Throwable t) {
            Log.i("Rector", "pdf: " + t);
            return false;
        }
        Context c = a;
        float dp = Scale.dp(c);
        boolean dark = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int bg = dark ? 0xFF000000 : 0xFFE4E6EA, bar = dark ? 0xFF15161A : 0xFFFFFFFF, text = dark ? 0xFFFFFFFF : 0xFF011423;
        Typeface fa = font(c, "fa-solid-900.ttf"), semi = font(c, "OpenSans-Semibold.ttf");
        Dialog d = new Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar);
        final int count = r.getPageCount();
        final int width = c.getResources().getDisplayMetrics().widthPixels;
        final Object lock = new Object();
        final LruCache<Integer, Bitmap> cache = new LruCache<Integer, Bitmap>(64 * 1024 * 1024) {
            @Override protected int sizeOf(Integer k, Bitmap b) { return b.getByteCount(); }
        };
        final boolean[] closed = { false };

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(bg);
        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(bar);
        top.setPadding(Math.round(4 * dp), Math.round(4 * dp), Math.round(4 * dp), Math.round(4 * dp));
        TextView close = icon(c, "\uf00d", fa, text, dp, "Sluiten");
        top.addView(close);
        TextView title = new TextView(c);
        title.setText(name);
        Scale.text(title, 16);
        title.setTypeface(semi);
        title.setTextColor(text);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        title.setPadding(Math.round(8 * dp), 0, Math.round(8 * dp), 0);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView share = icon(c, "\uf1e0", fa, text, dp, "Delen");
        TextView open = icon(c, "\uf35d", fa, text, dp, "Openen met een andere app");
        top.addView(share);
        top.addView(open);
        col.addView(top);
        TextView pageNo = new TextView(c);

        ListView list = new ListView(c);
        list.setDivider(new ColorDrawable(bg));
        list.setDividerHeight(Math.round(8 * dp));
        list.setSelector(new ColorDrawable(0));
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return count; }
            @Override public Object getItem(int i) { return i; }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View v, ViewGroup parent) {
                ImageView iv = v instanceof ImageView ? (ImageView) v : new ImageView(c);
                iv.setAdjustViewBounds(true);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setBackgroundColor(Color.WHITE);
                iv.setTag(i);
                Bitmap b = cache.get(i);
                if (b != null) { iv.setImageBitmap(b); iv.setMinimumHeight(0); return iv; }
                iv.setImageBitmap(null);
                iv.setMinimumHeight(Math.round(width * 1.41f));          // A4-ish until drawn
                DRAW.execute(() -> {
                    if (closed[0]) return;
                    Bitmap bm;
                    synchronized (lock) {
                        if (closed[0]) return;
                        try (PdfRenderer.Page p = r.openPage(i)) {
                            int w = Math.round(width * 1.5f), h = Math.round(w * (float) p.getHeight() / p.getWidth());
                            bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                            bm.eraseColor(Color.WHITE);
                            p.render(bm, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        } catch (Throwable t) { return; }
                    }
                    cache.put(i, bm);
                    iv.post(() -> { if (Integer.valueOf(i).equals(iv.getTag())) { iv.setImageBitmap(bm); iv.setMinimumHeight(0); } });
                });
                return iv;
            }
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) { }
            @Override public void onScroll(AbsListView v, int first, int vis, int total) { pageNo.setText((first + 1) + " / " + count); }
        });
        Zoom zoom = new Zoom(c, list);
        FrameLayout frame = new FrameLayout(c);
        frame.addView(zoom, new FrameLayout.LayoutParams(-1, -1));
        pageNo.setTextColor(Color.WHITE);
        Scale.text(pageNo, 12);
        pageNo.setPadding(Math.round(10 * dp), Math.round(4 * dp), Math.round(10 * dp), Math.round(4 * dp));
        android.graphics.drawable.GradientDrawable pg = new android.graphics.drawable.GradientDrawable();
        pg.setColor(0xAA000000);
        pg.setCornerRadius(12 * dp);
        pageNo.setBackground(pg);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        plp.bottomMargin = Math.round(24 * dp);
        frame.addView(pageNo, plp);
        col.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1f));
        d.setContentView(col);
        d.setOnDismissListener(x -> {
            closed[0] = true;
            DRAW.execute(() -> { synchronized (lock) { try { r.close(); fd.close(); } catch (Throwable ignored) { } } cache.evictAll(); });
        });
        close.setOnClickListener(v -> d.dismiss());
        share.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, shareUri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivity(Intent.createChooser(i, name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        });
        open.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(shareUri, "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try { a.startActivity(Intent.createChooser(i, name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); }
            catch (Throwable t) { android.widget.Toast.makeText(c, "Geen andere app voor pdf's", android.widget.Toast.LENGTH_SHORT).show(); }
        });
        Window w = d.getWindow();
        if (w != null) {
            w.setStatusBarColor(bar);
            if (!dark) {                          // dark icons on the white bar
                int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                w.getDecorView().setSystemUiVisibility(w.getDecorView().getSystemUiVisibility() | light);
            }
        }
        // Android 15 and up draw under the status bar and the navigation bar
        col.setBackgroundColor(bar);
        frame.setBackgroundColor(bg);
        col.setOnApplyWindowInsetsListener((v, in) -> {
            int l, t, r2, b;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = in.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                l = i.left; t = i.top; r2 = i.right; b = i.bottom;
            } else { l = in.getSystemWindowInsetLeft(); t = in.getSystemWindowInsetTop(); r2 = in.getSystemWindowInsetRight(); b = in.getSystemWindowInsetBottom(); }
            v.setPadding(l, t, r2, b);
            return in;
        });
        d.show();
        return true;
    }

    /** Pinch to zoom (1–4×) and pan the zoomed list; double tap: 2× or back. */
    private static final class Zoom extends FrameLayout {
        private final View child;
        private final ScaleGestureDetector scale;
        private final android.view.GestureDetector taps;
        private float s = 1f, tx, ty, lastX = Float.NaN, lastY = Float.NaN;

        Zoom(Context c, View child) {
            super(c);
            this.child = child;
            addView(child, new LayoutParams(-1, -1));
            scale = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector d) { setScale(s * d.getScaleFactor(), d.getFocusX(), d.getFocusY()); return true; }
            });
            taps = new android.view.GestureDetector(c, new android.view.GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDoubleTap(MotionEvent e) { setScale(s > 1.2f ? 1f : 2f, e.getX(), e.getY()); return true; }
            });
        }

        private void setScale(float ns, float fx, float fy) {
            ns = Math.max(1f, Math.min(4f, ns));
            // keep the focus point where it is
            float cx = (fx - tx) / s, cy = (fy - ty) / s;
            s = ns;
            tx = fx - cx * s;
            ty = fy - cy * s;
            clamp();
        }

        private void clamp() {
            float max = 0, min = getWidth() - getWidth() * s;
            tx = Math.max(min, Math.min(max, tx));
            child.setPivotX(0);
            child.setPivotY(0);
            ty = Math.max(getHeight() - getHeight() * s, Math.min(0, ty));
            child.setScaleX(s);
            child.setScaleY(s);
            child.setTranslationX(tx);
            child.setTranslationY(ty);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) { return e.getPointerCount() > 1; }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            scale.onTouchEvent(e);
            taps.onTouchEvent(e);
            if (s > 1f && e.getPointerCount() == 1) {               // pan while zoomed; up and down once the list itself is at its end
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: lastX = e.getX(); lastY = e.getY(); break;
                    case MotionEvent.ACTION_MOVE:
                        if (!Float.isNaN(lastX)) {
                            float dy = e.getY() - lastY;
                            tx += e.getX() - lastX;
                            if (!child.canScrollVertically(dy > 0 ? -1 : 1)) ty += dy;
                            clamp();
                        }
                        lastX = e.getX();
                        lastY = e.getY();
                        break;
                    default: lastX = Float.NaN;
                }
            }
            if (e.getPointerCount() > 1 || scale.isInProgress()) return true;
            return super.dispatchTouchEvent(e);
        }
    }

    private static TextView icon(Context c, String g, Typeface fa, int color, float dp, String desc) {
        TextView t = new TextView(c);
        t.setText(g);
        t.setTypeface(fa);
        Scale.text(t, 18);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setContentDescription(desc);
        t.setLayoutParams(new LinearLayout.LayoutParams(Math.round(48 * dp), Math.round(48 * dp)));
        t.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22888888), null, null));
        return t;
    }

    private static Typeface font(Context c, String asset) {
        try { return Typeface.createFromAsset(c.getAssets(), asset); } catch (Throwable t) { return Typeface.DEFAULT; }
    }

    private PdfViewer() { }
}

package io.github.rector_app.patcher;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;

import io.github.rector_app.engine.Art;

import java.io.ByteArrayOutputStream;

/** Rector's icon and splash with Android's Bitmap (the same drawing as tools/rector_icon.py). */
final class AndroidArt implements Art {
    private final Bitmap mark;

    AndroidArt(byte[] markPng) {
        mark = BitmapFactory.decodeByteArray(markPng, 0, markPng.length);
        if (mark == null) throw new IllegalArgumentException("art/mark.png unreadable");
    }

    @Override
    public byte[] render(Kind kind, int w, int h, byte[] original) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        double cap;
        switch (kind) {
            case BACKGROUND: c.drawColor(BLUE); return png(out);
            case FOREGROUND: cap = 0.31; break;
            case SPLASH: c.drawColor(BLUE); cap = 0.42; break;
            default: {   // LEGACY: the original's shape (alpha) filled blue
                Bitmap o = BitmapFactory.decodeByteArray(original, 0, original.length);
                if (o != null) {
                    c.drawBitmap(Bitmap.createScaledBitmap(o, w, h, true), 0, 0, null);
                    c.drawColor(BLUE, PorterDuff.Mode.SRC_IN);
                } else {
                    c.drawColor(BLUE);
                }
                cap = 0.40;
            }
        }
        int size = (int) Math.round(Math.min(w, h) * cap / MARK_CAP);
        Bitmap m = scale(mark, size);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_OVER));
        c.drawBitmap(m, (w - size) / 2f, (h - size) / 2f, p);
        return png(out);
    }

    /** Progressive halving keeps a small mark sharp (one big filtered step aliases). */
    private static Bitmap scale(Bitmap b, int size) {
        while (b.getWidth() / 2 >= size) b = Bitmap.createScaledBitmap(b, b.getWidth() / 2, b.getHeight() / 2, true);
        return Bitmap.createScaledBitmap(b, size, size, true);
    }

    private static byte[] png(Bitmap b) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, o);
        return o.toByteArray();
    }
}

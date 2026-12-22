package io.github.rector_app.cli;

import io.github.rector_app.engine.Art;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * The engine's {@link Art} for the PC: draws what tools/rector_icon.py draws, from the bundle's master
 * mark instead of the font. The mark is scaled with a Lanczos-3 filter in premultiplied alpha (what
 * PIL's LANCZOS resize does for RGBA), placed like rector_icon.py places it, and composited "over".
 * Only PNG decoding and encoding use java.awt/ImageIO; the pixel work is plain Java.
 */
final class AwtArt implements Art {
    /** Cap height of the R per kind, as a fraction of min(w, h) (see Art.Kind and rector_icon.py). */
    private static final double CAP_FOREGROUND = 0.31, CAP_SPLASH = 0.42, CAP_LEGACY = 0.40;

    /** The master mark, premultiplied, 4 floats (r, g, b, a) per pixel in 0..1. */
    private final float[] mark;
    private final int markSize;

    AwtArt(byte[] markPng) throws IOException {
        BufferedImage m = decode(markPng, "art/mark.png");
        if (m.getWidth() != m.getHeight() || m.getWidth() < 64)
            throw new IOException("art/mark.png must be a square master image, not " + m.getWidth() + "x" + m.getHeight());
        markSize = m.getWidth();
        mark = premultiplied(m);
    }

    @Override
    public byte[] render(Kind kind, int w, int h, byte[] original) throws IOException {
        if (w <= 0 || h <= 0 || (long) w * h > 16_000_000) throw new IOException("bad image size " + w + "x" + h);
        float[] out = new float[w * h * 4];
        switch (kind) {
            case BACKGROUND:
                fill(out, 1f);
                break;
            case FOREGROUND:
                drawMark(out, w, h, CAP_FOREGROUND);
                break;
            case SPLASH:
                fill(out, 1f);
                drawMark(out, w, h, CAP_SPLASH);
                break;
            case LEGACY: {
                // the original's shape (its alpha) filled blue, the mark on top
                if (original == null) throw new IOException("LEGACY needs the original image");
                BufferedImage o = decode(original, "original icon");
                if (o.getWidth() != w || o.getHeight() != h)
                    throw new IOException("original icon is " + o.getWidth() + "x" + o.getHeight() + ", expected " + w + "x" + h);
                int[] argb = o.getRGB(0, 0, w, h, null, 0, w);
                float[] a = new float[argb.length];
                for (int i = 0; i < argb.length; i++) a[i] = (argb[i] >>> 24) / 255f;
                fill(out, a);
                drawMark(out, w, h, CAP_LEGACY);
                break;
            }
            default:
                throw new IOException("unknown kind " + kind);
        }
        return encode(out, w, h);
    }

    /** Fills with Rector blue at full opacity. */
    private static void fill(float[] out, float alpha) {
        for (int i = 0; i < out.length / 4; i++) put(out, i, alpha);
    }

    /** Fills with Rector blue at a per-pixel opacity. */
    private static void fill(float[] out, float[] alpha) {
        for (int i = 0; i < alpha.length; i++) put(out, i, alpha[i]);
    }

    private static void put(float[] out, int i, float a) {
        out[i * 4] = ((BLUE >> 16) & 0xFF) / 255f * a;
        out[i * 4 + 1] = ((BLUE >> 8) & 0xFF) / 255f * a;
        out[i * 4 + 2] = (BLUE & 0xFF) / 255f * a;
        out[i * 4 + 3] = a;
    }

    /**
     * Draws the mark over {@code out} with the R's cap height {@code cap * min(w, h)}. rector_icon.py
     * draws the mark on a min(w,h) square pasted at ((w - m) // 2, (h - m) // 2), with the R + dot
     * centred in that square; the master is centred the same way, so scaling about the centres matches.
     */
    private void drawMark(float[] out, int w, int h, double cap) {
        int m = Math.min(w, h);
        double scale = cap * m / (MARK_CAP * markSize);              // output pixels per master pixel
        double cx = (w - m) / 2 + m / 2.0, cy = (h - m) / 2 + m / 2.0; // integer division, as in Python
        // output x = (source x - markSize/2) * scale + cx
        float[] tmp = resampleRows(mark, markSize, markSize, w, scale, cx - markSize / 2.0 * scale);
        float[] scaled = resampleColumns(tmp, w, markSize, h, scale, cy - markSize / 2.0 * scale);
        for (int i = 0; i < w * h; i++) {
            int p = i * 4;
            float a = clamp(scaled[p + 3], 0f, 1f);
            float keep = 1f - a;
            for (int c = 0; c < 3; c++) out[p + c] = clamp(scaled[p + c], 0f, a) + out[p + c] * keep;
            out[p + 3] = a + out[p + 3] * keep;
        }
    }

    // --- Lanczos-3 resampling, separable (like PIL's ImagingResample) ----------------------------

    /** Filter taps for every output position along one axis. */
    private static final class Taps {
        final int[] start;
        final float[][] weight;

        /**
         * Source pixel i (centre i + 0.5) lands at output coordinate (i + 0.5) * scale + offset.
         * Downscaling widens the kernel by 1/scale so every source pixel contributes (an area filter).
         */
        Taps(int inSize, int outSize, double scale, double offset) {
            double support = 3.0 * Math.max(1.0, 1.0 / scale);
            double filterScale = Math.max(1.0, 1.0 / scale);
            start = new int[outSize];
            weight = new float[outSize][];
            for (int x = 0; x < outSize; x++) {
                double centre = (x + 0.5 - offset) / scale;          // in source coordinates
                int lo = Math.max(0, (int) Math.floor(centre - support));
                int hi = Math.min(inSize, (int) Math.ceil(centre + support));
                if (hi <= lo) { start[x] = 0; weight[x] = new float[0]; continue; }
                double[] wt = new double[hi - lo];
                double sum = 0;
                for (int i = lo; i < hi; i++) {
                    double t = (i + 0.5 - centre) / filterScale;
                    wt[i - lo] = lanczos3(t);
                    sum += wt[i - lo];
                }
                // outside the master everything is transparent: normalise by the full kernel's sum, so
                // a pixel only partly over the master gets only that part (the master's edge is clear anyway)
                double full = fullSum(centre, filterScale, support);
                float[] f = new float[wt.length];
                for (int i = 0; i < wt.length; i++) f[i] = (float) (wt[i] / (full != 0 ? full : sum));
                start[x] = lo;
                weight[x] = f;
            }
        }

        private static double fullSum(double centre, double filterScale, double support) {
            double s = 0;
            for (long i = (long) Math.floor(centre - support); i < (long) Math.ceil(centre + support); i++)
                s += lanczos3((i + 0.5 - centre) / filterScale);
            return s;
        }
    }

    private static double lanczos3(double x) {
        if (x == 0) return 1;
        if (x <= -3 || x >= 3) return 0;
        double px = Math.PI * x;
        return 3 * Math.sin(px) * Math.sin(px / 3) / (px * px);
    }

    /** Horizontal pass: in (inW x rows) -> out (outW x rows). */
    private static float[] resampleRows(float[] in, int inW, int rows, int outW, double scale, double offset) {
        Taps t = new Taps(inW, outW, scale, offset);
        float[] out = new float[outW * rows * 4];
        for (int y = 0; y < rows; y++) {
            int rowIn = y * inW * 4, rowOut = y * outW * 4;
            for (int x = 0; x < outW; x++) {
                float r = 0, g = 0, b = 0, a = 0;
                float[] wt = t.weight[x];
                int p = rowIn + t.start[x] * 4;
                for (float k : wt) {
                    r += in[p] * k; g += in[p + 1] * k; b += in[p + 2] * k; a += in[p + 3] * k;
                    p += 4;
                }
                int q = rowOut + x * 4;
                out[q] = r; out[q + 1] = g; out[q + 2] = b; out[q + 3] = a;
            }
        }
        return out;
    }

    /** Vertical pass: in (cols x inH) -> out (cols x outH). */
    private static float[] resampleColumns(float[] in, int cols, int inH, int outH, double scale, double offset) {
        Taps t = new Taps(inH, outH, scale, offset);
        float[] out = new float[cols * outH * 4];
        for (int y = 0; y < outH; y++) {
            float[] wt = t.weight[y];
            int y0 = t.start[y];
            int rowOut = y * cols * 4;
            for (int j = 0; j < wt.length; j++) {
                float k = wt[j];
                int rowIn = (y0 + j) * cols * 4;
                for (int i = 0; i < cols * 4; i++) out[rowOut + i] += in[rowIn + i] * k;
            }
        }
        return out;
    }

    private static float clamp(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }

    // --- PNG in and out --------------------------------------------------------------------------

    private static BufferedImage decode(byte[] png, String what) throws IOException {
        BufferedImage im = ImageIO.read(new ByteArrayInputStream(png));
        if (im == null) throw new IOException(what + " is not a readable image");
        return im;
    }

    private static float[] premultiplied(BufferedImage im) {
        int w = im.getWidth(), h = im.getHeight();
        int[] argb = im.getRGB(0, 0, w, h, null, 0, w);
        float[] out = new float[w * h * 4];
        for (int i = 0; i < argb.length; i++) {
            float a = (argb[i] >>> 24) / 255f;
            out[i * 4] = ((argb[i] >> 16) & 0xFF) / 255f * a;
            out[i * 4 + 1] = ((argb[i] >> 8) & 0xFF) / 255f * a;
            out[i * 4 + 2] = (argb[i] & 0xFF) / 255f * a;
            out[i * 4 + 3] = a;
        }
        return out;
    }

    private static byte[] encode(float[] px, int w, int h) throws IOException {
        int[] argb = new int[w * h];
        for (int i = 0; i < argb.length; i++) {
            float a = clamp(px[i * 4 + 3], 0f, 1f);
            int ai = Math.round(a * 255);
            if (ai == 0) continue;                                    // fully transparent: 0x00000000
            int r = Math.round(clamp(px[i * 4] / a, 0f, 1f) * 255);
            int g = Math.round(clamp(px[i * 4 + 1] / a, 0f, 1f) * 255);
            int b = Math.round(clamp(px[i * 4 + 2] / a, 0f, 1f) * 255);
            argb[i] = ai << 24 | r << 16 | g << 8 | b;
        }
        BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        im.setRGB(0, 0, w, h, argb, 0, w);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        if (!ImageIO.write(im, "png", o)) throw new IOException("no PNG writer");
        return o.toByteArray();
    }
}

package nl.magistermod;

import android.content.Context;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.widget.TextView;

/**
 * Sizes for our own pages with very large Android settings. Up to the phone's standard
 * display size and a font size of 115% everything is exactly as Android says; above that:
 *  - display size (Weergavegrootte): margins, buttons and icons stay at the standard size,
 *    text grows half as fast
 *  - font size (Lettergrootte): text grows 40% as fast above 115%
 * So big settings still give big text, without a list showing only four rows.
 */
final class Scale {
    private static final float FONT_FREE = 1.15f, FONT_RATE = 0.4f, TEXT_DP_RATE = 0.5f;

    private static float base() { return DisplayMetrics.DENSITY_DEVICE_STABLE / 160f; }

    /** px per dp (spacing, buttons, icons). */
    static float dp(Context c) { return Math.min(c.getResources().getDisplayMetrics().density, base()); }

    /** Display size above the standard one. */
    static boolean big(Context c) { return c.getResources().getDisplayMetrics().density > base() + 0.01f; }

    /** px per dp for text. */
    private static float textDp(Context c) {
        float d = c.getResources().getDisplayMetrics().density, b = base();
        return d <= b ? d : b + (d - b) * TEXT_DP_RATE;
    }

    /** Android's font scale, damped above 115%. */
    static float font(Context c) { return font(c.getResources().getConfiguration().fontScale); }

    static float font(float f) { return f <= FONT_FREE ? f : FONT_FREE + (f - FONT_FREE) * FONT_RATE; }

    /** px per sp. */
    static float sp(Context c) { return textDp(c) * font(c); }

    static void text(TextView t, float sp) { t.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp * sp(t.getContext())); }

    /** The web pages' page scale: their CSS pixel at the standard display size (1 at or below it). */
    static float webScale(Context c) { return dp(c) / c.getResources().getDisplayMetrics().density; }

    /**
     * The web pages' text zoom (percent), from Android's (which follows the font size):
     * damped like our pages' text, and making up for the page scale as our text does.
     */
    static int textZoom(Context c, int zoom) { return Math.round(font(zoom / 100f) * textDp(c) / dp(c) * 100); }

    private Scale() { }
}

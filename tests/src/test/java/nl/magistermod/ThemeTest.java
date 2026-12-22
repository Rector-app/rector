package nl.magistermod;

import static org.junit.Assert.*;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Your colour in the app's own drawings (the menu's header). */
@RunWith(RobolectricTestRunner.class)
public class ThemeTest {
    private static void check(float[] m, int from, int to) {
        int[] in = { Color.red(from), Color.green(from), Color.blue(from) }, out = { Color.red(to), Color.green(to), Color.blue(to) };
        for (int r = 0; r < 3; r++) assertEquals(out[r], m[r * 5] * in[0] + m[r * 5 + 1] * in[1] + m[r * 5 + 2] * in[2], 1.0);
    }

    @Test public void blueBecomesExactlyYourColour() {
        for (int colour : Theme.PRESETS) {
            float[] m = Theme.accentMatrix(colour);
            check(m, Theme.DEFAULT_ACCENT, colour);
            for (int same : new int[] { Color.WHITE, Color.BLACK, 0xFF808080, 0xFFFF8A00 }) check(m, same, same);
        }
    }

    /** The bar behind the status icons: every page gets a copy that shares its colour with the ones before. */
    @Test public void aCopyOfARecolouredBarStillFollowsANewColour() {
        android.content.Context c = org.robolectric.RuntimeEnvironment.getApplication();
        try {
            Drawable first = new ColorDrawable(Theme.DEFAULT_ACCENT), g1 = new GradientDrawable();
            ((GradientDrawable) g1).setColor(Theme.DEFAULT_ACCENT);
            Drawable.ConstantState shared = first.getConstantState(), g = g1.getConstantState();
            first = shared.newDrawable(); g1 = g.newDrawable();
            int grey = 0xFF5D6B7B, orange = 0xFFEF7A0B;
            Theme.setAccent(c, grey);
            Theme.background(new android.view.View(c), first, false, 0);
            Theme.background(new android.view.View(c), g1, false, 0);
            assertEquals(grey, ((ColorDrawable) first).getColor());
            Drawable next = shared.newDrawable(), g2 = g.newDrawable();              // the app builds its page again
            for (int colour : new int[] { grey, orange, Theme.DEFAULT_ACCENT }) {
                Theme.setAccent(c, colour);
                Theme.background(new android.view.View(c), next, false, 0);
                Theme.background(new android.view.View(c), g2, false, 0);
                assertEquals(colour, ((ColorDrawable) next).getColor());
                assertEquals(colour, ((GradientDrawable) g2).getColor().getDefaultColor());
            }
        } finally { Theme.setAccent(c, Theme.DEFAULT_ACCENT); }
    }

    @Test public void theIconNearestToYourColour() {
        for (int i = 0; i < Theme.PRESETS.length; i++) assertEquals(i, AppIcon.nearest(Theme.PRESETS[i]));
        String[][] own = { { "#FFC107", "Oranje" }, { "#00E5FF", "Turquoise" }, { "#2962FF", "Indigo" }, { "#2196F3", "Blauw" }, { "#808080", "Grijs" }, { "#111111", "Grijs" }, { "#FFFFFF", "Grijs" },
            { "#7CB342", "Groen" }, { "#FF2211", "Rood" }, { "#FF4FA0", "Roze" } };
        for (String[] o : own) assertEquals(o[0], o[1], Theme.PRESET_NAMES[AppIcon.nearest(Color.parseColor(o[0]))]);
    }

    @Test public void theDotIsWhiteOnOrangeAndRed() {
        android.content.Context c = org.robolectric.RuntimeEnvironment.getApplication();
        android.widget.TextView dot = new android.widget.TextView(c);
        dot.setText("\uf111");
        dot.setTextColor(0xFFFF8205);
        try {
            Object[][] want = { { "Oranje", true }, { "Rood", true }, { "Paars", false }, { "Roze", false }, { "Grijs", false }, { "Blauw", false } };
            for (Object[] w : want) {
                Theme.setAccent(c, Theme.PRESETS[java.util.Arrays.asList(Theme.PRESET_NAMES).indexOf(w[0])]);
                for (int again = 0; again < 3; again++) {
                    Theme.walk(dot, false);
                    assertEquals((String) w[0], (boolean) w[1] ? Color.WHITE : 0xFFFF8205, dot.getCurrentTextColor());
                }
            }
            assertTrue(Theme.hidesDot(0xFFFFC107) && Theme.hidesDot(0xFFFF5722) && !Theme.hidesDot(0xFF7CB342));
        } finally { Theme.setAccent(c, Theme.DEFAULT_ACCENT); }
    }

    @Test public void linksInASentenceFollowYourColourToo() {
        android.content.Context c = org.robolectric.RuntimeEnvironment.getApplication();
        android.widget.TextView t = new android.widget.TextView(c);
        android.text.SpannableString s = new android.text.SpannableString("Deel het via een mail.");
        s.setSpan(new android.text.style.ForegroundColorSpan(Theme.DEFAULT_ACCENT), 17, 21, 0);
        s.setSpan(new android.text.style.ForegroundColorSpan(0xFF222222), 0, 4, 0);
        t.setText(s);
        try {
            for (int colour : new int[] { 0xFFEF7A0B, 0xFF5D6B7B, Theme.DEFAULT_ACCENT }) {
                Theme.setAccent(c, colour);
                Theme.walk(t, false);
                Theme.walk(t, false);
                android.text.Spanned now = (android.text.Spanned) t.getText();
                android.text.style.ForegroundColorSpan[] link = now.getSpans(17, 21, android.text.style.ForegroundColorSpan.class);
                assertEquals(1, link.length);
                assertEquals(colour, link[0].getForegroundColor());
                assertEquals(0xFF222222, now.getSpans(0, 4, android.text.style.ForegroundColorSpan.class)[0].getForegroundColor());
            }
        } finally { Theme.setAccent(c, Theme.DEFAULT_ACCENT); }
    }

    /** Labels like "Huiswerk": the outline too, and a row that is used again for something else. */
    @Test public void outlinesFollowYourColour() {
        android.content.Context c = org.robolectric.RuntimeEnvironment.getApplication();
        com.microsoft.maui.PlatformDrawable d = new com.microsoft.maui.PlatformDrawable() { };
        android.view.View v = new android.view.View(c);
        try {
            d.setSolidBackground(Color.WHITE);
            d.setSolidBorder(Theme.DEFAULT_ACCENT);
            for (int colour : new int[] { 0xFFEF7A0B, 0xFF5D6B7B, Theme.DEFAULT_ACCENT, 0xFFEF7A0B }) {
                Theme.setAccent(c, colour);
                Theme.background(v, d, false, 0);
                Theme.background(v, d, false, 0);
                assertEquals(colour, d.line());
                assertEquals(Color.WHITE, d.fill());
            }
            d.setSolidBorder(0xFFCC0000);                                     // now a test
            Theme.background(v, d, false, 0);
            assertEquals(0xFFCC0000, d.line());
        } finally { Theme.setAccent(c, Theme.DEFAULT_ACCENT); }
    }

    /** New rows must be in your colour in the same frame: passes that take no time aren't held back. */
    @Test public void aNewRowIsColouredAtOnce() {
        android.app.Activity a = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().get();
        try {
            Theme.setAccent(a, 0xFFEF7A0B);
            android.widget.LinearLayout page = new android.widget.LinearLayout(a);
            a.setContentView(page);
            for (int i = 0; i < 3; i++) Theme.paint(a);
            for (int i = 0; i < 3; i++) {
                android.widget.TextView t = new android.widget.TextView(a);
                t.setTextColor(Theme.DEFAULT_ACCENT);
                page.addView(t);
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(40));
                Theme.paint(a);
                assertEquals(0xFFEF7A0B, t.getCurrentTextColor());
            }
        } finally { Theme.setAccent(a, Theme.DEFAULT_ACCENT); }
    }

    /** Magister's week bar with large text: moved up into its box, and only smaller when there is no other way. */
    @Test public void theWeekBarFits() {
        android.content.Context c = org.robolectric.RuntimeEnvironment.getApplication();
        for (int[] h : new int[][] { { 165, 18, 147 }, { 138, 5, 133 }, { 240, 18, 222 } }) {
            android.widget.FrameLayout page = new android.widget.FrameLayout(c), box = new android.widget.FrameLayout(c),
                row = new android.widget.FrameLayout(c), mid = new android.widget.FrameLayout(c);
            android.widget.TextView week = new android.widget.TextView(c), dates = new android.widget.TextView(c);
            week.setText("Week 44");
            mid.addView(week); mid.addView(dates);
            row.addView(new android.widget.TextView(c)); row.addView(mid); row.addView(new android.widget.TextView(c));
            box.addView(row); page.addView(box); page.addView(new android.view.View(c));
            page.layout(0, 0, 1080, 2000); box.layout(0, 0, 1080, 138); row.layout(0, 0, 1080, h[0]); mid.layout(174, 0, 907, h[0]);
            week.layout(0, h[1], 700, h[0] / 2); dates.layout(0, h[0] / 2, 700, h[2]);
            WeekBar.fit(page);
            float top = h[0] / 2f + (h[1] - h[0] / 2f) * mid.getScaleY() + row.getTranslationY();
            float bottom = h[0] / 2f + (h[2] - h[0] / 2f) * mid.getScaleY() + row.getTranslationY();
            assertTrue(top + " " + bottom, top >= -0.5f && bottom <= 138.5f);
            assertEquals(h[0] == 240, mid.getScaleY() < 1);
            assertEquals(h[0] == 138, row.getClipBounds() == null);
        }
    }
}

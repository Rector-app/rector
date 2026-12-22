package nl.magistermod;

import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/**
 * The bar with the week on Magister's own homework page ("Week 44, 26 okt t/m 01 nov" between two arrows). Magister
 * gives it a fixed height; with larger text its contents are higher, stick out below, and the line and the list are
 * drawn through the dates. Here they are put in the middle of the bar, and made smaller only if they still don't fit.
 */
final class WeekBar {
    /** After each layout pass, on that page. */
    static void fit(View content) {
        ViewGroup box = find(content, 0);
        if (box == null) return;
        ViewGroup row = (ViewGroup) box.getChildAt(0);
        View text = row.getChildAt(1);
        int room = box.getHeight(), over = Math.max(0, row.getHeight() - room);
        float move = -over / 2f;
        if (row.getTranslationY() != move) row.setTranslationY(move);
        Rect clip = over == 0 ? null : new Rect(0, over / 2, row.getWidth(), over / 2 + room);
        if (!java.util.Objects.equals(clip, row.getClipBounds())) row.setClipBounds(clip);
        ViewGroup lines = (ViewGroup) text;
        int high = lines.getChildAt(1).getBottom() - lines.getChildAt(0).getTop();
        float scale = high > room ? room / (float) high : 1f;
        if (text.getScaleY() != scale) { text.setScaleX(scale); text.setScaleY(scale); }
    }

    /** A box around one row: arrow, two lines of text, arrow. */
    private static ViewGroup find(View v, int depth) {
        if (!(v instanceof ViewGroup) || depth > 30 || v.getVisibility() != View.VISIBLE || v.getTag(Theme.R_TAG) != null
            || v instanceof android.widget.AbsListView || v instanceof android.webkit.WebView) return null;
        ViewGroup g = (ViewGroup) v;
        if (g.getChildCount() == 1 && g.getHeight() > 0 && g.getChildAt(0) instanceof ViewGroup) {
            ViewGroup row = (ViewGroup) g.getChildAt(0);
            if (row.getChildCount() == 3 && row.getWidth() == g.getWidth() && row.getChildAt(0) instanceof TextView
                && row.getChildAt(2) instanceof TextView && row.getChildAt(1) instanceof ViewGroup) {
                ViewGroup mid = (ViewGroup) row.getChildAt(1);
                if (mid.getChildCount() == 2 && mid.getChildAt(0) instanceof TextView && mid.getChildAt(1) instanceof TextView
                    && ((TextView) mid.getChildAt(0)).getText().toString().startsWith("Week ")) return g;
            }
        }
        for (int i = 0; i < g.getChildCount(); i++) { ViewGroup r = find(g.getChildAt(i), depth + 1); if (r != null) return r; }
        return null;
    }

    private WeekBar() { }
}

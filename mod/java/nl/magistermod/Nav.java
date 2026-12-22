package nl.magistermod;

import android.app.Activity;
import android.util.Log;

import java.util.ArrayList;

/**
 * Back across pages: the menu pages you went to, in order. Where Back would close the app
 * (the first level of a page, ours or the app's), it goes to the page you were on before;
 * only with no page before it does the app close. A page is added when its name shows in the
 * toolbar (Sidebar, after every layout pass), so also via links and shortcuts.
 */
final class Nav {
    private static final ArrayList<String> history = new ArrayList<>();
    private static final int MAX = 30;
    private static String leaving;                 // the page Back just left (its title lingers a moment)
    private static long leftAt;

    /** The menu shows this page as the current one now. */
    static void visited(String label) {
        if (label == null || label.isEmpty()) return;
        if (MenuAdapter.MIJN_GEGEVENS.equals(label)) label = MenuAdapter.INSTELLINGEN;
        if (!history.isEmpty() && history.get(history.size() - 1).equals(label)) return;
        if (label.equals(leaving) && android.os.SystemClock.uptimeMillis() - leftAt < 4000) return;
        leaving = null;
        history.add(label);
        while (history.size() > MAX) history.remove(0);
    }

    /** Back at the first level of a page: to the page before (true), or close the app (false: nothing before). */
    static boolean back(Activity a) {
        try {
            if (history.size() >= 2) {
                leaving = history.remove(history.size() - 1);
                leftAt = android.os.SystemClock.uptimeMillis();
                String prev = history.get(history.size() - 1);
                // our page over the app's: when the page below is the one before, just close ours
                if (ExtraPage.closeOver(prev)) return true;
                MenuAdapter ma = MenuAdapter.last();
                if (ma != null && ma.openByLabel(prev)) return true;
            }
        } catch (Throwable t) {
            Log.w("Rector", "nav back", t);
        }
        return false;
    }

    /** Back with nothing before: leave the app (like the app's own pages), and start over next time. */
    static void backOrLeave(Activity a) {
        if (back(a)) return;
        if (history.size() > 1) history.subList(0, history.size() - 1).clear();
        if (a != null) a.moveTaskToBack(true);
    }

    private Nav() { }
}

package nl.magistermod;

import android.app.UiModeManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

/**
 * Systeem / Licht / Donker from the side menu, without the Thema's page.
 *
 * The app themes itself in C# (ThemesService): with "follow device" on it re-themes
 * whenever Android's night mode changes. So keep "follow device" on and set the night
 * mode of just this app (UiModeManager.setApplicationNightMode, Android 12+; Android
 * keeps it across restarts). If the app was set to a fixed theme on the Thema's page,
 * the running app ignores night mode changes until it restarts.
 */
final class ThemeMode {
    static final int SYSTEM = 0, LIGHT = 1, DARK = 2;
    static final String[] NAMES = { "Systeem", "Licht", "Donker" };
    private static final String KEY = "themeMode";
    // MAUI Preferences.Default = the default shared preferences; keys are Settings.Key names
    private static final String MAUI_FOLLOW = "GetThemeFromDevice", MAUI_THEME = "ActieveThema";

    static boolean supported() { return Build.VERSION.SDK_INT >= 31; }

    private static SharedPreferences maui(Context c) {
        return c.getSharedPreferences(c.getPackageName() + "_preferences", Context.MODE_PRIVATE);
    }

    /** Whether the running app follows night mode changes (else: after a restart). */
    static boolean appliesLive(Context c) {
        try { return maui(c).getBoolean(MAUI_FOLLOW, true); } catch (Throwable t) { return true; }
    }

    static int get(Context c) {
        SharedPreferences p = c.getSharedPreferences(Prewarm.PREFS, Context.MODE_PRIVATE);
        if (p.contains(KEY)) return p.getInt(KEY, SYSTEM);
        try {
            SharedPreferences m = maui(c);
            if (m.getBoolean(MAUI_FOLLOW, true)) return SYSTEM;
            return m.getInt(MAUI_THEME, 0) == 1 ? DARK : LIGHT;
        } catch (Throwable t) {
            return SYSTEM;
        }
    }

    /** Will this choice be dark? 1 / 0, or -1 when only Android knows (Systeem on a schedule). */
    static int darkWith(Context c, int mode) {
        if (mode != SYSTEM) return mode == DARK ? 1 : 0;
        UiModeManager um = c.getSystemService(UiModeManager.class);
        int n = um == null ? -1 : um.getNightMode();                 // the phone's own setting
        return n == UiModeManager.MODE_NIGHT_YES ? 1 : n == UiModeManager.MODE_NIGHT_NO ? 0 : -1;
    }

    static boolean darkNow(Context c) {
        return (c.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    /** Switch; returns false when the app only picks it up after a restart. */
    static boolean set(Context c, int mode) {
        boolean live = true;
        try {
            SharedPreferences m = maui(c);
            if (!m.getBoolean(MAUI_FOLLOW, true)) {
                live = false;
                m.edit().putBoolean(MAUI_FOLLOW, true).commit();
            }
        } catch (Throwable t) {
            Log.w("Rector", "theme pref", t);
        }
        c.getSharedPreferences(Prewarm.PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, mode).apply();
        UiModeManager um = c.getSystemService(UiModeManager.class);
        int night = mode == LIGHT ? UiModeManager.MODE_NIGHT_NO
                  : mode == DARK ? UiModeManager.MODE_NIGHT_YES : UiModeManager.MODE_NIGHT_AUTO;
        if (um != null && supported()) um.setApplicationNightMode(night);
        Log.i("Rector", "theme -> " + NAMES[mode] + (live ? "" : " (after restart)"));
        return live;
    }

    /** After Android put our settings back on a new phone: the button knows the choice, but nobody told Android. */
    static void restored(Context c) {
        try {
            int mode = c.getSharedPreferences(Prewarm.PREFS, Context.MODE_PRIVATE).getInt(KEY, SYSTEM);
            if (mode != SYSTEM && supported() && appliesLive(c) && darkNow(c) != (mode == DARK)) set(c, mode);
        } catch (Throwable t) {
            Log.w("Rector", "theme", t);
        }
    }

    private ThemeMode() { }
}

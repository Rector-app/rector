package nl.magistermod;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * The app's icon in your colour (Instellingen > Kleur, off by default). Android only knows icons that are in the
 * manifest, each with a launcher entry of its own (patcher/bundle-src/AndroidManifest.xml: rector.icon.*, one per
 * colour of Theme.PRESETS); switching means turning one on and the other off. Your own colour gets the nearest one.
 * It happens when you leave the app. Android closes the app's screen then (the entry it was started from is gone),
 * so not while something is being written: picking a file is leaving, too.
 */
final class AppIcon {
    private static final String KEY = "iconColour", PRE = "rector.icon.";

    static boolean on(Context c) { return Store.read(c, Store.SETTINGS).optBoolean(KEY, false); }
    static void set(Context c, boolean on) { Store.putSetting(c, KEY, on); }

    /** Are the launcher entries there? (Not in a build made on the pc.) */
    static boolean available(Context c) {
        try {
            c.getPackageManager().getActivityInfo(entry(c, 0), PackageManager.MATCH_DISABLED_COMPONENTS);
            return true;
        } catch (Throwable t) { return false; }
    }

    private static ComponentName entry(Context c, int i) { return new ComponentName(c.getPackageName(), PRE + Theme.PRESET_NAMES[i]); }

    /** The preset that looks most like this colour: greyish ones grey, the others by hue. */
    static int nearest(int color) {
        color |= 0xFF000000;
        for (int i = 0; i < Theme.PRESETS.length; i++) if (Theme.PRESETS[i] == color) return i;
        float[] h = Theme.hsl(color);
        int grey = Theme.PRESETS.length - 1, best = 0;
        float chroma = h[1] * (1 - Math.abs(2 * h[2] - 1));
        if (chroma < 0.16f) return grey;
        float d = 1000;
        for (int i = 0; i < grey; i++) {
            float x = Math.abs(Theme.hsl(Theme.PRESETS[i])[0] - h[0]);
            x = Math.min(x, 360 - x);
            if (x < d) { d = x; best = i; }
        }
        return best;
    }

    /** What the icon looks like with this colour, for a preview. */
    static Drawable preview(Context c, int color) {
        int i = nearest(color);
        try {
            return c.getDrawable(Store.res(c, "drawable", "mm_icon_" + Theme.PRESET_NAMES[i].toLowerCase(java.util.Locale.ROOT)));
        } catch (Throwable t) { return null; }
    }

    /** The launcher entry as set. Any thread; does nothing when it is right already. */
    static synchronized void apply(Context c) {
        try {
            Theme.ensure(c);
            PackageManager pm = c.getPackageManager();
            int want = on(c) ? nearest(Theme.accentColor()) : 0;
            List<ComponentName> which = new ArrayList<>();
            List<Integer> to = new ArrayList<>();
            for (int k = 0; k < Theme.PRESETS.length; k++) {
                int i = k == 0 ? want : k <= want ? k - 1 : k;           // the new one first: never without an icon
                // as in the manifest (blue on, the others off) where that is what we want
                int state = (i == want) == (i == 0) ? PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                    : i == want ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
                ComponentName n = entry(c, i);
                if (pm.getComponentEnabledSetting(n) == state) continue;
                which.add(n);
                to.add(state);
            }
            if (which.isEmpty()) return;
            if (Build.VERSION.SDK_INT >= 33) {                            // in one go
                List<PackageManager.ComponentEnabledSetting> all = new ArrayList<>();
                for (int i = 0; i < which.size(); i++) all.add(new PackageManager.ComponentEnabledSetting(which.get(i), to.get(i), PackageManager.DONT_KILL_APP));
                pm.setComponentEnabledSettings(all);
            } else {
                for (int i = 0; i < which.size(); i++) pm.setComponentEnabledSetting(which.get(i), to.get(i), PackageManager.DONT_KILL_APP);
            }
            Log.i("Rector", "app icon -> " + Theme.PRESET_NAMES[want]);
        } catch (Throwable t) {
            Log.w("Rector", "app icon: " + t);
        }
    }

    private AppIcon() { }
}

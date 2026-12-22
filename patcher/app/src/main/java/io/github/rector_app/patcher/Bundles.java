package io.github.rector_app.patcher;

import android.content.Context;

import io.github.rector_app.engine.Bundle;

import java.io.File;
import java.io.InputStream;

/** Which Rector bundle to use: the one built into the installer, or a newer verified download. */
final class Bundles {
    static Bundle embedded(Context c) throws Exception {
        try (InputStream in = c.getAssets().open("bundle.zip")) { return Bundle.open(in); }
    }

    /** filesDir/bundles/<version>.zip, written by UpdateCheck only after its sha256 matched. */
    static File downloaded(Context c, int version) { return new File(new File(c.getFilesDir(), "bundles"), version + ".zip"); }

    static Bundle best(Context c) throws Exception {
        Bundle b = embedded(c);
        File dir = new File(c.getFilesDir(), "bundles");
        File[] fs = dir.listFiles();
        File kept = null;
        if (fs != null) for (File f : fs) {
            if (f.getName().endsWith(".tmp")) {                       // being downloaded (or left half-way)
                if (System.currentTimeMillis() - f.lastModified() > 3600_000L) f.delete();
                continue;
            }
            try {
                Bundle d = Bundle.open(f);
                if (d.version > b.version && d.minPatcher <= io.github.rector_app.engine.Patcher.VERSION) {
                    if (kept != null) kept.delete();
                    b = d;
                    kept = f;
                } else if (d.version <= b.version) f.delete();        // older than what we have
            } catch (Exception e) {
                f.delete();     // damaged: get it again later
            }
        }
        return b;
    }

    /** Version of best() without keeping it in memory. */
    static int bestVersion(Context c) {
        try { return best(c).version; } catch (Exception e) { return 0; }
    }

    private Bundles() { }
}

package io.github.rector_app.patcher;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

/** What is installed: Magister (the source) and Rector (our result). */
final class Apps {
    static final String MAGISTER = "nl.schoolmaster.magister.mobile";
    static final String RECTOR = "io.github.rector_app.rector";

    static PackageInfo info(Context c, String pkg) {
        try {
            return c.getPackageManager().getPackageInfo(pkg, PackageManager.GET_META_DATA);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    enum Support { MISSING, OK, OLD, NEW }

    /** Whether the installed Magister is one the bundle was made for. Only those are patched: older
     *  ones (also an untested one between tested ones) should be updated from the Play Store, newer
     *  ones wait for a Rector update. */
    static Support support(PackageInfo m, io.github.rector_app.engine.Bundle b) {
        if (m == null || b == null) return Support.MISSING;
        long v = versionCode(m);
        if (b.testedVersions.contains(v)) return Support.OK;
        long max = 0;
        for (long t : b.testedVersions) max = Math.max(max, t);
        return v > max ? Support.NEW : Support.OLD;
    }

    static long versionCode(PackageInfo p) {
        return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
    }

    /** Bundle number of the installed Rector (meta-data "rector.bundle"), 0 if unknown, -1 if not installed. */
    static int rectorBundle(Context c) {
        PackageInfo p = info(c, RECTOR);
        if (p == null) return -1;
        ApplicationInfo a = p.applicationInfo;
        Bundle m = a == null ? null : a.metaData;
        return m == null ? 0 : m.getInt("rector.bundle", 0);
    }

    private Apps() { }
}

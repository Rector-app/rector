package nl.magistermod;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import org.json.JSONObject;

/**
 * The Rector Patcher tells us when there is a newer Rector (its update check does; Rector itself only ever
 * talks to Magister): action UPDATE_STATUS with "bundle" (number), "name" ("1.3") and "patcher" (a newer
 * patcher is out). Shown in the side menu and in Instellingen; a tap opens the patcher.
 * Any app could send this, so it does no more than that: a few checked values, and opening the patcher.
 */
public final class UpdateReceiver extends BroadcastReceiver {
    static final String ACTION = "io.github.rector_app.UPDATE_STATUS", PATCHER = "io.github.rector_app.patcher";
    private static final String FILE = "update.json";
    private static String cached;
    private static long cachedAt = -1;

    @Override public void onReceive(Context c, Intent i) {
        if (!ACTION.equals(i.getAction())) return;
        try {
            String name = i.getStringExtra("name");
            if (name == null || !name.matches("[0-9.]{1,12}")) name = "";
            Store.write(c, FILE, new JSONObject().put("bundle", i.getIntExtra("bundle", 0)).put("name", name)
                .put("patcher", i.getBooleanExtra("patcher", false)));
        } catch (Throwable t) {
            Log.w("Rector", "update status", t);
        }
    }

    private static int own(Context c) {
        try {
            return c.getPackageManager().getApplicationInfo(c.getPackageName(), android.content.pm.PackageManager.GET_META_DATA)
                .metaData.getInt("rector.bundle", 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** "Update naar 1.3" when there is one, else null. Cheap: the file is only read again after a minute. */
    static String available(Context c) {
        long now = android.os.SystemClock.uptimeMillis();
        if (cachedAt >= 0 && now - cachedAt < 60_000) return cached;
        cachedAt = now;
        JSONObject o = Store.read(c, FILE);
        int own = own(c);
        cached = own > 0 && o.optInt("bundle") > own ? "Update naar " + (o.optString("name").isEmpty() ? "nieuwe versie" : o.optString("name"))
            : own > 0 && o.optBoolean("patcher") ? "Nieuwe patcher" : null;
        return cached;
    }

    static void openPatcher(Activity a) {
        try {
            a.startActivity(new Intent(Intent.ACTION_MAIN).setClassName(PATCHER, PATCHER + ".MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) {
            android.widget.Toast.makeText(a, "Open de Rector Patcher om bij te werken", android.widget.Toast.LENGTH_LONG).show();
        }
    }
}

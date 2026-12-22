package nl.magistermod;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;

/**
 * Your settings to and from a file (Instellingen -> Back-up), for a new phone or to share:
 * the same as Android's own backup takes along (mod/res/xml/mm_data_rules.xml): settings,
 * studiewijzer choices, abbreviations and the menu / theme preferences. Never the login.
 *   { "schoolplus": 1, "files": { "settings.json": {…}, … }, "prefs": { key: value, … } }
 */
final class Backup {
    static final String[] FILES = { Store.SETTINGS, StudiewijzerOwn.FILE, Abbr.OWN };
    /** Preferences that are about the phone, not about you. */
    private static final String[] SKIP_PREFS = { "lastUrl", "prewarm" };

    static void export(Context c, Uri to) throws Exception {
        JSONObject files = new JSONObject();
        for (String f : FILES) if (Store.exists(c, f)) files.put(f, Store.read(c, f));
        JSONObject prefs = new JSONObject();
        for (Map.Entry<String, ?> e : c.getSharedPreferences(Prewarm.PREFS, Context.MODE_PRIVATE).getAll().entrySet()) {
            if (skip(e.getKey())) continue;
            Object v = e.getValue();
            if (v instanceof Boolean || v instanceof Integer || v instanceof Long || v instanceof Float || v instanceof String) {
                prefs.put(e.getKey(), new JSONObject().put("t", v.getClass().getSimpleName()).put("v", v));
            }
        }
        JSONObject root = new JSONObject().put("schoolplus", 1).put("t", System.currentTimeMillis()).put("files", files).put("prefs", prefs);
        try (OutputStream o = c.getContentResolver().openOutputStream(to, "wt")) {
            if (o == null) throw new Exception("kan niet schrijven");
            o.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Read a backup file; returns how many parts were restored. */
    static int restore(Context c, Uri from) throws Exception {
        String text;
        try (InputStream in = c.getContentResolver().openInputStream(from)) {
            if (in == null) throw new Exception("kan niet lezen");
            text = Accounts.readAll(in);
        }
        JSONObject root = new JSONObject(text);
        if (root.optInt("schoolplus") < 1) throw new Exception("Dit is geen back-up van Rector");
        int n = 0;
        JSONObject files = root.optJSONObject("files");
        for (String f : FILES) {
            JSONObject o = files == null ? null : files.optJSONObject(f);
            if (o != null) { Store.write(c, f, o); n++; }
        }
        JSONObject prefs = root.optJSONObject("prefs");
        if (prefs != null) {
            SharedPreferences.Editor ed = c.getSharedPreferences(Prewarm.PREFS, Context.MODE_PRIVATE).edit();
            for (Iterator<String> it = prefs.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject e = prefs.optJSONObject(k);
                if (e == null || skip(k)) continue;
                switch (e.optString("t")) {
                    case "Boolean": ed.putBoolean(k, e.optBoolean("v")); break;
                    case "Integer": ed.putInt(k, e.optInt("v")); break;
                    case "Long": ed.putLong(k, e.optLong("v")); break;
                    case "Float": ed.putFloat(k, (float) e.optDouble("v")); break;
                    case "String": ed.putString(k, e.optString("v")); break;
                    default: break;
                }
            }
            ed.commit();
            n++;
        }
        Theme.load(c);
        StudiewijzerOwn.version++;
        return n;
    }

    private static boolean skip(String k) {
        for (String s : SKIP_PREFS) if (k.toLowerCase(java.util.Locale.ROOT).contains(s.toLowerCase(java.util.Locale.ROOT))) return true;
        return false;
    }

    private Backup() { }
}

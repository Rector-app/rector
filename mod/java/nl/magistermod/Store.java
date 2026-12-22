package nl.magistermod;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * Small JSON files shared between the app process and the background process
 * (":mmbg": notification checks and the widget). SharedPreferences cache per process,
 * so they can't be used for this; these files are read fresh every time.
 */
final class Store {
    static final String SETTINGS = "settings.json", LESSONS = "lessons.json",
        SEEN_CANCELLED = "seen_cancelled.json", SEEN_GRADES = "seen_grades.json", STATUS = "status.json";

    static final int GRADES_OFF = 0, GRADES_ON = 1, GRADES_ABOVE = 2;

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "mmplus");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    /**
     * One of our own resources (layouts, icons) by name; 0 if it isn't there. The patcher gives the app
     * another package name, but the names in its resources keep Magister's: asking with the app's
     * package name finds nothing (the widgets said "can't load").
     */
    static int res(Context c, String type, String name) {
        android.content.res.Resources r = c.getResources();
        String p = resPackage;
        if (p == null) {
            try { p = r.getResourcePackageName(c.getApplicationInfo().icon); } catch (Throwable t) { p = c.getPackageName(); }
            resPackage = p;
        }
        for (String from : new String[] { p, c.getPackageName(), "nl.schoolmaster.magister.mobile" }) {
            int id = r.getIdentifier(name, type, from);
            if (id != 0) return id;
        }
        return 0;
    }
    private static volatile String resPackage;

    static JSONObject read(Context c, String name) {
        File f = new File(dir(c), name);
        if (!f.isFile()) return new JSONObject();
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            return new JSONObject(new String(b, 0, n, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    /** Changes when one of these files is written (also by the background process): to keep what was read from them. */
    static String stamp(Context c, String... names) {
        StringBuilder b = new StringBuilder();
        for (String n : names) { File f = new File(dir(c), n); b.append(f.lastModified()).append(':').append(f.length()).append(' '); }
        return b.toString();
    }

    static boolean exists(Context c, String name) { return new File(dir(c), name).isFile(); }

    static void write(Context c, String name, JSONObject o) {
        writeFile(new File(dir(c), name), o.toString());
    }

    /** Write next to the target, then rename over it (readers never see half a file). */
    static void writeFile(File target, String text) {
        // a name of its own: two threads or processes writing the same file must not share it
        File tmp = new File(target.getParentFile(), target.getName() + "." + android.os.Process.myPid() + "-" + Thread.currentThread().getId() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (Throwable t) {
            tmp.delete();
            throw new RuntimeException(t);
        }
        if (!tmp.renameTo(target)) { tmp.delete(); throw new RuntimeException("rename " + target); }
    }

    static void delete(Context c, String name) { new File(dir(c), name).delete(); }

    /** Everything we keep about one account (not settings, abbreviations or drafts). */
    private static final String[] ACCOUNT_FILES = { LESSONS, SEEN_CANCELLED, SEEN_GRADES, STATUS, "seen_rooster.json", "seen_opdrachten.json",
        "seen_activiteiten.json", "seen_absences.json", "grades.json", "weights.json", "grades_latest.json", "grades_new.json", "berichten.json",
        "bronnen.json", "bronnen_recent.json", "bronnen_dl.json", "huiswerk.json", "absences.json", "mededelingen.json", "opdrachten.json",
        "activiteiten.json", "viewed_activiteiten.json", "sw_parts.json" };

    static void clearAccount(Context c) { for (String f : ACCOUNT_FILES) delete(c, f); }

    // ---------------------------------------------------------------- settings

    static boolean notifyCancelled(Context c) { return read(c, SETTINGS).optBoolean("cancelled", true); }
    static int gradeMode(Context c) { return read(c, SETTINGS).optInt("grades", GRADES_ABOVE); }
    static double gradeMin(Context c) { return read(c, SETTINGS).optDouble("gradeMin", 5.5); }

    static synchronized void putSetting(Context c, String key, Object value) {
        try {
            JSONObject s = read(c, SETTINGS);
            s.put(key, value);
            write(c, SETTINGS, s);
        } catch (Throwable ignored) { }
    }

    private Store() { }
}

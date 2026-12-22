package nl.magistermod;

/**
 * The ":mmbg" process (notification checks, widget) only runs our Java code. The
 * .NET runtime is only set up in the app's main process, so MauiApplication's
 * callbacks (smali hooks, see patcher/bundle-src/smali.json) do nothing there.
 */
public final class Bg {
    private static Boolean bg;

    public static boolean skip() {
        if (bg == null) {
            bg = process().endsWith(":mmbg");
        }
        return bg;
    }

    /** This process's name; before Android 9 there is no call for it, so from /proc. */
    static String process() {
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            String n = android.app.Application.getProcessName();
            return n == null ? "" : n;
        }
        try (java.io.FileInputStream in = new java.io.FileInputStream("/proc/self/cmdline")) {
            byte[] b = new byte[512];
            int n = in.read(b), i = 0;
            while (i < n && b[i] != 0) i++;
            return new String(b, 0, i, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    private Bg() { }
}

package io.github.rector_app.patcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import io.github.rector_app.engine.Bundle;
import io.github.rector_app.engine.PatchException;
import io.github.rector_app.engine.Patcher;
import io.github.rector_app.engine.Progress;
import io.github.rector_app.engine.Source;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Makes Rector in the background (foreground service, so Android keeps it alive), then starts the install. */
public final class PatchService extends Service {
    static final String CH_WORK = "work", CH_UPDATES = "updates";
    private static final int N_WORK = 1;
    static final int N_RESULT = 2;

    static void start(Context c) {
        if (State.phase == State.Phase.WORKING || State.phase == State.Phase.INSTALLING) return;
        State.phase = State.Phase.WORKING;
        State.step = 0;
        State.cancel = false;
        State.conflict = false;
        synchronized (State.class) { State.log.setLength(0); }
        State.changed();
        c.startForegroundService(new Intent(c, PatchService.class));
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        channels(this);
        Notification n = new Notification.Builder(this, CH_WORK)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(getString(R.string.n_working))
                .setContentIntent(openApp(this))
                .setOngoing(true)
                .setProgress(0, 0, true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(N_WORK, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(N_WORK, n);
        new Thread(this::run, "patch").start();
        return START_NOT_STICKY;
    }

    private void run() {
        PowerManager.WakeLock wl = ((PowerManager) getSystemService(POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rector:patch");
        wl.acquire(15 * 60 * 1000L);
        File work = new File(getCacheDir(), "work"), out = new File(getCacheDir(), "rector.apk");
        try {
            delete(work);
            work.mkdirs();
            out.delete();
            PackageInfo mi = Apps.info(this, Apps.MAGISTER);
            if (mi == null) throw new PatchException(PatchException.Reason.BAD_SOURCE, "Magister is not installed");
            ApplicationInfo ai = mi.applicationInfo;
            List<File> splits = new ArrayList<>();
            if (ai.splitSourceDirs != null) for (String s : ai.splitSourceDirs) splits.add(new File(s));
            Source src = new Source(new File(ai.sourceDir), splits, Apps.versionCode(mi));
            Bundle b = Bundles.best(this);
            Apps.Support sup = Apps.support(mi, b);
            if (sup != Apps.Support.OK) {
                State.log("Magister " + mi.versionName + " (" + Apps.versionCode(mi) + ") not supported: " + sup + ", bundle tested " + b.testedVersions);
                State.fail(sup == Apps.Support.NEW ? R.string.err_magister_new : R.string.err_magister_old, null);
                result(getString(R.string.n_failed));
                return;
            }
            State.log("installer " + version(this) + ", bundle " + b.version + ", Magister " + mi.versionName
                    + " (" + Apps.versionCode(mi) + "), Android " + Build.VERSION.SDK_INT + ", " + Build.MODEL);
            Patcher.patch(src, b, new AndroidArt(b.require("art/mark.png")), KeyStorage.getOrCreate(this), work, out, new Progress() {
                @Override public void step(int index, Patcher.Step step) {
                    State.step = index;
                    State.log("[" + step + "]");
                    State.changed();
                }
                @Override public void detail(String m) { State.log("  " + m); }
                @Override public boolean cancelled() { return State.cancel; }
            });
            delete(work);
            State.step = Patcher.STEPS.length;
            State.phase = State.Phase.INSTALLING;
            State.changed();
            install(out);
        } catch (PatchException e) {
            State.log(trace(e));
            int msg;
            switch (e.reason) {
                case SOURCE_CHANGED: msg = R.string.err_source_changed; break;
                case BAD_SOURCE: msg = R.string.err_bad_source; break;
                case BAD_BUNDLE: msg = R.string.err_bad_bundle; break;
                case NO_SPACE: msg = R.string.err_no_space; break;
                case CANCELLED: msg = R.string.err_cancelled; break;
                default: msg = full(e) ? R.string.err_no_space : R.string.err_internal;
            }
            State.fail(msg, null);
            result(getString(R.string.n_failed));
        } catch (Throwable e) {
            State.log(trace(e));
            State.fail(e instanceof OutOfMemoryError || full(e) ? R.string.err_no_space : R.string.err_internal, null);
            result(getString(R.string.n_failed));
        } finally {
            delete(work);
            if (State.phase == State.Phase.FAILED) out.delete();
            wl.release();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    /** Did it stop because the storage is full? (Android says that in different ways.) */
    private static boolean full(Throwable t) {
        for (int i = 0; t != null && i < 8; t = t.getCause(), i++) {
            String m = String.valueOf(t.getMessage());
            if (m.contains("ENOSPC") || m.contains("No space left") || m.contains("suitable internal storage") || m.contains("not enough space")) return true;
        }
        return false;
    }

    /** Hands the APK to Android's installer; InstallReceiver gets the outcome. */
    private void install(File apk) throws IOException {
        PackageInstaller pi = getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(Apps.RECTOR);
        p.setSize(apk.length());
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(p);
        State.session = id;
        State.confirm = null;
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream o = s.openWrite("base.apk", 0, apk.length())) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
                s.fsync(o);
            }
            Intent i = new Intent(this, InstallReceiver.class);
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(this, id, i, fl).getIntentSender());
        } catch (IOException | RuntimeException e) {
            pi.abandonSession(id);
            throw e;
        }
        State.log("install session " + id + " committed");
    }

    /** A notification when the result arrives while the screen isn't open. */
    void result(String title) { notify(this, title, null); }

    static void notify(Context c, String title, String body) {
        if (MainActivity.visible) return;
        channels(c);
        Notification.Builder n = new Notification.Builder(c, CH_UPDATES)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentIntent(openApp(c))
                .setAutoCancel(true);
        if (body != null) n.setContentText(body);
        try { c.getSystemService(NotificationManager.class).notify(N_RESULT, n.build()); } catch (SecurityException ignored) { }
    }

    static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH_WORK, c.getString(R.string.ch_work), NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CH_UPDATES, c.getString(R.string.ch_updates), NotificationManager.IMPORTANCE_DEFAULT));
    }

    static String version(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    /** This patcher's versionCode (major * 1000000 + minor * 1000 + test), compared with latest.json's "patcher". */
    static long versionCode(Context c) {
        try { return Apps.versionCode(c.getPackageManager().getPackageInfo(c.getPackageName(), 0)); } catch (Exception e) { return 0; }
    }

    static String trace(Throwable t) {
        StringWriter w = new StringWriter();
        t.printStackTrace(new PrintWriter(w));
        return w.toString();
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
        return o.toByteArray();
    }

    static void delete(File f) {
        File[] c = f.listFiles();
        if (c != null) for (File x : c) delete(x);
        f.delete();
    }
}

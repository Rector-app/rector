package io.github.rector_app.patcher;

import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/** The one patch run's state, kept in the process so the screen can come and go while the service works. */
final class State {
    enum Phase { IDLE, WORKING, INSTALLING, DONE, FAILED }

    static Phase phase = Phase.IDLE;
    /** Current step, 0..Patcher.STEPS.length (the last one is installing). */
    static int step;
    /** Failure: string resource id of the message, technical details, and whether an old Rector is in the way. */
    static int errorText;
    static String errorArg;
    static boolean conflict;
    static final StringBuilder log = new StringBuilder();
    static volatile boolean cancel;
    /** While installing: Android's question (it can be left without an answer), and the session it is about. */
    static volatile android.content.Intent confirm;
    static volatile int session, cancelled = -2;

    interface Listener { void changed(); }

    private static final List<Listener> listeners = new ArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    static void listen(Listener l) { listeners.add(l); }
    static void unlisten(Listener l) { listeners.remove(l); }

    /** Notifies the screen on the main thread. */
    static void changed() {
        main.post(() -> { for (Listener l : new ArrayList<>(listeners)) l.changed(); });
    }

    static synchronized void log(String s) {
        log.append(s).append('\n');
        if (log.length() > 200_000) log.delete(0, log.length() - 150_000);
    }

    static void fail(int text, String arg) {
        errorText = text;
        errorArg = arg;
        phase = Phase.FAILED;
        changed();
    }

    private State() { }
}

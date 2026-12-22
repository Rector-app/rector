package io.github.rector_app.engine;

/**
 * A patch run failed. {@link #reason} tells the UI which message to show; {@link #getMessage()} is
 * technical detail for the log ("anchor not found: HybridWebViewClient onPageFinished").
 * The engine never leaves a half-patched APK behind: the output file is only written at the end.
 */
public class PatchException extends Exception {
    public enum Reason {
        /** The original app changed in a way the bundle doesn't know (an anchor, class or assembly is missing). */
        SOURCE_CHANGED,
        /** The input APKs are not the expected app (wrong package, wrong signer, unreadable, no arm64). */
        BAD_SOURCE,
        /** The bundle is damaged or needs a newer patcher. */
        BAD_BUNDLE,
        /** Not enough storage or memory. */
        NO_SPACE,
        /** The user cancelled. */
        CANCELLED,
        /** Anything else (a bug). */
        INTERNAL
    }

    public final Reason reason;

    public PatchException(Reason reason, String message) { super(message); this.reason = reason; }
    public PatchException(Reason reason, String message, Throwable cause) { super(message, cause); this.reason = reason; }

    public static final class Cancelled extends PatchException {
        public Cancelled() { super(Reason.CANCELLED, "cancelled"); }
    }

    /** Throws {@link Cancelled} if the user cancelled. */
    public static void check(Progress p) throws Cancelled { if (p.cancelled()) throw new Cancelled(); }
}

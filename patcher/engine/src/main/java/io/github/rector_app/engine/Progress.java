package io.github.rector_app.engine;

/** Progress reporting from the engine to the UI (or the PC command line). Calls come from the patch thread. */
public interface Progress {
    /** A new step starts. {@code index} counts from 0 up to {@link Patcher#STEPS}.length - 1. */
    void step(int index, Patcher.Step step);
    /** Free-form detail line for logs ("classes2.dex: 3 classes hooked"). Never shown as an error. */
    void detail(String message);
    /** True when the user cancelled; long loops check this and throw {@link PatchException.Cancelled}. */
    boolean cancelled();

    Progress NONE = new Progress() {
        @Override public void step(int index, Patcher.Step step) { }
        @Override public void detail(String message) { }
        @Override public boolean cancelled() { return false; }
    };
}

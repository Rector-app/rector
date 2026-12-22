package androidx.activity;
public abstract class OnBackPressedCallback {
    public OnBackPressedCallback(boolean enabled) { }
    public abstract void handleOnBackPressed();
    public void handleOnBackStarted(BackEventCompat backEvent) { }
    public void handleOnBackProgressed(BackEventCompat backEvent) { }
    public void handleOnBackCancelled() { }
    public final boolean isEnabled() { return false; }
    public final void setEnabled(boolean enabled) { }
    public final void remove() { }
}

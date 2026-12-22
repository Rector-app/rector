package androidx.activity.result;
public abstract class ActivityResultLauncher<I> {
    public void launch(I input) { }
    public abstract void unregister();
}

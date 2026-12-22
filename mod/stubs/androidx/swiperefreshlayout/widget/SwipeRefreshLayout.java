package androidx.swiperefreshlayout.widget;
public class SwipeRefreshLayout extends android.view.ViewGroup {
    public interface OnRefreshListener { void onRefresh(); }
    public SwipeRefreshLayout(android.content.Context c) { super(c); }
    public void setOnRefreshListener(OnRefreshListener l) { }
    public void setRefreshing(boolean refreshing) { }
    public boolean isRefreshing() { return false; }
    public void setColorSchemeColors(int... colors) { }
    public void setProgressBackgroundColorSchemeColor(int color) { }
    public void setProgressViewOffset(boolean scale, int start, int end) { }
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) { }
}

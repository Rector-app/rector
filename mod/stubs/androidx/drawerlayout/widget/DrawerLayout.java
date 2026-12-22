package androidx.drawerlayout.widget;
public class DrawerLayout extends android.view.ViewGroup {
    public DrawerLayout(android.content.Context c) { super(c); }
    @Override protected void onLayout(boolean c, int l, int t, int r, int b) { }
    public interface DrawerListener {
        void onDrawerSlide(android.view.View drawerView, float slideOffset);
        void onDrawerOpened(android.view.View drawerView);
        void onDrawerClosed(android.view.View drawerView);
        void onDrawerStateChanged(int newState);
    }
    public void addDrawerListener(DrawerListener l) { }
    public boolean isDrawerOpen(int gravity) { return false; }
    public void removeDrawerListener(DrawerListener l) { }
    public void openDrawer(int gravity) { }
    public void closeDrawer(int gravity) { }
    public void setScrimColor(int color) { }
}

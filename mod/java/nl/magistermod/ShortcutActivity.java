package nl.magistermod;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/**
 * App shortcuts, widget and notification taps (mmplus://open/<menu item>): remember
 * which page to open, bring the app to the front and let the side menu open it as
 * soon as the app is ready (Sidebar.openWhenReady).
 */
public final class ShortcutActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Uri u = getIntent() == null ? null : getIntent().getData();
        String target = u == null ? null : u.getLastPathSegment();
        if (target != null) Sidebar.openWhenReady(target);
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(launch);
        }
        finish();
        overridePendingTransition(0, 0);
    }
}

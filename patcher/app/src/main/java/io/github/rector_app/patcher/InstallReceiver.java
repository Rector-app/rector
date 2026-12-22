package io.github.rector_app.patcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

import java.io.File;

/** Outcome of the install session. */
public final class InstallReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        State.log("install status " + status + (msg != null ? ": " + msg : ""));
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                State.confirm = confirm;
                if (MainActivity.visible) {
                    try { c.startActivity(confirm); } catch (RuntimeException e) { State.log("confirm: " + e); }
                } else {
                    // Android won't open it from the background: the screen does when it comes back
                    MainActivity.pendingConfirm = confirm;
                    PatchService.notify(c, c.getString(R.string.n_ready), c.getString(R.string.n_ready_body));
                }
                State.changed();
            }
            return;
        }
        MainActivity.pendingConfirm = null;
        State.confirm = null;
        if (i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) == State.cancelled) return;       // in the app
        new File(c.getCacheDir(), "rector.apk").delete();
        switch (status) {
            case PackageInstaller.STATUS_SUCCESS:
                try { UpdateCheck.tell(c); } catch (RuntimeException e) { State.log("tell: " + e); }
                State.phase = State.Phase.DONE;
                State.changed();
                PatchService.notify(c, c.getString(R.string.done_title), null);
                return;
            case PackageInstaller.STATUS_FAILURE_ABORTED: State.fail(R.string.err_install_aborted, null); return;
            case PackageInstaller.STATUS_FAILURE_STORAGE: State.fail(R.string.err_install_storage, null); return;
            case PackageInstaller.STATUS_FAILURE_BLOCKED: State.fail(R.string.err_install_blocked, null); return;
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                if (msg != null && msg.contains("DOWNGRADE")) { State.fail(R.string.err_install, msg); return; }
                State.conflict = true;
                State.fail(R.string.err_conflict, null);
                return;
            default:
                State.fail(R.string.err_install, msg != null ? msg : String.valueOf(status));
        }
    }
}

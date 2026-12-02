package com.android.systemui.lockglymps;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

/**
 * Boot receiver to start LockGlympsService on device boot.
 */
public class LockGlympsBootReceiver extends BroadcastReceiver {
    private static final String TAG = "LockGlympsBootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        final String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            int enabled = Settings.System.getIntForUser(
                    context.getContentResolver(),
                    Settings.System.LOCK_GLYMPS_ENABLED,
                    0,
                    UserHandle.USER_CURRENT);

            if (enabled == 1) {
                try {
                    Intent serviceIntent = new Intent(context, LockGlympsService.class);
                    context.startService(serviceIntent);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Unable to start LockGlympsService on boot", e);
                }
            }
        }
    }
}

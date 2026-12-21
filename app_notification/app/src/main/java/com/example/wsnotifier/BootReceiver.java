package com.example.wsnotifier;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Restarts the WebSocket service after reboot or app update, if it was running before.
 *
 * Android calls this class by itself; it is registered in AndroidManifest.xml for two
 * system broadcasts:
 *   BOOT_COMPLETED      - the phone has finished starting
 *   MY_PACKAGE_REPLACED - a new version of this app was installed (which stops the service)
 *
 * Android does not deliver these broadcasts to an app the user has force-stopped,
 * until the user opens the app again.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        // Only restart if the user had pressed Start (and not Stop) and an address is saved.
        if ((Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))
                && Prefs.enabled(context)
                && !Prefs.url(context).isEmpty()) {
            WebSocketService.start(context, Prefs.url(context));
        }
    }
}

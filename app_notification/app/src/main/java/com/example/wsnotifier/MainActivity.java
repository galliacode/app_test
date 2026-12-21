package com.example.wsnotifier;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The app's only screen: enter the WebSocket address, start or stop the background
 * service, and hide the service's status-bar icon.
 *
 * The screen only stores settings and starts/stops {@link WebSocketService}. The
 * connection itself lives in the service, so this screen can be closed at any time.
 * Its layout is res/layout/activity_main.xml.
 */
public class MainActivity extends Activity {

    /** Text box holding the WebSocket address. */
    private EditText urlInput;
    /** Line of text under the buttons that says what the service is doing. */
    private TextView status;

    /** Called when the screen is created: build the layout and wire up the buttons. */
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        urlInput = findViewById(R.id.url);
        status = findViewById(R.id.status);
        urlInput.setText(Prefs.url(this));   // show the address saved last time

        findViewById(R.id.start).setOnClickListener(v -> startService());
        findViewById(R.id.stop).setOnClickListener(v -> stopService());
        findViewById(R.id.hide_icon).setOnClickListener(v -> hideServiceIcon());

        // The channels must exist before their settings page can be opened.
        WebSocketService.createChannels(this);

        // Android 13+: notifications need a runtime permission.
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    /**
     * Called every time the screen comes to the front, including when the user
     * returns from a system dialog or settings page.
     */
    @Override
    protected void onResume() {
        super.onResume();
        // Re-applies the mode (e.g. after the user allowed background running) and
        // brings the service back if something stopped it.
        if (Prefs.enabled(this) && !Prefs.url(this).isEmpty()) {
            WebSocketService.start(this, Prefs.url(this));
        }
        refreshStatus();
    }

    /** "Start service" button: save the address and start (or re-point) the service. */
    private void startService() {
        String url = urlInput.getText().toString().trim();
        if (!url.startsWith("ws://") && !url.startsWith("wss://")) {
            Toast.makeText(this, "URL must start with ws:// or wss://", Toast.LENGTH_SHORT).show();
            return;
        }
        // Saved so the service can be started again after a reboot (see BootReceiver).
        Prefs.setUrl(this, url);
        Prefs.setEnabled(this, true);
        WebSocketService.start(this, url);
        refreshStatus();
        // Not yet allowed to run hidden: ask now, so the status-bar icon goes away.
        if (!WebSocketService.canRunHidden(this)) hideServiceIcon();
    }

    /** "Stop service" button: stop the service and do not restart it after a reboot. */
    private void stopService() {
        Prefs.setEnabled(this, false);
        stopService(new Intent(this, WebSocketService.class));
        refreshStatus();
    }

    /**
     * "Hide service icon" button.
     * Asks Android to let the app run in the background. Once allowed, the service
     * needs no notification, so nothing shows in the status bar (see onResume).
     */
    private void hideServiceIcon() {
        if (WebSocketService.canRunHidden(this)) {
            Toast.makeText(this, "The service is already hidden", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            // System dialog: "Let app always run in background?"
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException e) {
            openServiceChannelSettings();   // this device has no such dialog
        }
    }

    /** Fallback: the user can switch off the service's notification channel instead. */
    private void openServiceChannelSettings() {
        startActivity(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                .putExtra(Settings.EXTRA_CHANNEL_ID, WebSocketService.CHANNEL_SERVICE));
        Toast.makeText(this, "Turn this off to hide the service icon", Toast.LENGTH_LONG).show();
    }

    /**
     * Updates the status line. It shows what the user asked for (started or stopped)
     * and the mode; it does not know whether the server is reachable right now.
     */
    private void refreshStatus() {
        if (!Prefs.enabled(this)) {
            status.setText("Service stopped.");
        } else if (WebSocketService.canRunHidden(this)) {
            status.setText("Running hidden. The status bar stays empty until a message arrives.\n"
                    + "You can close this app.");
        } else {
            status.setText("Running, but Android shows a service icon in the status bar.\n"
                    + "Tap \"Hide service icon\" and choose Allow to remove it.");
        }
    }
}

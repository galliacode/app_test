package com.example.wsnotifier;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import org.json.JSONObject;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * Background service that keeps a WebSocket open and turns every incoming
 * message into a notification.
 *
 * Two modes:
 *
 * Hidden (app is exempt from battery optimization): a plain background service with
 * no notification at all, so the status bar stays empty until a message arrives.
 * Android only lets exempt apps keep such a service. It also stops protecting a
 * service that has been idle for 30 minutes, so the service re-starts itself every
 * few minutes, and it lives in its own process (":ws") because Android gives no
 * protection to a service whose process has shown a screen.
 *
 * Foreground (not exempt): a foreground service, which Android forces to show a
 * notification and a status-bar icon.
 *
 * Threading: OkHttp calls the WebSocket listener on its own background threads.
 * Everything that changes the service's state is passed to the main thread through
 * {@link #handler}, so the fields below need no locks.
 */
public class WebSocketService extends Service {

    /** Tag for log lines (view them with: adb logcat -s WsNotifier). */
    private static final String TAG = "WsNotifier";

    // Intent actions and extras this service understands. See onStartCommand().
    /** "Start, or update the URL and mode". Sent by start(). */
    private static final String ACTION_START = "com.example.wsnotifier.START";
    /** "Nothing to do, just count as activity". Sent by keepAlive() to itself. */
    private static final String ACTION_KEEPALIVE = "com.example.wsnotifier.KEEPALIVE";
    /** String extra: the WebSocket address to connect to. */
    private static final String EXTRA_URL = "url";
    /** Boolean extra: true = foreground mode (with notification), false = hidden mode. */
    private static final String EXTRA_FOREGROUND = "foreground";
    /** How often the hidden service pokes itself. Must stay well below Android's 30 minutes. */
    private static final long KEEPALIVE_MS = 10 * 60_000;

    /** Notification channel of the foreground-mode "Listening for messages" notification. */
    static final String CHANNEL_SERVICE = "service_silent";
    /** Notification channel of the message notifications the user actually wants to see. */
    private static final String CHANNEL_MESSAGES = "messages";
    /** Fixed id of the foreground-mode notification. Message ids never use this value. */
    private static final int SERVICE_NOTIFICATION_ID = 1;
    /** Longest wait between two reconnect attempts. */
    private static final long MAX_BACKOFF_MS = 60_000;

    /**
     * Id for the next message notification. Every message gets its own id, so a new
     * message does not replace an older one.
     * Seeded from the clock so ids are not reused when the process restarts.
     */
    private final AtomicInteger nextMessageId =
            new AtomicInteger((int) (System.currentTimeMillis() / 1000 % 1_000_000_000) + 100);

    /** Runs code on the main thread, now (post) or later (postDelayed). */
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Delayed job: try to connect again. Kept in a field so it can be cancelled. */
    private final Runnable reconnectTask = this::connect;
    /** Delayed job: the periodic keep-alive of hidden mode. */
    private final Runnable keepAliveTask = this::keepAlive;

    /** HTTP client that creates the WebSocket. One instance for the service's lifetime. */
    private OkHttpClient client;
    /** The current connection, or null while disconnected. Touched only on the main thread. */
    private WebSocket socket;
    /** Address we are (or should be) connected to. */
    private String url = "";
    /** Failed attempts in a row; makes the wait before the next attempt longer. */
    private int retryCount;
    /** False until the first start and after onDestroy; stops late callbacks from reconnecting. */
    private boolean running;
    private NotificationManager nm;
    /** Tells us when the network comes back. Unregistered in onDestroy. */
    private ConnectivityManager.NetworkCallback networkCallback;

    // ---------------------------------------------------------------- Lifecycle

    /** Called once when Android creates the service, before the first onStartCommand. */
    @Override
    public void onCreate() {
        super.onCreate();
        nm = getSystemService(NotificationManager.class);
        createChannels(this);
        client = new OkHttpClient.Builder()
                // Send a ping every 30 s: keeps routers from dropping an idle
                // connection, and a missing reply tells us the connection is dead.
                .pingInterval(30, TimeUnit.SECONDS)
                // 0 = never time out while waiting for the next message.
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build();
        registerNetworkCallback();
    }

    /** True when Android lets this app keep a service running without a notification. */
    static boolean canRunHidden(Context context) {
        return context.getSystemService(PowerManager.class)
                .isIgnoringBatteryOptimizations(context.getPackageName());
    }

    /**
     * Starts the service, or updates its URL and mode if it is already running.
     * This is the only way the rest of the app starts the service.
     */
    static void start(Context context, String url) {
        Intent i = new Intent(context, WebSocketService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_URL, url);

        // Preferred: hidden mode, a plain service with no notification.
        if (canRunHidden(context)) {
            try {
                context.startService(i.putExtra(EXTRA_FOREGROUND, false));
                return;
            } catch (IllegalStateException e) {
                // Android refused a background start; fall through to foreground mode.
                Log.w(TAG, "Hidden start refused, using a foreground service", e);
            }
        }

        // Fallback: foreground mode. After startForegroundService() the service must
        // call startForeground() within a few seconds, which setMode(true) does.
        try {
            context.startForegroundService(i.putExtra(EXTRA_FOREGROUND, true));
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not start the service", e);
        }
    }

    /**
     * Called for every startService()/startForegroundService() call, and with a null
     * intent when Android restarts the service after killing its process.
     */
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();

        // Our own keep-alive: being delivered is all it needs to do.
        if (ACTION_KEEPALIVE.equals(action) && running) return START_STICKY;

        boolean foreground;
        String newUrl;
        if (ACTION_START.equals(action)) {
            // Normal start from the screen or the boot receiver.
            foreground = intent.getBooleanExtra(EXTRA_FOREGROUND, true);
            newUrl = intent.getStringExtra(EXTRA_URL);
        } else {
            // Android restarted us after killing the process. The settings are only
            // read here, in a fresh process, because the app's screen runs in another
            // process and changes it makes later would not be seen.
            foreground = !canRunHidden(this);
            newUrl = Prefs.url(this);
        }
        if (newUrl == null) newUrl = "";

        setMode(foreground);
        running = true;

        // A different address: drop the old connection so we connect to the new one.
        if (!newUrl.equals(url) && socket != null) {
            socket.close(1000, "url changed");   // 1000 = normal closure
            socket = null;
        }
        url = newUrl;

        // Not connected (first start, new address, or waiting to retry): connect now.
        // If we are already connected to this address, nothing happens.
        if (socket == null) {
            handler.removeCallbacks(reconnectTask);
            retryCount = 0;
            connect();
        }
        return START_STICKY; // system recreates the service if it gets killed
    }

    /** Called when the service is stopped (the Stop button) or shut down by Android. */
    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);   // cancel reconnect and keep-alive jobs
        if (socket != null) socket.close(1000, "service stopped");
        socket = null;
        if (networkCallback != null) {
            getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback);
        }
        client.dispatcher().executorService().shutdown();   // stop OkHttp's threads
        super.onDestroy();
    }

    /** Nothing binds to this service; it is only started. */
    @Override
    public IBinder onBind(Intent intent) { return null; }

    // ---------------------------------------------------------------- WebSocket

    /** Opens the WebSocket. Returns at once; the result arrives in {@link Listener}. */
    private void connect() {
        if (!running) return;
        if (url.isEmpty()) { stopSelf(); return; }   // nothing to connect to

        try {
            Request request = new Request.Builder().url(url).build();
            socket = client.newWebSocket(request, new Listener());
        } catch (IllegalArgumentException e) {
            // The address is not a valid URL. Retrying cannot help, so stop.
            Log.w(TAG, "Bad WebSocket URL", e);
            stopSelf();
        }
    }

    // --------------------------------------------------------------------- Mode

    /** Switches between foreground mode (true) and hidden mode (false). */
    private void setMode(boolean foreground) {
        handler.removeCallbacks(keepAliveTask);
        if (foreground) {
            try {
                goForeground();
                return;   // a foreground service is protected by Android: no keep-alive needed
            } catch (RuntimeException e) {
                // Android refuses this when it restarts us in the background.
                Log.w(TAG, "Foreground refused, running hidden", e);
            }
        } else {
            // Leave foreground mode (if we were in it) and remove its notification.
            stopForeground(STOP_FOREGROUND_REMOVE);
        }
        handler.postDelayed(keepAliveTask, KEEPALIVE_MS);
    }

    /** Hidden mode only: counts as service activity, which keeps Android from freezing us. */
    private void keepAlive() {
        if (!running) return;
        try {
            startService(new Intent(this, WebSocketService.class).setAction(ACTION_KEEPALIVE));
        } catch (RuntimeException e) {
            Log.w(TAG, "Keep-alive refused", e);
        }
        handler.postDelayed(keepAliveTask, KEEPALIVE_MS);   // and again in 10 minutes
    }

    /**
     * The connection was lost or could not be opened: try again later.
     * The wait doubles each time (1 s, 2 s, 4 s ... up to 60 s) so a server that is
     * down is not flooded with attempts.
     */
    private void scheduleReconnect(WebSocket failed) {
        if (failed != socket) return;   // an old socket we already replaced
        socket = null;
        if (!running) return;
        long delay = Math.min(MAX_BACKOFF_MS, 1000L << Math.min(retryCount, 6));
        retryCount++;
        handler.removeCallbacks(reconnectTask);
        handler.postDelayed(reconnectTask, delay);
    }

    /**
     * Receives WebSocket events from OkHttp. These methods run on OkHttp's threads,
     * so anything that touches the service's fields goes through handler.post().
     */
    private class Listener extends WebSocketListener {
        /** Connected: the next failure starts again with a short wait. */
        @Override public void onOpen(WebSocket ws, Response response) {
            handler.post(() -> retryCount = 0);
        }

        /** A text message arrived. */
        @Override public void onMessage(WebSocket ws, String text) {
            showMessage(text);
        }

        /** A binary message arrived: treat its bytes as UTF-8 text. */
        @Override public void onMessage(WebSocket ws, ByteString bytes) {
            showMessage(bytes.utf8());
        }

        /** The server wants to close: agree, then onClosed follows. */
        @Override public void onClosing(WebSocket ws, int code, String reason) {
            ws.close(1000, null);
        }

        /** Closed cleanly by the server. */
        @Override public void onClosed(WebSocket ws, int code, String reason) {
            handler.post(() -> scheduleReconnect(ws));
        }

        /** Could not connect, or the connection broke (network lost, ping not answered). */
        @Override public void onFailure(WebSocket ws, Throwable t, Response response) {
            handler.post(() -> scheduleReconnect(ws));
        }
    }

    /** Reconnect immediately when the network comes back instead of waiting for backoff. */
    private void registerNetworkCallback() {
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                handler.post(() -> {
                    if (running && socket == null) {
                        handler.removeCallbacks(reconnectTask);
                        retryCount = 0;
                        connect();
                    }
                });
            }
        };
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(networkCallback);
    }

    // ------------------------------------------------------------ Notifications

    /**
     * Creates the two notification channels. Android requires every notification to
     * belong to a channel; the user can change each channel's sound, pop-up and
     * visibility in the system settings. Calling this again changes nothing.
     */
    static void createChannels(Context context) {
        // Channel 1: the foreground-mode service notification. As quiet as allowed.
        NotificationChannel silent = new NotificationChannel(
                CHANNEL_SERVICE, "Background service", NotificationManager.IMPORTANCE_MIN);
        silent.setDescription("Only used when the app is not allowed to run in the background. You can turn this channel off.");
        silent.setShowBadge(false);
        silent.setSound(null, null);
        silent.enableVibration(false);
        silent.setLockscreenVisibility(Notification.VISIBILITY_SECRET);

        // Channel 2: received messages. HIGH = status-bar icon, sound and a pop-up.
        NotificationChannel messages = new NotificationChannel(
                CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH);
        messages.setDescription("Messages received over WebSocket");

        NotificationManager nm = context.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(silent);
        nm.createNotificationChannel(messages);
    }

    /** Foreground mode: shows the "Listening for messages" notification Android demands. */
    private void goForeground() {
        Notification n = new Notification.Builder(this, CHANNEL_SERVICE)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle("Listening for messages")
                .setOngoing(true)      // cannot be swiped away
                .setGroup("service")   // keep it out of the messages group
                .setShowWhen(false)    // no timestamp
                .setVisibility(Notification.VISIBILITY_SECRET)   // not on the lock screen
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            // Android 14+ wants the service type; it must match the manifest.
            startForeground(SERVICE_NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(SERVICE_NOTIFICATION_ID, n);
        }
    }

    /**
     * Shows one received message as a notification.
     * Accepts plain text, or JSON such as {"title":"Hello","body":"World"}
     * (also "message" / "text" for the body).
     */
    private void showMessage(String raw) {
        // Defaults for plain text: app name as the title, the whole message as the body.
        String title = getString(R.string.app_name);
        String body = raw;
        try {
            JSONObject json = new JSONObject(raw);
            title = json.optString("title", title);
            body = json.optString("body", json.optString("message", json.optString("text", raw)));
        } catch (Exception ignored) {
            // not JSON: show as plain text
        }

        // Tapping the notification opens the app's screen.
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification n = new Notification.Builder(this, CHANNEL_MESSAGES)
                .setSmallIcon(android.R.drawable.stat_notify_chat)   // the status-bar icon
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))   // long text can expand
                .setAutoCancel(true)   // disappears when tapped
                .setContentIntent(open)
                .build();
        nm.notify(nextMessageId.getAndIncrement(), n);
    }
}

package com.example.wsnotifier;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The app's saved settings. They survive closing the app and restarting the phone.
 *
 * Android keeps them in a small private file (SharedPreferences) that only this app
 * can read. All methods are static, so the class is used as Prefs.url(context) etc.
 *
 * The settings are written only by the screen (MainActivity). The service runs in
 * another process and reads them only when that process has just started, because a
 * running process does not see changes another process makes to this file.
 */
final class Prefs {
    /** Name of the settings file. */
    private static final String FILE = "ws_prefs";
    /** Key of the WebSocket address. */
    private static final String KEY_URL = "url";
    /** Key of the "user wants the service running" flag. */
    private static final String KEY_ENABLED = "enabled";

    /** Not meant to be instantiated: only static methods. */
    private Prefs() {}

    /** Opens the settings file. */
    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** The saved WebSocket address, or "" if none was saved yet. */
    static String url(Context c) { return sp(c).getString(KEY_URL, ""); }
    /** Saves the WebSocket address. */
    static void setUrl(Context c, String url) { sp(c).edit().putString(KEY_URL, url).apply(); }

    /** True while the user wants the service running (used to restart it after reboot). */
    static boolean enabled(Context c) { return sp(c).getBoolean(KEY_ENABLED, false); }
    /** Set by the Start button (true) and the Stop button (false). */
    static void setEnabled(Context c, boolean on) { sp(c).edit().putBoolean(KEY_ENABLED, on).apply(); }
}

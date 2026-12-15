package dev.jason.gboardpatches.extension.emojibar;

import android.content.Context;
import android.preference.PreferenceManager;
import android.view.View;

import java.lang.reflect.Method;

/**
 * Keeps Gboard's emoji fast-access row mounted while the keyboard itself stays on screen, and lets
 * the user show that row in every app instead of the stock package whitelist.
 *
 * <p>Stock Gboard tears the row down on every keyboard-context change (globe key or spacebar
 * language swipe) and animates it back in right afterwards, which reads as a flicker. While the
 * keyboard view is still attached and shown the row controller is left untouched, so the switch
 * only repopulates the emoji list.
 *
 * <p>Stock Gboard also activates the fast-access bar extension only for a fixed list of messaging
 * apps. {@link #whitelistOrAllApps(boolean)} lets the user opt into every app from the same Gboard
 * settings screen that hosts the emoji row toggle.
 */
public final class GboardEmojiFastAccessRowRuntime {
    /** Boolean written by the "Show in all apps" switch on the Gboard emoji settings screen. */
    public static final String ALL_APPS_PREFERENCE_KEY = "rambler_emoji_row_all_apps";

    private static volatile Context applicationContext;

    private GboardEmojiFastAccessRowRuntime() {
    }

    /**
     * Closes the row controller only when the keyboard it belongs to is no longer on screen.
     *
     * @param rowController stock row controller (an {@link AutoCloseable} that runs the collapse)
     * @param keyboardView stock keyboard view hosting the row
     */
    public static void closeUnlessKeyboardVisible(Object rowController, View keyboardView) {
        if (rowController == null) {
            return;
        }
        if (isKeyboardShown(keyboardView)) {
            return;
        }
        if (!(rowController instanceof AutoCloseable)) {
            return;
        }
        try {
            ((AutoCloseable) rowController).close();
        } catch (Exception ignored) {
            // A failing stock collapse must never break keyboard teardown.
        }
    }

    public static boolean isKeyboardShown(View keyboardView) {
        if (keyboardView == null) {
            return false;
        }
        if (!keyboardView.isAttachedToWindow()) {
            return false;
        }
        if (keyboardView.getWindowVisibility() != View.VISIBLE) {
            return false;
        }
        return keyboardView.isShown();
    }

    /**
     * Stock "is this app allowed to show the emoji row" answer, extended by the user preference.
     *
     * @param stockWhitelisted stock package-whitelist verdict for the focused editor
     * @return {@code true} when the row may be activated for the focused editor
     */
    public static boolean whitelistOrAllApps(boolean stockWhitelisted) {
        if (stockWhitelisted) {
            return true;
        }
        return isAllAppsEnabled();
    }

    /** Whether the user asked for the emoji row in every app. */
    @SuppressWarnings("deprecation")
    public static boolean isAllAppsEnabled() {
        Context context = applicationContext();
        if (context == null) {
            return false;
        }
        try {
            // AndroidX preference persistence and Gboard's own preference layer both resolve to
            // the same default preference file, so the switch written on the Gboard emoji screen
            // is the value read here.
            return PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(ALL_APPS_PREFERENCE_KEY, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Context applicationContext() {
        Context cached = applicationContext;
        if (cached != null) {
            return cached;
        }
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method currentApplication = activityThread.getMethod("currentApplication");
            Object application = currentApplication.invoke(null);
            if (application instanceof Context) {
                Context context = (Context) application;
                applicationContext = context;
                return context;
            }
        } catch (Throwable ignored) {
            // Fall through: the caller treats a missing context as "preference off".
        }
        return null;
    }
}

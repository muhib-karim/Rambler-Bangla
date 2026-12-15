package dev.jason.gboardpatches.extension.emojibar;

import android.content.Context;
import android.preference.PreferenceManager;
import android.view.View;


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
 * apps. {@link #whitelistOrAllApps(boolean, Context)} lets the user opt into every app from the
 * same Gboard settings screen that hosts the emoji row toggle.
 */
public final class GboardEmojiFastAccessRowRuntime {
    /** Boolean written by the "Show in all apps" switch on the Gboard emoji settings screen. */
    public static final String ALL_APPS_PREFERENCE_KEY = "rambler_emoji_row_all_apps";

    /**
     * Obfuscated class name of Gboard 18.5.4's preference singleton. Gboard settings fragments
     * install a PreferenceDataStore over it, so writes from the settings screen land there.
     */
    private static final String GBOARD_PREFERENCES_CLASS = "qvt";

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
     * @param context Gboard context supplied by the extension activation call site
     * @return {@code true} when the row may be activated for the focused editor
     */
    public static boolean whitelistOrAllApps(boolean stockWhitelisted, Context context) {
        if (stockWhitelisted) {
            return true;
        }
        return isAllAppsEnabled(context);
    }

    /** Whether the user asked for the emoji row in every app. */
    @SuppressWarnings("deprecation")
    public static boolean isAllAppsEnabled(Context context) {
        if (context == null) {
            return false;
        }
        Boolean stored = readFromGboardPreferences(context);
        if (stored != null) {
            return stored;
        }
        try {
            return PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(ALL_APPS_PREFERENCE_KEY, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Boolean readFromGboardPreferences(Context context) {
        try {
            Class<?> preferencesClass = Class.forName(GBOARD_PREFERENCES_CLASS);
            Object preferences = preferencesClass
                .getMethod("I", Context.class)
                .invoke(null, context);
            if (preferences == null) {
                return null;
            }
            Object value = preferencesClass
                .getMethod("k", String.class, boolean.class)
                .invoke(preferences, ALL_APPS_PREFERENCE_KEY, false);
            return value instanceof Boolean ? (Boolean) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}

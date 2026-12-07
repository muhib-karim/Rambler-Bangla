package dev.abotmaker.ramblerenhancements;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Conflict-free runtime flag controller invoked from Gboard's internal flag resolution method
 * ({@code oki.x()} in 18.5.4) so that GboardWu's {@code oki.g()} hook remains completely untouched.
 *
 * <p>Only flags belonging to patches selected at Morphe patch time
 * ({@link RamblerDynamicConfig}{@code .FEATURE_*}) are modified. Live user toggles
 * (Append-only dictation, Cursor-aware editing, App context) immediately recompute and notify
 * cached flag instances without needing a Gboard restart.</p>
 */
public final class RamblerFlagRuntime {
    private static final String TAG = "RamblerEnhancements";

    // Core Rambler+ / Agentic Dictation enablement flags (ensures ModuleManager always loads
    // AgenticDictationExtension and Voice typing -> Rambler+ activates immediately)
    public static final String ENABLE_AGENTIC_DICTATION_FLAG = "enable_agentic_dictation";
    public static final String CONFIG_AGENTIC_DICTATION_FLAG = "config_agentic_dictation";
    public static final String ENABLE_JETSON_IN_TOOLBAR_FLAG = "enable_jetson_in_toolbar";
    public static final String ENABLE_RAMBLER_AL_TOOLBAR_FLAG = "enable_rambler_al_toolbar";
    public static final String ENABLE_RAMBLER_TOOLBAR_AT_CURSOR_FLAG =
            "enable_rambler_toolbar_at_cursor_position";
    public static final String AD_ACTIVATION_TYPE_FLAG = "ad_activation_type";

    // nl-morphe-patches Rambler toolbar, revert & quick-paste extras (verified in 18.5.4)
    public static final String RAMBLER_OVERFLOW_MENU_FLAG =
            "enable_rambler_al_toolbar_overflow_menu";
    public static final String RAMBLER_PRESERVE_REWRITTEN_FLAG =
            "rambler_preserve_rewritten_text_on_revert";
    public static final String QUICK_PASTE_DIRECT_CHIP_FLAG =
            "enable_system_clipboard_direct_paste_for_quick_paste";
    public static final String EMAIL_PROVIDER_COMPLETION_FLAG =
            "enable_email_provider_completion";

    // Custom instructions
    public static final String CUSTOM_INSTRUCTION_FLAG =
            "agentic_dictation_enable_custom_instruction";

    // Personal dictionary (UserFeatureCache MUSE_STATS)
    public static final String SHOW_DICTIONARY_SETTINGS_FLAG = "show_rambler_dict_settings";
    public static final String SHOW_CLEAR_ALL_FLAG = "show_clear_all_corrected_words_settings";
    public static final String SEND_WORDS_FLAG = "enable_user_contact_biasing";
    public static final String FEATURE_CACHE_FLAG = "enable_user_feature_cache";
    /** Rambler settings layout that links the voice correction list screen (upstream parity). */
    public static final String CORRECTION_LIST_SETTING_FLAG =
            "enable_rambler_voice_correction_list_setting";
    /** Import (add words) and export menu of the voice correction list (upstream parity). */
    public static final String CORRECTION_LIST_IMPORT_EXPORT_FLAG =
            "enable_rambler_voice_correction_list_import_export";

    // Cursor-aware & append-only editing
    public static final String CURSOR_AWARENESS_FLAG = "jetson_enable_cursor_awareness";
    public static final String SELECTED_TEXT_ONLY_FLAG =
            "jetson_send_only_selected_text_if_present";
    public static final String RESELECT_AFTER_EDIT_FLAG = "jetson_reselect_after_edit";
    public static final String SURROUNDING_TEXT_LIMIT_FLAG =
            "jetson_surrounding_text_length_limit";

    // App context
    public static final String APP_CONTEXT_FLAG = "agentic_dictation_enable_app_info_context";

    // Reliability & session duration (v1.2.0 Productivity Tools)
    public static final String AUTO_PARALLEL_RETRY_FLAG =
            "agentic_dictation_enable_auto_parallel_retry";
    public static final String PCM_AUDIO_CACHING_FLAG =
            "enable_pcm_audio_caching_for_offline_fallback";
    public static final String DEFER_ERROR_PROPAGATION_FLAG =
            "jetson_defer_error_propagation_on_network_failure";
    public static final String MAX_SESSION_DURATION_FLAG =
            "jetson_max_session_duration_seconds";
    public static final String TIMEOUT_WARNING_FLAG = "jetson_timeout_warning_seconds";

    // Native Voice Toolbar & Direct-to-Dictation flags (Voice Orb v37.3.0)
    public static final String CONFIG_GLOBAL_DIRECT_TO_DICTATION_FLAG =
            "config_global_direct_to_dictation";
    public static final String SHOW_DIRECT_TO_DICTATION_ACCESS_POINT_FLAG =
            "show_direct_to_dictation_access_point";
    public static final String ENABLE_VOICE_WIDGET_FLAG = "enable_voice_widget";
    public static final String ENABLE_ACTION_KEY_ON_VOICE_TOOLBAR_FLAG =
            "enable_action_key_on_voice_toolbar";
    public static final String GRADIENT_ANIMATION_ON_COLLAPSE_BUTTON_FLAG =
            "gradient_animation_on_collapse_button";
    public static final String AUTO_COLLAPSE_KEYBOARD_ON_MIC_FLAG =
            "auto_collapse_keyboard_on_first_mic_tap";
    public static final String ENABLE_GLOBAL_DIRECT_TO_VOICE_TOOLBAR_FLAG =
            "enable_global_direct_to_voice_toolbar";

    private static final int MAX_FLAG_HANDLES_CACHE = 64;

    private static final Object FLAG_CACHE_LOCK = new Object();
    private static final WeakHashMap<Object, String> LIVE_TOGGLE_FLAGS =
            new WeakHashMap<Object, String>();
    private static final ConcurrentHashMap<Class<?>, FlagHandles> HANDLES_CACHE =
            new ConcurrentHashMap<Class<?>, FlagHandles>();
    private static final AtomicLong HANDLE_RESOLUTION_COUNT = new AtomicLong(0L);
    private static final AtomicBoolean CONTEXT_HYDRATED = new AtomicBoolean(false);
    private static final AtomicBoolean GBOARD_LISTENER_ATTACHED = new AtomicBoolean(false);
    private static final AtomicBoolean PREF_LISTENER_ATTACHED = new AtomicBoolean(false);
    private static final AtomicBoolean RAMBLER_PREF_LISTENER_ATTACHED = new AtomicBoolean(false);
    private static final AtomicBoolean GBOARD_BACKING_LISTENER_ATTACHED = new AtomicBoolean(false);
    private static final ThreadLocal<Boolean> ATTACHING_LISTENERS = new ThreadLocal<Boolean>();

    private static volatile Context applicationContext;
    private static volatile String activePackageName;
    private static volatile SharedPreferences registeredDefaultPrefs;
    private static volatile SharedPreferences registeredRamblerPrefs;
    private static volatile SharedPreferences registeredGboardBackingPrefs;
    private static volatile SharedPreferences.OnSharedPreferenceChangeListener livePrefListener;
    private static volatile SharedPreferences.OnSharedPreferenceChangeListener ramblerPrefListener;
    private static volatile SharedPreferences.OnSharedPreferenceChangeListener gboardBackingPrefListener;

    // Listener-invalidated volatile caches for matched runtime toggles/hidden flags.
    private static final AtomicLong CACHE_GENERATION = new AtomicLong(0L);
    private static volatile Boolean cachedUseDictionaryWords;
    private static volatile Boolean cachedAppendOnly;
    private static volatile Boolean cachedCursorEditing;
    private static volatile Boolean cachedReselectAfterEdit;
    private static volatile Boolean cachedAppContext;
    private static volatile Boolean cachedAutoParallelRetry;
    private static volatile Integer cachedMaxSessionSeconds;
    private static volatile Boolean cachedNativeVoiceToolbar;
    private static volatile Boolean cachedAutoCollapseOnMic;
    private static volatile Boolean cachedDirectToVoiceToolbar;
    private static final ConcurrentHashMap<String, Boolean> CACHED_HIDDEN_FLAGS =
            new ConcurrentHashMap<String, Boolean>();

    private static volatile Boolean useDictionaryWordsOverrideForTesting;
    private static volatile Boolean appendOnlyOverrideForTesting;
    private static volatile Boolean cursorEditingOverrideForTesting;
    private static volatile Boolean reselectAfterEditOverrideForTesting;
    private static volatile Boolean appContextOverrideForTesting;
    private static volatile Boolean autoParallelRetryOverrideForTesting;
    private static volatile Integer maxSessionSecondsOverrideForTesting;
    private static volatile Boolean nativeVoiceToolbarOverrideForTesting;
    private static volatile Boolean autoCollapseOnMicOverrideForTesting;
    private static volatile Boolean directToVoiceToolbarOverrideForTesting;

    private RamblerFlagRuntime() {
    }

    public static void seedApplicationContext(Context context) {
        if (context == null) {
            return;
        }
        Context resolved = context;
        try {
            Context app = context.getApplicationContext();
            if (app != null) {
                resolved = app;
            }
        } catch (Throwable ignored) {
            // Keep caller context as fallback.
        }
        Context previous = applicationContext;
        applicationContext = resolved;
        if (previous != resolved) {
            invalidateToggleCache();
        }
        attachDefaultPrefsListenerIfNeeded(resolved);
    }

    /**
     * Seeds the application context and performs a flag refresh once a real Context or Gboard's
     * live Preferences store becomes available (so saved toggles like Append-only and App context
     * take effect immediately even if flags were first computed during early static init).
     */
    public static void seedAndRefreshIfNeeded(Context context) {
        if (context == null) {
            return;
        }
        boolean hadGboardListener = GBOARD_LISTENER_ATTACHED.get();
        seedApplicationContext(context);
        boolean newlyHydrated = CONTEXT_HYDRATED.compareAndSet(false, true);
        boolean newlyAttachedGboard = !hadGboardListener && GBOARD_LISTENER_ATTACHED.get();
        if (newlyHydrated || newlyAttachedGboard) {
            RamblerHiddenFlagOverrideRuntime.applyAtStartupIfNeeded(resolveContext());
            refreshLiveFlags();
        }
    }

    private static void attachDefaultPrefsListenerIfNeeded(Context context) {
        if (context == null || Boolean.TRUE.equals(ATTACHING_LISTENERS.get())) {
            return;
        }
        ATTACHING_LISTENERS.set(Boolean.TRUE);
        try {
            if (!GBOARD_LISTENER_ATTACHED.get()) {
                try {
                    if (RamblerEnhancementsSettings.registerGboardToggleListener(
                            context, RamblerFlagRuntime::refreshLiveFlags)) {
                        GBOARD_LISTENER_ATTACHED.set(true);
                    }
                } catch (Throwable ignored) {
                    // Retry once Gboard's Preferences singleton is ready.
                }
            }
            try {
                SharedPreferences defaultPrefs =
                        RamblerEnhancementsSettings.defaultPreferencesOrNull(context);
                if (defaultPrefs != null && defaultPrefs != registeredDefaultPrefs) {
                    synchronized (FLAG_CACHE_LOCK) {
                        if (defaultPrefs != registeredDefaultPrefs) {
                            unregisterListenerSafely(registeredDefaultPrefs, livePrefListener);
                            SharedPreferences.OnSharedPreferenceChangeListener listener =
                                    (prefs, key) -> {
                                        invalidateToggleCache();
                                        if (RamblerEnhancementsSettings.isLiveToggleKey(key)) {
                                            refreshLiveFlags();
                                        }
                                    };
                            livePrefListener = listener;
                            registeredDefaultPrefs = defaultPrefs;
                            defaultPrefs.registerOnSharedPreferenceChangeListener(listener);
                            PREF_LISTENER_ATTACHED.set(true);
                            invalidateToggleCache();
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Best-effort live listener for fallback default SharedPreferences.
            }
            try {
                SharedPreferences ramblerPrefs =
                        RamblerEnhancementsSettings.preferencesOrNull(context);
                if (ramblerPrefs != null && ramblerPrefs != registeredRamblerPrefs) {
                    synchronized (FLAG_CACHE_LOCK) {
                        if (ramblerPrefs != registeredRamblerPrefs) {
                            unregisterListenerSafely(registeredRamblerPrefs, ramblerPrefListener);
                            SharedPreferences.OnSharedPreferenceChangeListener listener =
                                    (prefs, key) -> invalidateToggleCache();
                            ramblerPrefListener = listener;
                            registeredRamblerPrefs = ramblerPrefs;
                            ramblerPrefs.registerOnSharedPreferenceChangeListener(listener);
                            RAMBLER_PREF_LISTENER_ATTACHED.set(true);
                            invalidateToggleCache();
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Best-effort live listener for Rambler enhancements SharedPreferences.
            }
            try {
                SharedPreferences gboardBacking =
                        RamblerEnhancementsSettings.gboardBackingPreferencesOrNull(context);
                if (gboardBacking != null
                        && gboardBacking != registeredDefaultPrefs
                        && gboardBacking != registeredRamblerPrefs
                        && gboardBacking != registeredGboardBackingPrefs) {
                    synchronized (FLAG_CACHE_LOCK) {
                        if (gboardBacking != registeredGboardBackingPrefs) {
                            unregisterListenerSafely(
                                    registeredGboardBackingPrefs, gboardBackingPrefListener);
                            SharedPreferences.OnSharedPreferenceChangeListener listener =
                                    (prefs, key) -> invalidateToggleCache();
                            gboardBackingPrefListener = listener;
                            registeredGboardBackingPrefs = gboardBacking;
                            gboardBacking.registerOnSharedPreferenceChangeListener(listener);
                            GBOARD_BACKING_LISTENER_ATTACHED.set(true);
                            invalidateToggleCache();
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Best-effort live listener for Gboard backing SharedPreferences.
            }
        } finally {
            ATTACHING_LISTENERS.remove();
        }
    }

    private static void unregisterListenerSafely(
            SharedPreferences prefs,
            SharedPreferences.OnSharedPreferenceChangeListener listener) {
        if (prefs == null || listener == null) {
            return;
        }
        try {
            prefs.unregisterOnSharedPreferenceChangeListener(listener);
        } catch (Throwable ignored) {
            // Never disrupt Gboard or test teardown.
        }
    }

    static void invalidateToggleCache() {
        CACHE_GENERATION.incrementAndGet();
        cachedUseDictionaryWords = null;
        cachedAppendOnly = null;
        cachedCursorEditing = null;
        cachedReselectAfterEdit = null;
        cachedAppContext = null;
        cachedAutoParallelRetry = null;
        cachedMaxSessionSeconds = null;
        cachedNativeVoiceToolbar = null;
        cachedAutoCollapseOnMic = null;
        cachedDirectToVoiceToolbar = null;
        CACHED_HIDDEN_FLAGS.clear();
    }

    private static boolean canUseToggleCache(Context ctx) {
        return ctx != null
                && PREF_LISTENER_ATTACHED.get()
                && RAMBLER_PREF_LISTENER_ATTACHED.get();
    }

    static int cachedHandleCountForTesting() {
        return HANDLES_CACHE.size();
    }

    static long handleResolutionCountForTesting() {
        return HANDLE_RESOLUTION_COUNT.get();
    }

    static void setUseDictionaryWordsOverrideForTesting(Boolean enabled) {
        useDictionaryWordsOverrideForTesting = enabled;
    }

    static void setAppendOnlyOverrideForTesting(Boolean enabled) {
        appendOnlyOverrideForTesting = enabled;
    }

    static void setCursorEditingOverrideForTesting(Boolean enabled) {
        cursorEditingOverrideForTesting = enabled;
    }

    static void setReselectAfterEditOverrideForTesting(Boolean enabled) {
        reselectAfterEditOverrideForTesting = enabled;
    }

    static void setAppContextOverrideForTesting(Boolean enabled) {
        appContextOverrideForTesting = enabled;
    }

    static void setAutoParallelRetryOverrideForTesting(Boolean enabled) {
        autoParallelRetryOverrideForTesting = enabled;
    }

    static void setMaxSessionSecondsOverrideForTesting(Integer seconds) {
        maxSessionSecondsOverrideForTesting = seconds;
    }

    static void setNativeVoiceToolbarOverrideForTesting(Boolean enabled) {
        nativeVoiceToolbarOverrideForTesting = enabled;
    }

    static void setAutoCollapseOnMicOverrideForTesting(Boolean enabled) {
        autoCollapseOnMicOverrideForTesting = enabled;
    }

    static void setDirectToVoiceToolbarOverrideForTesting(Boolean enabled) {
        directToVoiceToolbarOverrideForTesting = enabled;
    }

    public static void resetForTesting() {
        clearForTesting();
    }

    static void clearForTesting() {
        useDictionaryWordsOverrideForTesting = null;
        appendOnlyOverrideForTesting = null;
        cursorEditingOverrideForTesting = null;
        reselectAfterEditOverrideForTesting = null;
        appContextOverrideForTesting = null;
        autoParallelRetryOverrideForTesting = null;
        maxSessionSecondsOverrideForTesting = null;
        nativeVoiceToolbarOverrideForTesting = null;
        autoCollapseOnMicOverrideForTesting = null;
        directToVoiceToolbarOverrideForTesting = null;
        activePackageName = null;
        applicationContext = null;
        synchronized (FLAG_CACHE_LOCK) {
            unregisterListenerSafely(registeredDefaultPrefs, livePrefListener);
            unregisterListenerSafely(registeredRamblerPrefs, ramblerPrefListener);
            unregisterListenerSafely(registeredGboardBackingPrefs, gboardBackingPrefListener);
            registeredDefaultPrefs = null;
            registeredRamblerPrefs = null;
            registeredGboardBackingPrefs = null;
            livePrefListener = null;
            ramblerPrefListener = null;
            gboardBackingPrefListener = null;
            LIVE_TOGGLE_FLAGS.clear();
        }
        HANDLES_CACHE.clear();
        HANDLE_RESOLUTION_COUNT.set(0L);
        invalidateToggleCache();
        CONTEXT_HYDRATED.set(false);
        GBOARD_LISTENER_ATTACHED.set(false);
        PREF_LISTENER_ATTACHED.set(false);
        RAMBLER_PREF_LISTENER_ATTACHED.set(false);
        GBOARD_BACKING_LISTENER_ATTACHED.set(false);
        RamblerEnhancementsSettings.clearGboardBridgeForTesting();
    }

    public static String getActivePackageName() {
        return activePackageName;
    }

    /**
     * Updates the foreground app package name and immediately refreshes cached live flags so
     * per-app Append-only and App context overrides take effect before Rambler reads surrounding
     * text or constructs the session Bundle.
     */
    public static void onActivePackageChanged(Context context, String packageName) {
        if (context != null) {
            seedApplicationContext(context);
        }
        String normalized = packageName == null ? "" : packageName.trim();
        String previous = activePackageName == null ? "" : activePackageName;
        activePackageName = normalized.isEmpty() ? null : normalized;
        if (!normalized.equals(previous)) {
            invalidateToggleCache();
            refreshLiveFlags();
        }
    }

    public static boolean isUseDictionaryWordsEnabled() {
        if (!RamblerDynamicConfig.FEATURE_PERSONAL_DICTIONARY) {
            return false;
        }
        Boolean override = useDictionaryWordsOverrideForTesting;
        if (override != null) {
            return override.booleanValue();
        }
        Boolean cached = cachedUseDictionaryWords;
        if (cached != null) {
            return cached.booleanValue();
        }
        long gen = CACHE_GENERATION.get();
        Context ctx = resolveContext();
        boolean value = RamblerEnhancementsSettings.readUseDictionaryWords(ctx);
        if (canUseToggleCache(ctx) && CACHE_GENERATION.get() == gen) {
            cachedUseDictionaryWords = Boolean.valueOf(value);
        }
        return value;
    }

    public static boolean isAppendOnlyEnabled() {
        if (!RamblerDynamicConfig.FEATURE_CURSOR_EDITING) {
            return false;
        }
        Boolean override = appendOnlyOverrideForTesting;
        if (override != null) {
            return override.booleanValue();
        }
        Boolean cached = cachedAppendOnly;
        if (cached != null) {
            return cached.booleanValue();
        }
        long gen = CACHE_GENERATION.get();
        Context ctx = resolveContext();
        String pkg = activePackageName;
        boolean value;
        if (ctx != null && pkg != null && !pkg.isEmpty()) {
            RamblerCustomInstructionRules.BehaviorOverrides appOverrides =
                    RamblerCustomInstructionRules.resolveBehaviorOverrides(ctx, pkg);
            if (appOverrides.appendOnly == RamblerCustomInstructionRules.OVERRIDE_ON) {
                value = true;
            } else if (appOverrides.appendOnly == RamblerCustomInstructionRules.OVERRIDE_OFF) {
                value = false;
            } else {
                value = RamblerEnhancementsSettings.readAppendOnly(ctx);
            }
        } else {
            value = RamblerEnhancementsSettings.readAppendOnly(ctx);
        }
        if (canUseToggleCache(ctx) && CACHE_GENERATION.get() == gen) {
            cachedAppendOnly = Boolean.valueOf(value);
        }
        return value;
    }

    public static boolean isCursorEditingEnabled() {
        if (!RamblerDynamicConfig.FEATURE_CURSOR_EDITING) {
            return false;
        }
        Boolean override = cursorEditingOverrideForTesting;
        if (override != null) {
            return override.booleanValue();
        }
        Boolean cached = cachedCursorEditing;
        if (cached != null) {
            return cached.booleanValue();
        }
        long gen = CACHE_GENERATION.get();
        Context ctx = resolveContext();
        boolean value = RamblerEnhancementsSettings.readCursorEditingEnabled(ctx);
        if (canUseToggleCache(ctx) && CACHE_GENERATION.get() == gen) {
            cachedCursorEditing = Boolean.valueOf(value);
        }
        return value;
    }

    public static boolean isReselectAfterEditEnabled() {
        if (!RamblerDynamicConfig.FEATURE_CURSOR_EDITING) {
            return false;
        }
        Boolean override = reselectAfterEditOverrideForTesting;
        if (override != null) {
            return override.booleanValue();
        }
        Boolean cached = cachedReselectAfterEdit;
        if (cached != null) {
            return cached.booleanValue();
        }
        long gen = CACHE_GENERATION.get();
        Context ctx = resolveContext();
        boolean value = RamblerEnhancementsSettings.readReselectAfterEditEnabled(ctx);
        if (canUseToggleCache(ctx) && CACHE_GENERATION.get() == gen) {
            cachedReselectAfterEdit = Boolean.valueOf(value);
        }
        return value;
    }

    public static boolean isAppContextEnabled() {
        if (!RamblerDynamicConfig.FEATURE_APP_CONTEXT) {
            return false;
        }
        Boolean override = appContextOverrideForTesting;
        if (override != null) {
            return override.booleanValue();
        }
        Boolean cached = cachedAppContext;
        if (cached != null) {
            return cached.booleanValue();
        }
        long gen = CACHE_GENERATION.get();
        Context ctx = resolveContext();
        String pkg = activePackageName;
        boolean value;
        if (ctx != null && pkg != null && !pkg.isEmpty()) {
            RamblerCustomInstructionRules.BehaviorOverrides appOverrides =
                    RamblerCustomInstructionRules.resolveBehaviorOverrides(ctx, pkg);
            if (appOverrides.appContext == RamblerCustomInstructionRules.OVERRIDE_ON) {
                value = true;
            } else if (appOverrides.appContext == RamblerCustomInstructionRules.OVERRIDE_OFF) {
                value = false;
            } else {
                value = RamblerEnhancementsSettings.readAppContextEnabled(ctx);
            }
        } else {
            value = RamblerEnhancementsSettings.readAppContextEnabled(ctx);
        }
        if (canUseToggleCache(ctx) && CACHE_GENERATION.get() == gen) {
            cachedAppContext = Boolean.valueOf(value);
        }
        return value;
    }

    public static boolean isAutoParallelRetryEnabled() {
        if (!RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS) {
            return false;
        }
        Boolean override = autoParallelRetryOverrideForTesting;
        if (override != null) {
            return override.booleanValue();
        }
        Boolean cached = cachedAutoParallelRetry;
        if (cached != null) {
            return cached.booleanValue();
        }
        long gen = CACHE_GENERATION.get();
        Context ctx = resolveContext();
        boolean value = RamblerEnhancementsSettings.readAutoParallelRetryEnabled(ctx);
        if (canUseToggleCache(ctx) && CACHE_GENERATION.get() == gen) {
            cachedAutoParallelRetry = Boolean.valueOf(value);
        }
        return value;
    }

    public static int getMaxSessionDurationSeconds() {
        if (!RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS) {
            return 0;
        }
        Integer override = maxSessionSecondsOverrideForTesting;
        if (override != null) {
            return RamblerEnhancementsSettings.normalizeMaxSessionSeconds(override.intValue());
        }
        Integer cached = cachedMaxSessionSeconds;
        if (cached != null) {
            return cached.intValue();
        }
        long gen = CACHE_GENERATION.get();
        Context ctx = resolveContext();
        int value = RamblerEnhancementsSettings.readMaxSessionSeconds(ctx);
        if (canUseToggleCache(ctx) && CACHE_GENERATION.get() == gen) {
            cachedMaxSessionSeconds = Integer.valueOf(value);
        }
        return value;
    }

    public static boolean isNativeVoiceToolbarEnabled() {
        Boolean override = nativeVoiceToolbarOverrideForTesting;
        if (override != null) {
            return override.booleanValue();
        }
        Boolean cached = cachedNativeVoiceToolbar;
        if (cached != null) {
            return cached.booleanValue();
        }
        long gen = CACHE_GENERATION.get();
        Context ctx = resolveContext();
        boolean value = RamblerEnhancementsSettings.readNativeVoiceToolbarEnabled(ctx);
        if (canUseToggleCache(ctx) && CACHE_GENERATION.get() == gen) {
            cachedNativeVoiceToolbar = Boolean.valueOf(value);
        }
        return value;
    }

    public static boolean isAutoCollapseOnMicEnabled() {
        Boolean override = autoCollapseOnMicOverrideForTesting;
        if (override != null) {
            return isNativeVoiceToolbarEnabled() && override.booleanValue();
        }
        if (!isNativeVoiceToolbarEnabled()) {
            return false;
        }
        Boolean cached = cachedAutoCollapseOnMic;
        if (cached != null) {
            return cached.booleanValue();
        }
        long gen = CACHE_GENERATION.get();
        Context ctx = resolveContext();
        boolean value = RamblerEnhancementsSettings.readAutoCollapseOnMic(ctx);
        if (canUseToggleCache(ctx) && CACHE_GENERATION.get() == gen) {
            cachedAutoCollapseOnMic = Boolean.valueOf(value);
        }
        return value;
    }

    public static boolean isDirectToVoiceToolbarEnabled() {
        Boolean override = directToVoiceToolbarOverrideForTesting;
        if (override != null) {
            return isNativeVoiceToolbarEnabled() && override.booleanValue();
        }
        if (!isNativeVoiceToolbarEnabled()) {
            return false;
        }
        Boolean cached = cachedDirectToVoiceToolbar;
        if (cached != null) {
            return cached.booleanValue();
        }
        long gen = CACHE_GENERATION.get();
        Context ctx = resolveContext();
        boolean value = RamblerEnhancementsSettings.readDirectToVoiceToolbar(ctx);
        if (canUseToggleCache(ctx) && CACHE_GENERATION.get() == gen) {
            cachedDirectToVoiceToolbar = Boolean.valueOf(value);
        }
        return value;
    }

    private static boolean readCachedHiddenFlag(String flagName, boolean defaultValue) {
        Boolean cached = CACHED_HIDDEN_FLAGS.get(flagName);
        if (cached != null) {
            return cached.booleanValue();
        }
        long gen = CACHE_GENERATION.get();
        Context ctx = resolveContext();
        boolean value = RamblerHiddenFlagOverrideRuntime.isEnabled(ctx, flagName, defaultValue);
        if (canUseToggleCache(ctx) && CACHE_GENERATION.get() == gen) {
            CACHED_HIDDEN_FLAGS.put(flagName, Boolean.valueOf(value));
        }
        return value;
    }

    /**
     * Hook called inside Gboard's internal flag recompute method ({@code oki.x()}) right after
     * layer resolution and before equality comparison / snapshot assignment.
     */
    public static Object applyResolvedFlag(Object flagInstance, Object rawValue) {
        if (flagInstance == null || rawValue == null) {
            return rawValue;
        }
        try {
            String flagName = readFlagName(flagInstance);
            if (flagName == null) {
                return rawValue;
            }
            return applyFlagByName(flagInstance, flagName, rawValue);
        } catch (Throwable throwable) {
            logWarningSafely("Flag override failed", throwable);
            return rawValue;
        }
    }

    static Object applyFlagByName(Object flagInstance, String flagName, Object rawValue) {
        if (flagName == null || rawValue == null) {
            return rawValue;
        }
        switch (flagName) {
            case ENABLE_AGENTIC_DICTATION_FLAG:
            case CONFIG_AGENTIC_DICTATION_FLAG:
            case ENABLE_RAMBLER_AL_TOOLBAR_FLAG:
            case ENABLE_RAMBLER_TOOLBAR_AT_CURSOR_FLAG:
                return (RamblerDynamicConfig.FEATURE_BANGLA_LITE_SCRIPT
                        || RamblerDynamicConfig.FEATURE_BANGLA_PHONETIC
                        || RamblerDynamicConfig.FEATURE_CUSTOM_INSTRUCTIONS
                        || RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS
                        || RamblerDynamicConfig.FEATURE_RAMBLER_EXTRAS
                        || RamblerDynamicConfig.FEATURE_VOICE_ORB)
                        ? enableBoolean(rawValue)
                        : rawValue;

            case ENABLE_JETSON_IN_TOOLBAR_FLAG:
                if (!RamblerDynamicConfig.FEATURE_BANGLA_LITE_SCRIPT
                        && !RamblerDynamicConfig.FEATURE_BANGLA_PHONETIC
                        && !RamblerDynamicConfig.FEATURE_CUSTOM_INSTRUCTIONS
                        && !RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS
                        && !RamblerDynamicConfig.FEATURE_RAMBLER_EXTRAS
                        && !RamblerDynamicConfig.FEATURE_HIDDEN_FLAGS
                        && !RamblerDynamicConfig.FEATURE_VOICE_ORB) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                if (rawValue instanceof Boolean) {
                    return Boolean.valueOf(readCachedHiddenFlag(flagName, true));
                }
                return rawValue;

            case AD_ACTIVATION_TYPE_FLAG:
                if (rawValue instanceof Long
                        && (RamblerDynamicConfig.FEATURE_BANGLA_LITE_SCRIPT
                                || RamblerDynamicConfig.FEATURE_BANGLA_PHONETIC
                                || RamblerDynamicConfig.FEATURE_CUSTOM_INSTRUCTIONS
                                || RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS
                                || RamblerDynamicConfig.FEATURE_RAMBLER_EXTRAS
                                || RamblerDynamicConfig.FEATURE_VOICE_ORB)) {
                    return Long.valueOf(2L);
                }
                return rawValue;

            case CONFIG_GLOBAL_DIRECT_TO_DICTATION_FLAG:
            case SHOW_DIRECT_TO_DICTATION_ACCESS_POINT_FLAG:
            case ENABLE_VOICE_WIDGET_FLAG:
            case ENABLE_ACTION_KEY_ON_VOICE_TOOLBAR_FLAG:
            case GRADIENT_ANIMATION_ON_COLLAPSE_BUTTON_FLAG:
                if (!RamblerDynamicConfig.FEATURE_VOICE_ORB
                        && !RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS
                        && !RamblerDynamicConfig.FEATURE_HIDDEN_FLAGS) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                if (rawValue instanceof Boolean) {
                    return Boolean.valueOf(isNativeVoiceToolbarEnabled());
                }
                return rawValue;

            case AUTO_COLLAPSE_KEYBOARD_ON_MIC_FLAG:
                if (!RamblerDynamicConfig.FEATURE_VOICE_ORB
                        && !RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS
                        && !RamblerDynamicConfig.FEATURE_HIDDEN_FLAGS) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                if (rawValue instanceof Boolean) {
                    return Boolean.valueOf(isAutoCollapseOnMicEnabled());
                }
                return rawValue;

            case ENABLE_GLOBAL_DIRECT_TO_VOICE_TOOLBAR_FLAG:
                if (!RamblerDynamicConfig.FEATURE_VOICE_ORB
                        && !RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS
                        && !RamblerDynamicConfig.FEATURE_HIDDEN_FLAGS) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                if (rawValue instanceof Boolean) {
                    return Boolean.valueOf(isDirectToVoiceToolbarEnabled());
                }
                return rawValue;

            case RAMBLER_OVERFLOW_MENU_FLAG:
            case RAMBLER_PRESERVE_REWRITTEN_FLAG:
            case QUICK_PASTE_DIRECT_CHIP_FLAG:
                if (!RamblerDynamicConfig.FEATURE_RAMBLER_EXTRAS
                        && !RamblerDynamicConfig.FEATURE_HIDDEN_FLAGS) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                if (rawValue instanceof Boolean) {
                    return Boolean.valueOf(readCachedHiddenFlag(flagName, true));
                }
                return rawValue;

            case EMAIL_PROVIDER_COMPLETION_FLAG:
                if (!RamblerDynamicConfig.FEATURE_HIDDEN_FLAGS) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                if (rawValue instanceof Boolean) {
                    // Default OFF so Gboard's fixed canned email provider strip does not override
                    // our personalized @mention strip; opt-in via Hidden Flags Override if wanted.
                    return Boolean.valueOf(readCachedHiddenFlag(flagName, false));
                }
                return rawValue;

            case CUSTOM_INSTRUCTION_FLAG:
                return (RamblerDynamicConfig.FEATURE_CUSTOM_INSTRUCTIONS
                        || RamblerDynamicConfig.FEATURE_BANGLA_PHONETIC)
                        ? enableBoolean(rawValue)
                        : rawValue;

            case SHOW_DICTIONARY_SETTINGS_FLAG:
            case SHOW_CLEAR_ALL_FLAG:
            case FEATURE_CACHE_FLAG:
            case CORRECTION_LIST_SETTING_FLAG:
            case CORRECTION_LIST_IMPORT_EXPORT_FLAG:
                return RamblerDynamicConfig.FEATURE_PERSONAL_DICTIONARY
                        ? enableBoolean(rawValue)
                        : rawValue;

            case SEND_WORDS_FLAG:
                if (!RamblerDynamicConfig.FEATURE_PERSONAL_DICTIONARY) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                if (rawValue instanceof Boolean) {
                    return Boolean.valueOf(isUseDictionaryWordsEnabled());
                }
                return rawValue;

            case SURROUNDING_TEXT_LIMIT_FLAG:
                if (!RamblerDynamicConfig.FEATURE_CURSOR_EDITING) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                if (rawValue instanceof Long && isAppendOnlyEnabled()) {
                    return Long.valueOf(0L);
                }
                return rawValue;

            case CURSOR_AWARENESS_FLAG:
                if (!RamblerDynamicConfig.FEATURE_CURSOR_EDITING) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                return isCursorEditingEnabled() ? enableBoolean(rawValue) : rawValue;

            case SELECTED_TEXT_ONLY_FLAG:
                if (!RamblerDynamicConfig.FEATURE_CURSOR_EDITING) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                return (isCursorEditingEnabled() || isAppendOnlyEnabled())
                        ? enableBoolean(rawValue)
                        : rawValue;

            case RESELECT_AFTER_EDIT_FLAG:
                if (!RamblerDynamicConfig.FEATURE_CURSOR_EDITING) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                if (rawValue instanceof Boolean) {
                    return Boolean.valueOf(
                            isReselectAfterEditEnabled()
                                    && (isCursorEditingEnabled() || isAppendOnlyEnabled()));
                }
                return rawValue;

            case APP_CONTEXT_FLAG:
                if (!RamblerDynamicConfig.FEATURE_APP_CONTEXT) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                return isAppContextEnabled() ? enableBoolean(rawValue) : rawValue;

            case AUTO_PARALLEL_RETRY_FLAG:
            case PCM_AUDIO_CACHING_FLAG:
            case DEFER_ERROR_PROPAGATION_FLAG:
                if (!RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                return isAutoParallelRetryEnabled() ? enableBoolean(rawValue) : rawValue;

            case MAX_SESSION_DURATION_FLAG:
                if (!RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                if (rawValue instanceof Long) {
                    int maxSeconds = getMaxSessionDurationSeconds();
                    if (maxSeconds > 0) {
                        return Long.valueOf((long) maxSeconds);
                    }
                }
                return rawValue;

            case TIMEOUT_WARNING_FLAG:
                if (!RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS) {
                    return rawValue;
                }
                rememberLiveFlag(flagInstance, flagName);
                if (rawValue instanceof Long) {
                    int maxSeconds = getMaxSessionDurationSeconds();
                    if (maxSeconds > 0 && maxSeconds < 30) {
                        return Long.valueOf(Math.max(5L, maxSeconds / 4L));
                    }
                }
                return rawValue;

            default:
                return rawValue;
        }
    }

    /**
     * Recomputes all cached live-toggleable Gboard flag instances and fires Gboard's internal
     * flag-change listeners when a value changed.
     */
    public static void refreshLiveFlags() {
        invalidateToggleCache();
        Context ctx = applicationContext;
        if (ctx != null) {
            attachDefaultPrefsListenerIfNeeded(ctx);
        }
        List<Object> flags;
        synchronized (FLAG_CACHE_LOCK) {
            if (LIVE_TOGGLE_FLAGS.isEmpty()) {
                return;
            }
            flags = new ArrayList<Object>(LIVE_TOGGLE_FLAGS.keySet());
        }
        for (Object flag : flags) {
            if (flag == null) {
                continue;
            }
            try {
                FlagHandles handles = resolveHandles(flag.getClass());
                if (handles == null || handles.recomputeMethod == null) {
                    continue;
                }
                boolean changed;
                synchronized (flag) {
                    Object res = handles.recomputeMethod.invoke(flag);
                    changed = Boolean.TRUE.equals(res);
                }
                if (changed && handles.notifyMethod != null) {
                    handles.notifyMethod.invoke(flag);
                }
            } catch (Throwable throwable) {
                logWarningSafely("Live flag refresh failed", throwable);
            }
        }
    }

    /**
     * Preserves clean word/sentence spacing when Rambler inserts text in append-only mode
     * (where the server received 0 characters of surrounding text).
     */
    public static CharSequence adjustAppendSpacing(
            CharSequence before, CharSequence after, CharSequence text) {
        if (text == null || text.length() == 0) {
            return text;
        }
        boolean prependSpace = false;
        if (before != null && before.length() > 0) {
            char prev = before.charAt(before.length() - 1);
            char first = text.charAt(0);
            if (!Character.isWhitespace(prev)
                    && !isOpeningDelimiter(prev)
                    && !Character.isWhitespace(first)
                    && !isClosingOrAttachingPunctuation(first)
                    && !(isCjk(prev) && isCjk(first))) {
                prependSpace = true;
            }
        }
        boolean appendSpace = false;
        if (after != null && after.length() > 0) {
            char last = text.charAt(text.length() - 1);
            char next = after.charAt(0);
            if (!Character.isWhitespace(last)
                    && !isOpeningDelimiter(last)
                    && !Character.isWhitespace(next)
                    && !isClosingOrAttachingPunctuation(next)
                    && !(isCjk(last) && isCjk(next))) {
                appendSpace = true;
            }
        }
        if (!prependSpace && !appendSpace) {
            return text;
        }
        StringBuilder builder = new StringBuilder(
                text.length() + (prependSpace ? 1 : 0) + (appendSpace ? 1 : 0));
        if (prependSpace) {
            builder.append(' ');
        }
        builder.append(text);
        if (appendSpace) {
            builder.append(' ');
        }
        return builder.toString();
    }

    private static void rememberLiveFlag(Object flagInstance, String flagName) {
        if (flagInstance == null) {
            return;
        }
        synchronized (FLAG_CACHE_LOCK) {
            LIVE_TOGGLE_FLAGS.put(flagInstance, flagName);
        }
        if (!PREF_LISTENER_ATTACHED.get() || !RAMBLER_PREF_LISTENER_ATTACHED.get()) {
            attachDefaultPrefsListenerIfNeeded(resolveContext());
        }
    }

    private static String readFlagName(Object flagInstance) throws Exception {
        FlagHandles handles = resolveHandles(flagInstance.getClass());
        if (handles == null || handles.nameField == null) {
            return null;
        }
        Object value = handles.nameField.get(flagInstance);
        return value instanceof String text ? text : null;
    }

    private static FlagHandles resolveHandles(Class<?> flagClass) {
        if (flagClass == null) {
            return null;
        }
        String nameCfg = RamblerDynamicConfig.FLAG_NAME_FIELD;
        String recomputeCfg = RamblerDynamicConfig.FLAG_RECOMPUTE_METHOD;
        String notifyCfg = RamblerDynamicConfig.FLAG_NOTIFY_METHOD;
        FlagHandles existing = HANDLES_CACHE.get(flagClass);
        if (existing != null && existing.matchesConfig(nameCfg, recomputeCfg, notifyCfg)) {
            return existing;
        }
        HANDLE_RESOLUTION_COUNT.incrementAndGet();
        FlagHandles created = FlagHandles.forClass(flagClass, nameCfg, recomputeCfg, notifyCfg);
        if (HANDLES_CACHE.size() < MAX_FLAG_HANDLES_CACHE || HANDLES_CACHE.containsKey(flagClass)) {
            HANDLES_CACHE.put(flagClass, created);
        }
        return created;
    }

    private static Object enableBoolean(Object originalResult) {
        return originalResult instanceof Boolean ? Boolean.TRUE : originalResult;
    }

    private static boolean isOpeningDelimiter(char ch) {
        return ch == '(' || ch == '[' || ch == '{' || ch == '<' || ch == '/'
                || ch == '\u201C' || ch == '\u2018' || ch == '\uFF08'
                || ch == '\u300C' || ch == '\u300E' || ch == '\u3010' || ch == '\u300A';
    }

    private static boolean isClosingOrAttachingPunctuation(char ch) {
        return ch == '.' || ch == ',' || ch == '!' || ch == '?' || ch == ';' || ch == ':'
                || ch == ')' || ch == ']' || ch == '}' || ch == '>' || ch == '\'' || ch == '"'
                || ch == '%' || ch == '\u201D' || ch == '\u2019' || ch == '\u2026'
                || ch == '\u3002' || ch == '\uFF0C' || ch == '\uFF01' || ch == '\uFF1F'
                || ch == '\uFF1B' || ch == '\uFF1A' || ch == '\u3001' || ch == '\uFF09'
                || ch == '\u300D' || ch == '\u300F' || ch == '\u3011' || ch == '\u300B';
    }

    private static boolean isCjk(char ch) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(ch);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
                || block == Character.UnicodeBlock.HIRAGANA
                || block == Character.UnicodeBlock.KATAKANA
                || block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS;
    }

    static Context resolveContext() {
        Context cached = applicationContext;
        if (cached != null) {
            if (!PREF_LISTENER_ATTACHED.get() || !RAMBLER_PREF_LISTENER_ATTACHED.get()) {
                attachDefaultPrefsListenerIfNeeded(cached);
            }
            return cached;
        }
        Context resolved = reflectedApplicationContext(
                "android.app.ActivityThread", "currentApplication");
        if (resolved == null) {
            resolved = reflectedApplicationContext(
                    "android.app.AppGlobals", "getInitialApplication");
        }
        if (resolved != null) {
            applicationContext = resolved;
            attachDefaultPrefsListenerIfNeeded(resolved);
        }
        return resolved;
    }

    private static Context reflectedApplicationContext(String className, String methodName) {
        try {
            Class<?> owner = Class.forName(className);
            Method method = owner.getMethod(methodName);
            Object value = method.invoke(null);
            if (!(value instanceof Application)) {
                return null;
            }
            Context context = (Context) value;
            Context app = context.getApplicationContext();
            return app != null ? app : context;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void logWarningSafely(String message, Throwable throwable) {
        try {
            Log.w(TAG, message, throwable);
        } catch (Throwable ignored) {
            // Hooks must never throw into Gboard.
        }
    }

    private static final class FlagHandles {
        final Class<?> flagClass;
        final String nameFieldConfig;
        final String recomputeMethodConfig;
        final String notifyMethodConfig;
        final Field nameField;
        final Method recomputeMethod;
        final Method notifyMethod;

        private FlagHandles(
                Class<?> flagClass,
                String nameFieldConfig,
                String recomputeMethodConfig,
                String notifyMethodConfig,
                Field nameField,
                Method recomputeMethod,
                Method notifyMethod) {
            this.flagClass = flagClass;
            this.nameFieldConfig = nameFieldConfig;
            this.recomputeMethodConfig = recomputeMethodConfig;
            this.notifyMethodConfig = notifyMethodConfig;
            this.nameField = nameField;
            this.recomputeMethod = recomputeMethod;
            this.notifyMethod = notifyMethod;
        }

        boolean matchesConfig(String nameCfg, String recomputeCfg, String notifyCfg) {
            return (this.nameFieldConfig == nameCfg || Objects.equals(this.nameFieldConfig, nameCfg))
                    && (this.recomputeMethodConfig == recomputeCfg
                            || Objects.equals(this.recomputeMethodConfig, recomputeCfg))
                    && (this.notifyMethodConfig == notifyCfg
                            || Objects.equals(this.notifyMethodConfig, notifyCfg));
        }

        static FlagHandles forClass(
                Class<?> cls,
                String nameCfg,
                String recomputeCfg,
                String notifyCfg) {
            Field nameField = null;
            if (nameCfg != null && !nameCfg.isEmpty()) {
                for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                    try {
                        Field f = c.getDeclaredField(nameCfg);
                        if (f.getType() == String.class) {
                            f.setAccessible(true);
                            nameField = f;
                            break;
                        }
                    } catch (Throwable ignored) {
                        // Walk superclass chain or fall back to String-field scan.
                    }
                }
            }
            if (nameField == null) {
                for (Class<?> c = cls; c != null && c != Object.class && nameField == null;
                        c = c.getSuperclass()) {
                    for (Field candidate : c.getDeclaredFields()) {
                        if (candidate.getType() == String.class) {
                            candidate.setAccessible(true);
                            nameField = candidate;
                            break;
                        }
                    }
                }
            }

            Method recompute = findNoArgMethod(cls, recomputeCfg, boolean.class);
            Method notify = findNoArgMethod(cls, notifyCfg, void.class);
            return new FlagHandles(cls, nameCfg, recomputeCfg, notifyCfg, nameField, recompute, notify);
        }

        private static Method findNoArgMethod(
                Class<?> cls, String name, Class<?> expectedReturn) {
            if (name == null || name.isEmpty()) {
                return null;
            }
            for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    Method method = c.getDeclaredMethod(name);
                    if (method.getReturnType() != expectedReturn) {
                        return null;
                    }
                    method.setAccessible(true);
                    return method;
                } catch (Throwable ignored) {
                    // Continue searching superclass chain.
                }
            }
            return null;
        }
    }
}

/*
 * Gboard 3-Way Voice Typing Selector Runtime (Rambler+ · Standard · Offline) & Offline Key Intercept.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.WeakHashMap;

/**
 * Coordinates the 3-way selector inside Gboard's {@code Settings -> Voice typing} screen
 * ({@code dictation_type_jetson} = Rambler+, {@code dictation_type_traditional} = Standard,
 * {@code dictation_type_offline} = Offline), attaches the gear icon on Offline to launch
 * {@link RamblerEnhancementsActivity#SECTION_OFFLINE_VOICE}, and routes {@code -10042}/{@code -10217}
 * voice triggers to {@link RamblerOfflineVoiceController} when Offline mode is active.
 */
public final class RamblerOfflineVoiceSelectorRuntime {
    private static final String TAG = "RamblerOfflineVoiceSel";

    public static final String KEY_JETSON = "dictation_type_jetson";
    public static final String KEY_TRADITIONAL = "dictation_type_traditional";
    public static final String KEY_OFFLINE = "dictation_type_offline";
    public static final int VOICE_KEYCODE_START = -10042;
    public static final int VOICE_KEYCODE_AGENTIC = -10217;

    private static final WeakHashMap<Object, Object> WRAPPED_DELEGATES = new WeakHashMap<>();
    private static volatile Class<?> cachedEventClass;
    private static volatile Field cachedKeyDataArrayField;
    private static volatile Class<?> cachedKeyDataClass;
    private static volatile Field cachedKeyCodeField;

    private RamblerOfflineVoiceSelectorRuntime() {}

    /**
     * Hooked at {@code return-void} of {@code VoiceSettingsFragment.aJ()}.
     */
    public static void afterInitializePreferences(Object fragment) {
        syncThreeWaySelectors(fragment, true);
    }

    /**
     * Hooked at {@code return-void} of {@code VoiceSettingsFragment.g()}.
     */
    public static void afterSyncRadioWidgets(Object fragment) {
        syncThreeWaySelectors(fragment, false);
    }

    /**
     * Intercepts Gboard's {@code Lohe} voice event in Offline mode before Jetson/Traditional launches.
     *
     * @return {@code true} if Offline voice handled the event and stock handlers must return early.
     */
    public static boolean maybeInterceptVoiceEvent(Object event) {
        if (event == null) return false;
        try {
            Context ctx = RamblerFlagRuntime.resolveContext();
            if (ctx == null || !RamblerEnhancementsSettings.isOfflineVoiceMode(ctx)) {
                return false;
            }
            int keyCode = extractFirstKeyCode(event);
            return maybeInterceptVoiceKeyCode(keyCode);
        } catch (Throwable err) {
            Log.w(TAG, "Offline voice event intercept failed", err);
            return false;
        }
    }

    private static int extractFirstKeyCode(Object event) throws Throwable {
        Class<?> evCls = event.getClass();
        Field arrField = cachedEventClass == evCls ? cachedKeyDataArrayField : null;
        if (arrField == null) {
            arrField = evCls.getField(RamblerDynamicConfig.OFFLINE_EVENT_KEYDATA_FIELD);
            cachedEventClass = evCls;
            cachedKeyDataArrayField = arrField;
        }
        Object keyDataArray = arrField.get(event);
        if (keyDataArray == null || !keyDataArray.getClass().isArray() || Array.getLength(keyDataArray) == 0) {
            return 0;
        }
        Object first = Array.get(keyDataArray, 0);
        if (first == null) return 0;
        Class<?> kdCls = first.getClass();
        Field codeField = cachedKeyDataClass == kdCls ? cachedKeyCodeField : null;
        if (codeField == null) {
            codeField = kdCls.getField(RamblerDynamicConfig.OFFLINE_KEYDATA_CODE_FIELD);
            cachedKeyDataClass = kdCls;
            cachedKeyCodeField = codeField;
        }
        return codeField.getInt(first);
    }

    /**
     * Intercepts Gboard's voice launch keycodes (-10042 / -10217) when Offline mode is selected.
     *
     * @return {@code true} if Offline voice handled the trigger and stock voice IME should abort.
     */
    public static boolean maybeInterceptVoiceKeyCode(int keyCode) {
        if (keyCode != VOICE_KEYCODE_START && keyCode != VOICE_KEYCODE_AGENTIC) {
            return false;
        }
        try {
            Context ctx = RamblerFlagRuntime.resolveContext();
            if (ctx == null || !RamblerEnhancementsSettings.isOfflineVoiceMode(ctx)) {
                return false;
            }
            return RamblerOfflineVoiceController.toggleOrStartFromMic(ctx);
        } catch (Throwable err) {
            Log.w(TAG, "Offline voice keycode intercept failed", err);
            return false;
        }
    }

    public static void syncThreeWaySelectors(Object fragment, boolean wrapListeners) {
        if (fragment == null) return;
        try {
            Context ctx = extractFragmentContext(fragment);
            if (ctx == null) return;

            Object jetson = findPreferenceByKeyOrRes(fragment, ctx, KEY_JETSON);
            Object traditional = findPreferenceByKeyOrRes(fragment, ctx, KEY_TRADITIONAL);
            Object offline = findPreferenceByKeyOrRes(fragment, ctx, KEY_OFFLINE);
            if (offline == null) return;

            String mode = RamblerEnhancementsSettings.readVoiceTypingMode(ctx);
            applyExclusiveCheckedState(jetson, traditional, offline, mode);
            updateOfflineSummary(ctx, offline);

            if (wrapListeners) {
                wrapSelectorListener(jetson, () -> onModeSelected(
                        ctx, jetson, traditional, offline, RamblerEnhancementsSettings.VOICE_MODE_RAMBLER_PLUS));
                wrapSelectorListener(traditional, () -> onModeSelected(
                        ctx, jetson, traditional, offline, RamblerEnhancementsSettings.VOICE_MODE_STANDARD));
                installOfflineSelectorAndGear(fragment, ctx, jetson, traditional, offline);
            }
        } catch (Throwable err) {
            Log.w(TAG, "Failed to sync 3-way voice selectors", err);
        }
    }

    private static void onModeSelected(
            Context ctx, Object jetson, Object traditional, Object offline, String newMode) {
        RamblerEnhancementsSettings.writeVoiceTypingMode(ctx, newMode);
        applyExclusiveCheckedState(jetson, traditional, offline, newMode);
        updateOfflineSummary(ctx, offline);
        RamblerVoiceTranslateRuntime.notifySettingsChanged();
    }

    static void applyExclusiveCheckedState(Object jetson, Object traditional, Object offline, String mode) {
        if (RamblerEnhancementsSettings.VOICE_MODE_OFFLINE.equals(mode)) {
            setTwoStateChecked(jetson, false);
            setTwoStateChecked(traditional, false);
            setTwoStateChecked(offline, true);
        } else if (RamblerEnhancementsSettings.VOICE_MODE_STANDARD.equals(mode)) {
            setTwoStateChecked(jetson, false);
            setTwoStateChecked(traditional, true);
            setTwoStateChecked(offline, false);
        } else {
            setTwoStateChecked(jetson, true);
            setTwoStateChecked(traditional, false);
            setTwoStateChecked(offline, false);
        }
    }

    private static void updateOfflineSummary(Context ctx, Object offlinePref) {
        try {
            HexOfflineSettings.Snapshot hex = HexOfflineSettings.snapshot(ctx);
            String tStatus = RamblerVoiceTranslateSettings.snapshot(ctx).enabled
                    ? (" \u00B7 " + RamblerVoiceTranslateSettings.formatCompactBadge(ctx))
                    : "";
            String summary = "On-device Hex \u00D7 Humming \u00D7 Shobdo \u00B7 "
                    + HexOfflineSettings.displayStyleName(hex.style) + tStatus;
            Method setSummary = findMethod(offlinePref.getClass(), "setSummary", CharSequence.class);
            if (setSummary != null) {
                setSummary.invoke(offlinePref, summary);
            }
        } catch (Throwable ignored) {}
    }

    private static void installOfflineSelectorAndGear(
            Object fragment, Context ctx, Object jetson, Object traditional, Object offline) {
        // Wire click selection callback on Offline's SelectorWithWidgetPreference SAM listener field
        Field listenerField = findSingleAbstractVoidField(offline);
        if (listenerField != null) {
            try {
                listenerField.setAccessible(true);
                Class<?> iface = listenerField.getType();
                Object proxy = Proxy.newProxyInstance(
                        iface.getClassLoader(),
                        new Class<?>[]{iface},
                        (p, m, args) -> {
                            onModeSelected(ctx, jetson, traditional, offline,
                                    RamblerEnhancementsSettings.VOICE_MODE_OFFLINE);
                            return null;
                        });
                listenerField.set(offline, proxy);
            } catch (Throwable err) {
                Log.w(TAG, "Failed to install Offline selector listener", err);
            }
        }

        // Attach AndroidX Preference click fallback as defense-in-depth
        try {
            Method setClick = findMethodByParamCountAndInterface(offline.getClass(), "setOnPreferenceClickListener");
            if (setClick != null) {
                Class<?> clickIface = setClick.getParameterTypes()[0];
                Object proxy = Proxy.newProxyInstance(
                        clickIface.getClassLoader(),
                        new Class<?>[]{clickIface},
                        (p, m, args) -> {
                            onModeSelected(ctx, jetson, traditional, offline,
                                    RamblerEnhancementsSettings.VOICE_MODE_OFFLINE);
                            return Boolean.TRUE;
                        });
                setClick.invoke(offline, proxy);
            }
        } catch (Throwable ignored) {}

        // Wire gear icon (CustomSelectorWithWidgetPreference.an(View.OnClickListener)) to launch Offline Studio
        try {
            View.OnClickListener gearClick = v -> {
                Intent intent = new Intent(ctx, RamblerEnhancementsActivity.class)
                        .putExtra(RamblerEnhancementsActivity.EXTRA_SECTION,
                                RamblerEnhancementsActivity.SECTION_OFFLINE_VOICE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                try { ctx.startActivity(intent); } catch (Throwable ignored) {}
            };
            Method an = findMethod(offline.getClass(), "an", View.OnClickListener.class);
            if (an != null) {
                an.invoke(offline, gearClick);
            } else {
                Method setExtra = findMethod(offline.getClass(), "setExtraWidgetOnClickListener", View.OnClickListener.class);
                if (setExtra != null) setExtra.invoke(offline, gearClick);
            }
        } catch (Throwable err) {
            Log.w(TAG, "Failed to wire Offline gear icon", err);
        }
    }

    private static void wrapSelectorListener(Object pref, Runnable afterStockClick) {
        if (pref == null) return;
        Field listenerField = findSingleAbstractVoidField(pref);
        if (listenerField == null) return;
        try {
            listenerField.setAccessible(true);
            Object current = listenerField.get(pref);
            synchronized (WRAPPED_DELEGATES) {
                if (current != null && WRAPPED_DELEGATES.containsKey(current)) {
                    return; // Already wrapped
                }
            }
            Class<?> iface = listenerField.getType();
            Object original = current;
            Object proxy = Proxy.newProxyInstance(
                    iface.getClassLoader(),
                    new Class<?>[]{iface},
                    (p, m, args) -> {
                        if (original != null) {
                            m.invoke(original, args);
                        }
                        afterStockClick.run();
                        return null;
                    });
            synchronized (WRAPPED_DELEGATES) {
                WRAPPED_DELEGATES.put(proxy, original);
            }
            listenerField.set(pref, proxy);
        } catch (Throwable err) {
            Log.w(TAG, "Failed to wrap stock selector listener", err);
        }
    }

    private static Field findSingleAbstractVoidField(Object target) {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                Class<?> ft = f.getType();
                if (!ft.isInterface()) continue;
                Method[] methods = ft.getDeclaredMethods();
                if (methods.length == 1 && methods[0].getReturnType() == void.class) {
                    return f;
                }
            }
        }
        return null;
    }

    private static void setTwoStateChecked(Object pref, boolean checked) {
        if (pref == null) return;
        try {
            Method m = findMethod(pref.getClass(), "k", boolean.class);
            if (m == null) m = findMethod(pref.getClass(), "setChecked", boolean.class);
            if (m != null) m.invoke(pref, checked);
        } catch (Throwable ignored) {}
    }

    private static Object findPreferenceByKeyOrRes(Object fragment, Context ctx, String key) {
        try {
            // Try CommonPreferenceFragment.aW(int resId) when string key exists in Gboard resources
            int resId = ctx.getResources().getIdentifier(key, "string", ctx.getPackageName());
            if (resId != 0) {
                Method aW = findMethod(fragment.getClass(), "aW", int.class);
                if (aW != null) {
                    Object found = aW.invoke(fragment, resId);
                    if (found != null) return found;
                }
            }
            String resolvedKey = resId != 0 ? ctx.getString(resId) : key;
            Method getScreen = findMethod(fragment.getClass(), "getPreferenceScreen");
            if (getScreen != null) {
                Object screen = getScreen.invoke(fragment);
                Object found = findInPreferenceGroup(screen, resolvedKey, key);
                if (found != null) return found;
            }
            Method findPref = findMethod(fragment.getClass(), "findPreference", CharSequence.class);
            if (findPref != null) {
                Object found = findPref.invoke(fragment, resolvedKey);
                if (found != null) return found;
                return findPref.invoke(fragment, key);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object findInPreferenceGroup(Object group, String keyA, String keyB) {
        if (group == null) return null;
        try {
            Method getKey = findMethod(group.getClass(), "getKey");
            if (getKey != null) {
                Object k = getKey.invoke(group);
                if (keyA.equals(k) || keyB.equals(k)) return group;
            }
            Method countM = findMethod(group.getClass(), "getPreferenceCount");
            Method getM = findMethod(group.getClass(), "getPreference", int.class);
            if (countM == null || getM == null) return null;
            int n = (int) countM.invoke(group);
            for (int i = 0; i < n; i++) {
                Object child = getM.invoke(group, i);
                Object hit = findInPreferenceGroup(child, keyA, keyB);
                if (hit != null) return hit;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Context extractFragmentContext(Object fragment) {
        try {
            Method getContext = findMethod(fragment.getClass(), "getContext");
            if (getContext != null) {
                Object ctx = getContext.invoke(fragment);
                if (ctx instanceof Context c) return c;
            }
            Method requireContext = findMethod(fragment.getClass(), "requireContext");
            if (requireContext != null) {
                Object ctx = requireContext.invoke(fragment);
                if (ctx instanceof Context c) return c;
            }
        } catch (Throwable ignored) {}
        return RamblerFlagRuntime.resolveContext();
    }

    private static Method findMethod(Class<?> owner, String name, Class<?>... params) {
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }

    private static Method findMethodByParamCountAndInterface(Class<?> owner, String name) {
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (name.equals(m.getName()) && m.getParameterCount() == 1
                        && m.getParameterTypes()[0].isInterface()) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }
}

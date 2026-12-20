/*
 * Native Gboard header-strip waveform host for Standard Voice Typing (reusing RamblerWaveformRuntime & 56 styles).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import java.lang.ref.WeakReference;

/** Hooks Gboard's Standard voice UI lifecycle so all 56 Rambler waveform styles animate across every mode. */
public final class RamblerStandardWaveformHost {
    static final long RESYNC_DELAY_MS = 120L;

    private static volatile Handler mainHandlerInstance;
    private static WeakReference<InputMethodService> serviceRef = new WeakReference<>(null);
    private static WeakReference<View> hostViewRef = new WeakReference<>(null);
    private static Drawable previousHostBg, attachedHostBg;
    private static RamblerLegacyWaveformDrawable waveformDrawable;
    private static boolean sessionActive;
    private static int sessionGen;
    private static Runnable pendingResyncRunnable;

    private RamblerStandardWaveformHost() {}

    private static Handler mainHandler() {
        Handler h = mainHandlerInstance;
        if (h != null) return h;
        synchronized (RamblerStandardWaveformHost.class) {
            if (mainHandlerInstance == null) mainHandlerInstance = new Handler(Looper.getMainLooper());
            return mainHandlerInstance;
        }
    }

    public static void onInputViewStarted(InputMethodService service) {
        if (service != null) serviceRef = new WeakReference<>(service);
    }

    public static void onInputViewFinished() {
        onStandardVoiceStop();
        serviceRef = new WeakReference<>(null);
    }

    public static boolean isSessionActive() { return sessionActive; }

    public static void onStandardVoiceStart(Context ctx) {
        if (RamblerOfflineVoiceController.isSessionActive()) return;
        if (ctx != null) RamblerWaveformRuntime.seedApplicationContext(ctx);
        final int gen = ++sessionGen;
        sessionActive = true;
        cancelResync();
        RamblerVoiceOrbRuntime.onVoiceSessionStart();
        runOnMain(() -> {
            if (!sessionActive || sessionGen != gen || RamblerOfflineVoiceController.isSessionActive()) return;
            if (!RamblerVoiceOrbRuntime.isFloatingModeActive()) {
                attachToHeaderIfPossible(resolveService());
                scheduleResync(gen);
            }
        });
    }

    public static void onStandardSpeechLevel(int level) {
        if (RamblerOfflineVoiceController.isSessionActive()) return;
        final int norm = level < 0 ? 100 : Math.max(0, Math.min(100, level));
        RamblerVoiceOrbRuntime.onVoiceSpeechLevel(norm);
        runOnMain(() -> {
            if (!sessionActive || RamblerOfflineVoiceController.isSessionActive()
                    || RamblerVoiceOrbRuntime.isFloatingModeActive()) return;
            View hv = hostViewRef.get();
            if (hv == null || waveformDrawable == null || hv.getBackground() != attachedHostBg) {
                attachToHeaderIfPossible(resolveService());
                hv = hostViewRef.get();
            }
            RamblerLegacyWaveformDrawable d = waveformDrawable;
            if (d != null && hv != null) {
                RamblerWaveformRuntime.onSpeechLevel(norm, d, hv);
                d.notifySpeechLevel();
            }
        });
    }

    public static void onStandardVoiceStop() {
        final boolean wasActive = sessionActive;
        sessionActive = false;
        sessionGen++;
        cancelResync();
        runOnMain(() -> {
            detachWaveformOnly();
            if ((wasActive || !RamblerOfflineVoiceController.isSessionActive())
                    && !RamblerOfflineVoiceController.isSessionActive()) {
                RamblerVoiceOrbRuntime.onVoiceStop();
            }
        });
    }

    private static void scheduleResync(int gen) {
        cancelResync();
        Runnable task = () -> {
            pendingResyncRunnable = null;
            if (!sessionActive || sessionGen != gen || RamblerOfflineVoiceController.isSessionActive()
                    || RamblerVoiceOrbRuntime.isFloatingModeActive()) return;
            View hv = hostViewRef.get();
            if (hv == null || waveformDrawable == null || hv.getBackground() != attachedHostBg) {
                attachToHeaderIfPossible(resolveService());
            }
        };
        pendingResyncRunnable = task;
        mainHandler().postDelayed(task, RESYNC_DELAY_MS);
    }

    private static void cancelResync() {
        Runnable r = pendingResyncRunnable;
        pendingResyncRunnable = null;
        if (r != null) mainHandler().removeCallbacks(r);
    }

    private static void attachToHeaderIfPossible(InputMethodService svc) {
        View host = resolveWaveHost(svc);
        if (host == null) return;
        detachWaveformOnly();
        RamblerLegacyWaveformDrawable d = new RamblerLegacyWaveformDrawable();
        Drawable prev = host.getBackground();
        Drawable applied = prev != null ? new LayerDrawable(new Drawable[] {prev, d}) : d;
        if (applied instanceof LayerDrawable ld) ld.setPaddingMode(LayerDrawable.PADDING_MODE_STACK);
        hostViewRef = new WeakReference<>(host);
        previousHostBg = prev;
        attachedHostBg = applied;
        waveformDrawable = d;
        host.setBackground(applied);
        RamblerWaveformRuntime.onAttach(host, d);
        d.start();
    }

    private static void detachWaveformOnly() {
        RamblerLegacyWaveformDrawable d = waveformDrawable;
        View hv = hostViewRef.get();
        Drawable exp = attachedHostBg, rest = previousHostBg;
        waveformDrawable = null;
        attachedHostBg = null;
        previousHostBg = null;
        hostViewRef = new WeakReference<>(null);
        if (d != null) d.markSessionStopped();
        if (hv != null && exp != null && hv.getBackground() == exp) {
            try { hv.setBackground(rest); } catch (Throwable ignored) {}
        }
    }

    private static View resolveWaveHost(InputMethodService svc) {
        if (svc == null) return null;
        try {
            Dialog d = svc.getWindow();
            Window w = d == null ? null : d.getWindow();
            if (!(w != null && w.getDecorView() instanceof ViewGroup decorGroup)) return null;
            Context uiCtx = decorGroup.getContext() != null ? decorGroup.getContext() : svc;
            ViewGroup holder = RamblerOfflineHeaderBarHost.findHeaderHolder(uiCtx, decorGroup);
            if (holder == null) return null;
            View inner = RamblerOfflineHeaderBarHost.findScaledKeyboardViewInner(holder);
            return inner != null ? inner : holder;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static InputMethodService resolveService() {
        InputMethodService s = serviceRef.get();
        if (s == null) s = RamblerVoiceOrbRuntime.getActiveInputMethodService();
        if (s == null) s = RamblerAtMentionStripRuntime.getActiveService();
        return s;
    }

    private static void runOnMain(Runnable action) {
        if (action == null) return;
        Looper ml = Looper.getMainLooper();
        if (ml != null && Looper.myLooper() == ml) action.run();
        else mainHandler().post(action);
    }

    static boolean isAttachedForTesting() {
        View hv = hostViewRef.get();
        return sessionActive && hv != null && waveformDrawable != null && hv.getBackground() == attachedHostBg;
    }

    static Drawable installedDrawableForTesting() { return waveformDrawable; }

    static void resetForTesting() {
        sessionActive = false;
        sessionGen++;
        cancelResync();
        detachWaveformOnly();
        serviceRef = new WeakReference<>(null);
    }
}

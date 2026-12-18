/*
 * Optional lightweight "Translate" button under Gboard's top toolbar strip.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.lang.ref.WeakReference;

/** Renders a theme-matched Translation Mode pill tucked beneath Gboard's top toolbar strip. */
public final class RamblerVoiceTranslateStripOverlay {
    public static final String PILL_TAG = "rambler_voice_translate_under_strip_pill";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<InputMethodService> serviceRef = new WeakReference<>(null);
    private static WeakReference<View> pillRef = new WeakReference<>(null);

    private RamblerVoiceTranslateStripOverlay() {}

    public static void onInputViewStarted(InputMethodService service) {
        serviceRef = new WeakReference<>(service);
        RamblerVoiceTranslateRuntime.setStripBadgeRefreshListener(() -> sync(serviceRef.get()));
        MAIN.postDelayed(() -> sync(serviceRef.get()), 60L);
    }

    public static void onInputViewFinished() {
        RamblerVoiceTranslateRuntime.setStripBadgeRefreshListener(null);
        removeExisting();
        serviceRef = new WeakReference<>(null);
    }

    public static void sync(InputMethodService service) {
        if (service == null) return;
        try {
            Dialog d = service.getWindow();
            Window w = d == null ? null : d.getWindow();
            if (!(w != null && w.getDecorView() instanceof ViewGroup decorGroup)) return;
            if (!shouldShowOverlayPill(service) || RamblerOfflineVoiceController.isSessionActive()
                    || RamblerVoiceOrbRuntime.isFloatingModeActive()
                    || decorGroup.findViewWithTag(RamblerToolbarAccessPoint.VOICE_TRANSLATE_TOKEN) != null) {
                removeExisting(); return;
            }
            ViewGroup targetParent = RamblerOfflineHeaderBarHost.findHeaderHolder(service, decorGroup);
            if (targetParent == null) { removeExisting(); return; }
            RamblerKeyboardThemeSampler.KeyboardPalette pal =
                    RamblerKeyboardThemeSampler.sampleFromInputView(service, decorGroup, null, false);
            RamblerVoiceTranslateSettings.Snapshot s = RamblerVoiceTranslateSettings.snapshot(service);
            View existing = targetParent.findViewWithTag(PILL_TAG);
            TextView pill = existing instanceof TextView tv ? tv : createPillView(service);
            pill.setText((s.enabled ? "\u21C4 " : "") + RamblerVoiceTranslateSettings.formatCompactBadge(service));
            pill.setTextColor(s.enabled ? pal.onAccent : pal.foreground);
            pill.setBackground(RamblerUiFactory.roundedBg(
                    service, s.enabled ? pal.accent : pal.surfaceElevated, 999, 1, s.enabled ? pal.accent : pal.border));
            pill.setOnClickListener(v -> RamblerVoiceTranslateSheet.show(service));
            if (pill.getParent() == null) {
                if (targetParent instanceof LinearLayout) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.gravity = Gravity.CENTER_HORIZONTAL;
                    lp.topMargin = HexInlineMenuView.dp(service, 2); lp.bottomMargin = HexInlineMenuView.dp(service, 3);
                    targetParent.addView(pill, lp);
                } else {
                    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
                    lp.topMargin = HexInlineMenuView.dp(service, 44); lp.setMarginEnd(HexInlineMenuView.dp(service, 8));
                    targetParent.addView(pill, lp);
                }
            }
            pillRef = new WeakReference<>(pill);
        } catch (Throwable ignored) {}
    }

    static boolean shouldShowOverlayPill(Context ctx) {
        if (ctx == null) return false;
        RamblerVoiceTranslateSettings.Snapshot s = RamblerVoiceTranslateSettings.snapshot(ctx);
        return s.showButtonUnderStrip && (s.alwaysShowUnderStrip || s.enabled || RamblerEnhancementsSettings.isOfflineVoiceMode(ctx));
    }

    private static void removeExisting() {
        View existing = pillRef.get();
        pillRef = new WeakReference<>(null);
        if (existing != null && existing.getParent() instanceof ViewGroup p) p.removeView(existing);
    }

    private static TextView createPillView(Context ctx) {
        TextView tv = RamblerUiFactory.text(ctx, "Translate", 11.5f, Color.WHITE, true);
        tv.setTag(PILL_TAG); tv.setSingleLine(true);
        int h = HexInlineMenuView.dp(ctx, 11), v = HexInlineMenuView.dp(ctx, 4);
        tv.setPadding(h, v, h, v); tv.setClickable(true); tv.setFocusable(false);
        return tv;
    }
}

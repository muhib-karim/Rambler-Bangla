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
    private static WeakReference<View> pillRef = new WeakReference<>(null), observedHeaderRef = new WeakReference<>(null);
    private static View.OnLayoutChangeListener headerLayoutListener;
    private static final int[] TMP_OFFSET = new int[2];

    private RamblerVoiceTranslateStripOverlay() {}

    static void syncIfStarted() { InputMethodService s = serviceRef.get(); if (s != null) sync(s); }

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
                    || decorGroup.findViewWithTag(RamblerOfflineHeaderBarHost.OVERLAY_TAG) != null
                    || decorGroup.findViewWithTag(RamblerToolbarAccessPoint.VOICE_TRANSLATE_TOKEN) != null) {
                removeExisting(); return;
            }
            ViewGroup headerHolder = RamblerOfflineHeaderBarHost.findHeaderHolder(service, decorGroup);
            if (headerHolder == null) { removeExisting(); return; }
            RamblerKeyboardThemeSampler.KeyboardPalette pal =
                    RamblerKeyboardThemeSampler.sampleFromInputView(service, decorGroup, null, false);
            RamblerVoiceTranslateSettings.Snapshot s = RamblerVoiceTranslateSettings.snapshot(service);
            View staleInHeader = headerHolder.findViewWithTag(PILL_TAG);
            if (staleInHeader != null && staleInHeader.getParent() instanceof ViewGroup hp && hp != decorGroup) hp.removeView(staleInHeader);
            View existing = decorGroup.findViewWithTag(PILL_TAG);
            if (existing != null && existing.getParent() instanceof ViewGroup ep && ep != decorGroup) ep.removeView(existing);
            TextView pill = existing instanceof TextView tv ? tv : createPillView(service);
            pill.setText((s.enabled ? "\u21C4 " : "") + RamblerVoiceTranslateSettings.formatCompactBadge(service));
            pill.setTextColor(s.enabled ? pal.onAccent : pal.foreground);
            pill.setBackground(RamblerUiFactory.roundedBg(
                    service, s.enabled ? pal.accent : pal.surfaceElevated, 999, 1, s.enabled ? pal.accent : pal.border));
            pill.setOnClickListener(v -> RamblerVoiceTranslateSheet.show(service));
            FrameLayout.LayoutParams lp = pill.getLayoutParams() instanceof FrameLayout.LayoutParams flp
                    ? flp : new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
            boolean changed = updatePillMargins(service, decorGroup, headerHolder, lp);
            if (pill.getParent() == null) decorGroup.addView(pill, lp);
            else if (changed) pill.setLayoutParams(lp);
            observeHeader(decorGroup, headerHolder, pill);
            pillRef = new WeakReference<>(pill);
        } catch (Throwable ignored) {}
    }

    static boolean shouldShowOverlayPill(Context ctx) {
        if (ctx == null) return false;
        RamblerVoiceTranslateSettings.Snapshot s = RamblerVoiceTranslateSettings.snapshot(ctx);
        return s.showButtonUnderStrip && (s.alwaysShowUnderStrip || s.enabled || RamblerEnhancementsSettings.isOfflineVoiceMode(ctx));
    }

    private static boolean updatePillMargins(Context ctx, ViewGroup decorGroup, View headerHolder, FrameLayout.LayoutParams lp) {
        RamblerOfflineHeaderBarHost.computeOffsetInAncestor(headerHolder, decorGroup, TMP_OFFSET);
        int headerH = headerHolder.getHeight() > 0 ? headerHolder.getHeight()
                : (headerHolder.getMeasuredHeight() > 0 ? headerHolder.getMeasuredHeight() : HexInlineMenuView.dp(ctx, 44));
        int decorW = decorGroup.getWidth() > 0 ? decorGroup.getWidth() : decorGroup.getMeasuredWidth();
        int holderW = headerHolder.getWidth() > 0 ? headerHolder.getWidth() : headerHolder.getMeasuredWidth();
        int pad = HexInlineMenuView.dp(ctx, 8);
        int topM = Math.max(0, TMP_OFFSET[1] + headerH + HexInlineMenuView.dp(ctx, 2));
        int rightM = (decorW > 0 && holderW > 0) ? Math.max(pad, decorW - (TMP_OFFSET[0] + holderW) + pad) : pad;
        if (lp.gravity == (Gravity.TOP | Gravity.END) && lp.topMargin == topM && lp.rightMargin == rightM) return false;
        lp.gravity = Gravity.TOP | Gravity.END; lp.topMargin = topM; lp.rightMargin = rightM;
        return true;
    }

    private static void observeHeader(ViewGroup decorGroup, View headerHolder, TextView pill) {
        View prev = observedHeaderRef.get();
        if (prev == headerHolder && headerLayoutListener != null) return;
        detachHeaderListener();
        headerLayoutListener = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (pill.getParent() == decorGroup && pill.getLayoutParams() instanceof FrameLayout.LayoutParams flp
                    && updatePillMargins(pill.getContext(), decorGroup, headerHolder, flp)) {
                pill.setLayoutParams(flp);
            }
        };
        headerHolder.addOnLayoutChangeListener(headerLayoutListener);
        observedHeaderRef = new WeakReference<>(headerHolder);
    }

    private static void detachHeaderListener() {
        View prev = observedHeaderRef.get(); View.OnLayoutChangeListener ll = headerLayoutListener;
        observedHeaderRef = new WeakReference<>(null); headerLayoutListener = null;
        if (prev != null && ll != null) try { prev.removeOnLayoutChangeListener(ll); } catch (Throwable ignored) {}
    }

    private static void removeExisting() {
        detachHeaderListener();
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

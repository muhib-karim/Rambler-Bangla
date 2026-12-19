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
    private static final String STRIP_ROW_TAG = "rambler_voice_translate_under_strip_row";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<InputMethodService> serviceRef = new WeakReference<>(null);
    private static WeakReference<View> pillRef = new WeakReference<>(null), stripRootRef = new WeakReference<>(null), observedHeaderRef = new WeakReference<>(null);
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
            if (headerHolder == null || headerHolder.getVisibility() != View.VISIBLE || (headerHolder.isAttachedToWindow() && !headerHolder.isShown())) {
                removeExisting(); return;
            }
            RamblerKeyboardThemeSampler.KeyboardPalette pal =
                    RamblerKeyboardThemeSampler.sampleFromInputView(service, decorGroup, null, false);
            RamblerVoiceTranslateSettings.Snapshot s = RamblerVoiceTranslateSettings.snapshot(service);
            View staleInHeader = headerHolder.findViewWithTag(PILL_TAG);
            if (staleInHeader != null && staleInHeader.getParent() instanceof ViewGroup hp && hp != decorGroup) hp.removeView(staleInHeader);
            View existing = decorGroup.findViewWithTag(PILL_TAG);
            TextView pill = existing instanceof TextView tv ? tv : createPillView(service);
            pill.setText((s.enabled ? "\u21C4 " : "") + RamblerVoiceTranslateSettings.formatCompactBadge(service));
            pill.setTextColor(s.enabled ? pal.onAccent : pal.foreground);
            pill.setBackground(RamblerUiFactory.roundedBg(
                    service, s.enabled ? pal.accent : pal.surfaceElevated, 999, 1, s.enabled ? pal.accent : pal.border));
            pill.setOnClickListener(v -> RamblerVoiceTranslateSheet.show(service));

            if (headerHolder.getParent() instanceof LinearLayout kh && kh.getOrientation() == LinearLayout.VERTICAL) {
                detachHeaderListener();
                View existingRow = kh.findViewWithTag(STRIP_ROW_TAG);
                FrameLayout row = existingRow instanceof FrameLayout fl ? fl : new FrameLayout(service);
                row.setTag(STRIP_ROW_TAG); row.setBackgroundColor(pal.surface);
                row.setPadding(HexInlineMenuView.dp(service, 8), HexInlineMenuView.dp(service, 2), HexInlineMenuView.dp(service, 8), HexInlineMenuView.dp(service, 3));
                if (pill.getParent() instanceof ViewGroup pp && pp != row) pp.removeView(pill);
                if (pill.getParent() == null) {
                    row.addView(pill, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
                }
                int desiredIdx = Math.min(kh.getChildCount(), kh.indexOfChild(headerHolder) + 1);
                if (row.getParent() != kh) {
                    if (row.getParent() instanceof ViewGroup oldP) oldP.removeView(row);
                    kh.addView(row, desiredIdx, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                } else if (kh.indexOfChild(row) != desiredIdx && kh.indexOfChild(row) + 1 != desiredIdx) {
                    kh.removeView(row);
                    kh.addView(row, Math.min(kh.getChildCount(), kh.indexOfChild(headerHolder) + 1),
                            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                stripRootRef = new WeakReference<>(row); pillRef = new WeakReference<>(pill);
            } else {
                removeViewIfAttached(stripRootRef.get() != pill ? stripRootRef.get() : null);
                if (pill.getParent() instanceof ViewGroup ep && ep != decorGroup) ep.removeView(pill);
                FrameLayout.LayoutParams lp = pill.getLayoutParams() instanceof FrameLayout.LayoutParams flp
                        ? flp : new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
                boolean changed = updatePillMargins(service, decorGroup, headerHolder, lp);
                if (pill.getParent() == null) decorGroup.addView(pill, lp);
                else if (changed) pill.setLayoutParams(lp);
                observeHeader(decorGroup, headerHolder, pill);
                stripRootRef = new WeakReference<>(pill); pillRef = new WeakReference<>(pill);
            }
        } catch (Throwable ignored) {}
    }

    static boolean shouldShowOverlayPill(Context ctx) {
        if (ctx == null) return false;
        RamblerVoiceTranslateSettings.Snapshot s = RamblerVoiceTranslateSettings.snapshot(ctx);
        return s.showButtonUnderStrip && (s.alwaysShowUnderStrip || s.enabled);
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

    private static void removeViewIfAttached(View v) { if (v != null && v.getParent() instanceof ViewGroup p) p.removeView(v); }

    private static void removeExisting() {
        detachHeaderListener();
        View root = stripRootRef.get(), existing = pillRef.get();
        stripRootRef = new WeakReference<>(null); pillRef = new WeakReference<>(null);
        removeViewIfAttached(root);
        if (existing != root) removeViewIfAttached(existing);
    }

    private static TextView createPillView(Context ctx) {
        TextView tv = RamblerUiFactory.text(ctx, "Translate", 11.5f, Color.WHITE, true);
        tv.setTag(PILL_TAG); tv.setSingleLine(true);
        int h = HexInlineMenuView.dp(ctx, 11), v = HexInlineMenuView.dp(ctx, 4);
        tv.setPadding(h, v, h, v); tv.setClickable(true); tv.setFocusable(false);
        return tv;
    }
}

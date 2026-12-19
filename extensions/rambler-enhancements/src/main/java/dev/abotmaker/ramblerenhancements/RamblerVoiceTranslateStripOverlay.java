/*
 * Compact inline "⇄ <LANG>" indicator positioned beside Gboard's microphone button when Translation is ON.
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

/** Renders a compact inline Translation indicator inside Gboard's header strip beside the mic button. */
public final class RamblerVoiceTranslateStripOverlay {
    public static final String PILL_TAG = "rambler_voice_translate_under_strip_pill";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean inputViewActive;
    private static final Runnable REFRESH_LISTENER = RamblerVoiceTranslateStripOverlay::syncIfStarted;
    private static WeakReference<InputMethodService> serviceRef = new WeakReference<>(null);
    private static WeakReference<View> pillRef = new WeakReference<>(null), observedHeaderRef = new WeakReference<>(null);
    private static View.OnLayoutChangeListener headerLayoutListener;
    private static final int[] TMP_OFFSET = new int[2];

    private RamblerVoiceTranslateStripOverlay() {}

    private static InputMethodService resolveActiveService(InputMethodService hint) {
        InputMethodService resolved = hint != null ? hint : serviceRef.get();
        if (resolved == null) resolved = RamblerVoiceOrbRuntime.getActiveInputMethodService();
        if (resolved == null) resolved = RamblerAtMentionStripRuntime.getActiveService();
        if (resolved != null) serviceRef = new WeakReference<>(resolved);
        return resolved;
    }

    static void syncIfStarted() {
        if (!inputViewActive) return;
        InputMethodService s = resolveActiveService(null);
        if (s == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) sync(s);
        else MAIN.post(() -> sync(s));
    }

    static void scheduleSyncIfStarted(InputMethodService hint) {
        if (!inputViewActive) return;
        InputMethodService s = resolveActiveService(hint);
        if (s == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) sync(s);
        else MAIN.post(() -> sync(s));
        MAIN.removeCallbacks(REFRESH_LISTENER);
        MAIN.postDelayed(REFRESH_LISTENER, 150L);
    }

    public static void onInputViewStarted(InputMethodService service) {
        inputViewActive = true;
        serviceRef = new WeakReference<>(service);
        RamblerVoiceTranslateRuntime.setStripBadgeRefreshListener(REFRESH_LISTENER);
        MAIN.removeCallbacks(REFRESH_LISTENER);
        MAIN.postDelayed(REFRESH_LISTENER, 60L);
    }

    public static void onInputViewFinished() {
        inputViewActive = false;
        MAIN.removeCallbacks(REFRESH_LISTENER);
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
            View secondToolbarTranslateBtn = decorGroup.findViewWithTag(RamblerToolbarAccessPoint.VOICE_TRANSLATE_TOKEN);
            boolean secondToolbarTranslateVisible = secondToolbarTranslateBtn != null
                    && secondToolbarTranslateBtn.getVisibility() == View.VISIBLE
                    && (!secondToolbarTranslateBtn.isAttachedToWindow() || secondToolbarTranslateBtn.isShown());
            if (!shouldShowOverlayPill(service) || RamblerOfflineVoiceController.isSessionActive()
                    || RamblerVoiceOrbRuntime.isFloatingModeActive()
                    || RamblerVoiceTranslateSheet.isShowing()
                    || HexInlineMenuView.isShowing()
                    || decorGroup.findViewWithTag(RamblerOfflineHeaderBarHost.OVERLAY_TAG) != null
                    || secondToolbarTranslateVisible) {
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
            pill.setText("\u21C4 " + RamblerVoiceTranslateSettings.badgeForCode(s.targetLang));
            pill.setContentDescription("Voice Translate active: " + RamblerVoiceTranslateSettings.formatCompactBadge(service) + ", tap to configure");
            pill.setTextColor(pal.onAccent);
            pill.setBackground(RamblerUiFactory.roundedBg(service, pal.accent, 999, 1, pal.accent));
            pill.setVisibility(View.VISIBLE);
            pill.setElevation(HexInlineMenuView.dp(service, 4));
            pill.setOnClickListener(v -> RamblerVoiceTranslateSheet.show(service));

            if (pill.getParent() instanceof ViewGroup ep && ep != decorGroup) ep.removeView(pill);
            FrameLayout.LayoutParams lp = pill.getLayoutParams() instanceof FrameLayout.LayoutParams flp
                    ? flp : new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
            boolean changed = updatePillMargins(service, decorGroup, headerHolder, pill, lp);
            if (pill.getParent() == null) decorGroup.addView(pill, lp);
            else if (changed) pill.setLayoutParams(lp);
            pill.bringToFront();
            decorGroup.requestLayout();
            observeHeader(decorGroup, headerHolder, pill);
            pillRef = new WeakReference<>(pill);
        } catch (Throwable err) {
            android.util.Log.w("RamblerVoiceTranslate", "Strip overlay sync failed", err);
        }
    }

    static boolean shouldShowOverlayPill(Context ctx) {
        if (ctx == null) return false;
        RamblerVoiceTranslateSettings.Snapshot s = RamblerVoiceTranslateSettings.snapshot(ctx);
        return s.enabled && s.showButtonUnderStrip;
    }

    private static boolean updatePillMargins(Context ctx, ViewGroup decorGroup, View headerHolder, TextView pill, FrameLayout.LayoutParams lp) {
        RamblerOfflineHeaderBarHost.computeOffsetInAncestor(headerHolder, decorGroup, TMP_OFFSET);
        int headerH = headerHolder.getHeight() > 0 ? headerHolder.getHeight()
                : (headerHolder.getMeasuredHeight() > 0 ? headerHolder.getMeasuredHeight() : HexInlineMenuView.dp(ctx, 44));
        int decorW = decorGroup.getWidth() > 0 ? decorGroup.getWidth() : decorGroup.getMeasuredWidth();
        int holderW = headerHolder.getWidth() > 0 ? headerHolder.getWidth() : headerHolder.getMeasuredWidth();
        int rightSlotId = (decorGroup != null ? decorGroup.getResources() : headerHolder.getResources())
                .getIdentifier("key_pos_header_power_key", "id", ctx.getPackageName());
        View rightSlot = rightSlotId != 0 ? headerHolder.findViewById(rightSlotId) : null;
        int rightEdgeInset = HexInlineMenuView.dp(ctx, 48);
        if (rightSlot != null && rightSlot.getWidth() > 0) {
            rightEdgeInset = rightSlot.getWidth();
            if (headerHolder instanceof ViewGroup hg && holderW > 0) {
                int[] slotOffset = new int[2];
                if (RamblerOfflineHeaderBarHost.computeOffsetInAncestor(rightSlot, hg, slotOffset)) {
                    rightEdgeInset = Math.max(rightEdgeInset, holderW - slotOffset[0]);
                }
            }
        }
        int pillH = pill.getMeasuredHeight();
        if (pillH <= 0) {
            try { pill.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED); pillH = pill.getMeasuredHeight(); } catch (Throwable ignored) {}
            if (pillH <= 0) pillH = HexInlineMenuView.dp(ctx, 26);
        }
        int topM = Math.max(0, TMP_OFFSET[1] + Math.max(0, (headerH - pillH) / 2));
        int holderTrailing = (decorW > 0 && holderW > 0) ? Math.max(0, decorW - (TMP_OFFSET[0] + holderW)) : 0;
        int rightM = Math.max(HexInlineMenuView.dp(ctx, 4), holderTrailing + rightEdgeInset + HexInlineMenuView.dp(ctx, 4));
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
                    && updatePillMargins(pill.getContext(), decorGroup, headerHolder, pill, flp)) {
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
        TextView tv = RamblerUiFactory.text(ctx, "\u21C4 EN", 11f, Color.WHITE, true);
        tv.setTag(PILL_TAG); tv.setSingleLine(true);
        int h = HexInlineMenuView.dp(ctx, 8), v = HexInlineMenuView.dp(ctx, 3);
        tv.setPadding(h, v, h, v); tv.setClickable(true); tv.setFocusable(false);
        return tv;
    }
}

/*
 * Anomaly Hex in-IME Offline Voice Bar view (waveform, streaming partials, translate badge).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Floating in-IME bar for Offline Voice Mode matching Anomaly Hex's Android {@code VoiceBarView}
 * with collapsible Voice-Only bar toggle, live 56-style {@link RamblerWaveformEngine} visualizer,
 * streaming Humming VAD partial transcript preview, Universal Translate pill, and 1-tap Offline
 * Studio model download banner when no ASR pack is installed.
 */
public final class HexOfflineVoiceBarView extends LinearLayout {
    public interface Listener {
        void onCancelClicked();
        void onFinishClicked();
        void onMenuClicked();
        void onTranslateChipClicked();
        void onDownloadModelClicked();
        void onToggleVoiceOnlyClicked();
    }

    private Listener listener;
    private RamblerKeyboardThemeSampler.KeyboardPalette palette;

    private final TextView cancelBtn;
    private final TextView menuBtn;
    private final TextView translateChip;
    private final TextView collapseBtn;
    private final TextView finishBtn;
    private final TextView partialView;
    private final TextView statusView;
    private final LinearLayout missingModelRow;
    private final TextView missingModelMsg;
    private final TextView downloadModelBtn;
    private final LiveWaveCanvas waveCanvas;

    private boolean voiceOnlyMode;
    private HexDotScopeSimulation.Stage waveStage = HexDotScopeSimulation.Stage.RECORDING;
    private float speechLevel01;

    public HexOfflineVoiceBarView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setClickable(true);
        setFocusable(false);
        this.palette = RamblerKeyboardThemeSampler.fallbackPalette(context, null);

        int hPad = dp(10);
        int vPad = dp(8);
        setPadding(hPad, vPad, hPad, vPad);

        // Missing-model banner (hidden unless ASR model is absent)
        missingModelRow = new LinearLayout(context);
        missingModelRow.setOrientation(HORIZONTAL);
        missingModelRow.setGravity(Gravity.CENTER_VERTICAL);
        missingModelRow.setPadding(dp(8), dp(6), dp(8), dp(6));
        missingModelRow.setVisibility(GONE);

        missingModelMsg = new TextView(context);
        missingModelMsg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        missingModelMsg.setMaxLines(2);
        missingModelMsg.setEllipsize(TextUtils.TruncateAt.END);
        missingModelRow.addView(missingModelMsg, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        downloadModelBtn = makeActionText(context, "Download Models", true);
        downloadModelBtn.setOnClickListener(v -> {
            if (listener != null) listener.onDownloadModelClicked();
        });
        missingModelRow.addView(downloadModelBtn, wrapMarginLeft(8));
        addView(missingModelRow, matchWrapBottom(6));

        // Main control strip
        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        cancelBtn = makeIconBtn(context, "\u2715", "Cancel offline dictation");
        cancelBtn.setOnClickListener(v -> {
            if (listener != null) listener.onCancelClicked();
        });
        topRow.addView(cancelBtn, wrapMarginRight(6));

        menuBtn = makeIconBtn(context, "\u2B21", "Open Hex menu");
        menuBtn.setOnClickListener(v -> {
            if (listener != null) listener.onMenuClicked();
        });
        topRow.addView(menuBtn, wrapMarginRight(6));

        waveCanvas = new LiveWaveCanvas(context);
        LayoutParams waveLp = new LayoutParams(0, dp(36), 1f);
        topRow.addView(waveCanvas, waveLp);

        translateChip = makeActionText(context, "Translate", false);
        translateChip.setOnClickListener(v -> {
            if (listener != null) listener.onTranslateChipClicked();
        });
        topRow.addView(translateChip, wrapMarginLeft(6));

        collapseBtn = makeIconBtn(context, "\u2922", "Toggle voice-only compact bar");
        collapseBtn.setOnClickListener(v -> {
            if (listener != null) listener.onToggleVoiceOnlyClicked();
        });
        topRow.addView(collapseBtn, wrapMarginLeft(4));

        finishBtn = makeIconBtn(context, "\u2713", "Finish and insert text");
        finishBtn.setOnClickListener(v -> {
            if (listener != null) listener.onFinishClicked();
        });
        topRow.addView(finishBtn, wrapMarginLeft(6));

        addView(topRow);

        // Live streaming partial preview + status line (hidden in voice-only bar mode)
        LinearLayout metaRow = new LinearLayout(context);
        metaRow.setOrientation(HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        metaRow.setPadding(dp(4), dp(5), dp(4), 0);

        partialView = new TextView(context);
        partialView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        partialView.setSingleLine(true);
        partialView.setEllipsize(TextUtils.TruncateAt.START);
        metaRow.addView(partialView, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusView = new TextView(context);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        statusView.setSingleLine(true);
        metaRow.addView(statusView, wrapMarginLeft(8));

        addView(metaRow);
        applyPalette(this.palette);
        refreshFromSettings();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void applyPalette(RamblerKeyboardThemeSampler.KeyboardPalette nextPalette) {
        if (nextPalette == null) return;
        this.palette = nextPalette;
        setBackground(RamblerUiFactory.roundedBg(
                getContext(), nextPalette.surface, 16, 1, nextPalette.border));

        styleIconBtn(cancelBtn, nextPalette, false);
        styleIconBtn(menuBtn, nextPalette, false);
        styleIconBtn(collapseBtn, nextPalette, voiceOnlyMode);
        styleIconBtn(finishBtn, nextPalette, true);

        partialView.setTextColor(nextPalette.foreground);
        statusView.setTextColor(nextPalette.foregroundMuted);

        missingModelRow.setBackground(RamblerUiFactory.roundedBg(
                getContext(), nextPalette.surfaceElevated, 10, 1, nextPalette.border));
        missingModelMsg.setTextColor(nextPalette.foreground);
        downloadModelBtn.setBackground(RamblerUiFactory.roundedBg(
                getContext(), nextPalette.accent, 999, 0, nextPalette.accent));
        downloadModelBtn.setTextColor(nextPalette.onAccent);

        refreshTranslateBadge();
    }

    public void refreshFromSettings() {
        HexOfflineSettings.Snapshot hexCfg = HexOfflineSettings.snapshot(getContext());
        setVoiceOnlyMode(hexCfg.voiceOnlyBar);
        refreshTranslateBadge();
        statusView.setText(HexOfflineSettings.normalizeLanguage(hexCfg.language).toUpperCase(java.util.Locale.US)
                + " \u00B7 " + HexOfflineSettings.displayStyleName(hexCfg.style));
    }

    public void refreshTranslateBadge() {
        RamblerVoiceTranslateSettings.Snapshot tCfg =
                RamblerVoiceTranslateSettings.snapshot(getContext());
        String badge = RamblerVoiceTranslateSettings.formatCompactBadge(getContext());
        translateChip.setText(tCfg.enabled ? ("\u21C4 " + badge) : badge);
        translateChip.setTextColor(tCfg.enabled ? palette.onAccent : palette.foreground);
        translateChip.setBackground(RamblerUiFactory.roundedBg(
                getContext(), tCfg.enabled ? palette.accent : palette.surfaceElevated, 999, 1,
                tCfg.enabled ? palette.accent : palette.border));
    }

    public void setVoiceOnlyMode(boolean voiceOnly) {
        this.voiceOnlyMode = voiceOnly;
        View metaRow = partialView.getParent() instanceof View v ? v : null;
        if (metaRow != null) {
            metaRow.setVisibility(voiceOnly ? GONE : VISIBLE);
        }
        translateChip.setVisibility(voiceOnly ? GONE : VISIBLE);
        styleIconBtn(collapseBtn, palette, voiceOnly);
    }

    public void setPartialText(String partial) {
        if (partial == null || partial.trim().isEmpty()) {
            partialView.setText(waveStage == HexDotScopeSimulation.Stage.PROCESSING
                    ? "Processing locally..." : "Listening offline...");
        } else {
            partialView.setText(partial.trim());
        }
    }

    public void setStage(HexDotScopeSimulation.Stage stage) {
        this.waveStage = stage != null ? stage : HexDotScopeSimulation.Stage.RECORDING;
        if (this.waveStage == HexDotScopeSimulation.Stage.PROCESSING) {
            partialView.setText("Formatting locally...");
        }
        waveCanvas.invalidate();
    }

    public void setAudioLevel(float level01) {
        this.speechLevel01 = Math.max(0f, Math.min(1f, level01));
    }

    public void setMissingModelBanner(String message) {
        if (message == null || message.trim().isEmpty()) {
            missingModelRow.setVisibility(GONE);
        } else {
            missingModelMsg.setText(message);
            missingModelRow.setVisibility(VISIBLE);
        }
    }

    public void startAnimating() {
        waveCanvas.start();
    }

    public void stopAnimating() {
        waveCanvas.stop();
    }

    private void styleIconBtn(
            TextView tv, RamblerKeyboardThemeSampler.KeyboardPalette p, boolean accent) {
        tv.setTextColor(accent ? p.onAccent : p.foreground);
        tv.setBackground(RamblerUiFactory.roundedBg(
                getContext(), accent ? p.accent : p.surfaceElevated, 999, 1,
                accent ? p.accent : p.border));
    }

    private TextView makeIconBtn(Context ctx, String symbol, String desc) {
        TextView tv = new TextView(ctx);
        tv.setText(symbol);
        tv.setContentDescription(desc);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        int sz = dp(34);
        tv.setWidth(sz);
        tv.setHeight(sz);
        tv.setClickable(true);
        tv.setFocusable(false);
        return tv;
    }

    private TextView makeActionText(Context ctx, String label, boolean accent) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setPadding(dp(10), dp(6), dp(10), dp(6));
        tv.setClickable(true);
        tv.setFocusable(false);
        return tv;
    }

    private LayoutParams wrapMarginLeft(int marginDp) {
        LayoutParams lp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(dp(marginDp));
        return lp;
    }

    private LayoutParams wrapMarginRight(int marginDp) {
        LayoutParams lp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(marginDp));
        return lp;
    }

    private LayoutParams matchWrapBottom(int bottomDp) {
        LayoutParams lp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(bottomDp);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private final class LiveWaveCanvas extends View {
        private final RamblerWaveformEngine engine = new RamblerWaveformEngine();
        private final Rect bounds = new Rect();
        private boolean running;
        private long lastDrawMs;

        private final Runnable frameTicker = new Runnable() {
            @Override
            public void run() {
                if (!running) return;
                invalidate();
                postOnAnimation(this);
            }
        };

        LiveWaveCanvas(Context ctx) {
            super(ctx);
        }

        void start() {
            if (running) return;
            running = true;
            lastDrawMs = SystemClock.uptimeMillis();
            removeCallbacks(frameTicker);
            postOnAnimation(frameTicker);
        }

        void stop() {
            running = false;
            removeCallbacks(frameTicker);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            bounds.set(0, 0, w, h);
            float density = getResources().getDisplayMetrics().density;
            RamblerWaveformSettings.SettingsSnapshot snap = RamblerWaveformSettings.snapshotFromPreferences(
                    RamblerWaveformSettings.preferencesOrNull(getContext()));
            engine.configureDotScopeIfPresent(w, h, density, snap.getDotSpacingDp());
        }

        @Override
        protected void onDetachedFromWindow() {
            stop();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (getWidth() <= 4 || getHeight() <= 4) return;
            bounds.set(0, 0, getWidth(), getHeight());
            long now = SystemClock.uptimeMillis();
            float dt = lastDrawMs == 0L ? (1f / 60f) : Math.max(0.001f, Math.min(0.05f, (now - lastDrawMs) / 1000f));
            lastDrawMs = now;
            float density = getResources().getDisplayMetrics().density;
            RamblerWaveformSettings.SettingsSnapshot snap = RamblerWaveformSettings.snapshotFromPreferences(
                    RamblerWaveformSettings.preferencesOrNull(getContext()));
            float loudnessDb = -60f + speechLevel01 * 54f;
            engine.drawFrame(
                    canvas, bounds, density, 12f * density, 6f, 6f, 10f,
                    palette.dark, palette.accent, snap, waveStage,
                    dt, speechLevel01, loudnessDb, 1f, false, 0f);
        }
    }
}

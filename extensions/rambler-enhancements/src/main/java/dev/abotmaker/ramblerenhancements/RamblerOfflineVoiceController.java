/*
 * Unified Offline Voice Typing Controller (Hex UX + Humming VAD Streaming + Shobdo/ONNX Hook).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates 100% offline voice typing across Keyboard Mic, Floating Orb/Toolbar, and Spacebar:
 * <ul>
 *   <li>Captures 16 kHz PCM audio cleanly via {@link RamblerDirectAsrEngine.AudioRecorderFactory}</li>
 *   <li>Streams RMS levels into {@link HexOfflineVoiceBarView} and {@link RamblerVoiceOrbRuntime}</li>
 *   <li>Runs Humming-style VAD chunking + streaming partials into editor composing text</li>
 *   <li>Runs Anomaly Hex post-processing ({@link HexSpokenText}) and offline-only Universal Translation</li>
 *   <li>Records 2-strike post-dictation corrections via {@link HexLearnedFixesStore}</li>
 * </ul>
 */
public final class RamblerOfflineVoiceController {
    public static final String BAR_OVERLAY_TAG = "rambler_hex_offline_voice_bar_overlay";
    private static final int SAMPLE_RATE_HZ = 16_000;
    private static final int READ_CHUNK_SAMPLES = 640; // 40ms frames
    private static final int MAX_CAPTURE_SECONDS = 120;
    private static final float SPEECH_VAD_THRESHOLD = 0.045f;

    public interface OfflineSpeechBackend {
        boolean isReady(Context ctx, String engineId, String languageCode);
        String getMissingModelMessage(Context ctx, String engineId, String languageCode);
        String transcribePartial(Context ctx, short[] pcm16, int count, String engineId, String languageCode) throws Exception;
        String transcribeFinal(Context ctx, short[] pcm16, int count, String engineId, String languageCode) throws Exception;
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rambler-offline-voice");
        t.setDaemon(true);
        return t;
    });

    private static WeakReference<InputMethodService> serviceRef = new WeakReference<>(null);
    private static WeakReference<FrameLayout> barHostRef = new WeakReference<>(null);
    private static WeakReference<HexOfflineVoiceBarView> barViewRef = new WeakReference<>(null);

    private static volatile boolean backendExplicitlySetForTesting;
    private static volatile OfflineSpeechBackend speechBackend;
    private static volatile RamblerDirectAsrEngine.AudioRecorderFactory recorderFactoryOverride;
    private static volatile ActiveSession currentSession;

    private static final class ActiveSession {
        final Context appCtx;
        final InputMethodService service;
        final EditorInfo startInfo;
        final HexOfflineSettings.Snapshot hexCfg;
        final long startUptimeMs = SystemClock.uptimeMillis();
        final AtomicBoolean stopRequested = new AtomicBoolean(false);
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        short[] pcmBuffer = new short[SAMPLE_RATE_HZ * 10];
        int sampleCount = 0;

        ActiveSession(Context appCtx, InputMethodService service, EditorInfo startInfo,
                HexOfflineSettings.Snapshot hexCfg) {
            this.appCtx = appCtx;
            this.service = service;
            this.startInfo = startInfo;
            this.hexCfg = hexCfg;
        }

        synchronized void appendSamples(short[] chunk, int read) {
            if (read <= 0) return;
            if (sampleCount + read > pcmBuffer.length) {
                int newCap = Math.max(sampleCount + read, pcmBuffer.length * 2);
                short[] next = new short[newCap];
                System.arraycopy(pcmBuffer, 0, next, 0, sampleCount);
                pcmBuffer = next;
            }
            System.arraycopy(chunk, 0, pcmBuffer, sampleCount, read);
            sampleCount += read;
        }

        synchronized short[] snapshotSamples() {
            short[] copy = new short[sampleCount];
            System.arraycopy(pcmBuffer, 0, copy, 0, sampleCount);
            return copy;
        }
    }

    private RamblerOfflineVoiceController() {}

    public static void setSpeechBackend(OfflineSpeechBackend backend) {
        backendExplicitlySetForTesting = true;
        speechBackend = backend;
    }

    static void resetBackendToDefault() {
        backendExplicitlySetForTesting = false;
        speechBackend = null;
    }

    public static OfflineSpeechBackend getSpeechBackend() {
        if (!backendExplicitlySetForTesting && speechBackend == null) {
            return RamblerOfflineVoiceBackendClient.getInstance();
        }
        return speechBackend;
    }

    static void setRecorderFactoryForTesting(RamblerDirectAsrEngine.AudioRecorderFactory factory) {
        recorderFactoryOverride = factory;
    }

    public static boolean isSessionActive() {
        ActiveSession s = currentSession;
        return s != null && !s.cancelled.get();
    }

    public static void onInputViewStarted(InputMethodService service) {
        if (service != null) {
            serviceRef = new WeakReference<>(service);
        }
    }

    public static void onInputViewFinished() {
        cancelActive();
        HexInlineMenuView.dismiss();
        detachBar();
        serviceRef = new WeakReference<>(null);
    }

    public static boolean toggleOrStartFromMic(Context ctx) {
        InputMethodService live = RamblerVoiceOrbRuntime.getActiveInputMethodService();
        if (live == null) live = serviceRef.get();
        if (live == null && ctx instanceof InputMethodService ims) live = ims;
        return toggleOrStart(ctx, live);
    }

    public static boolean toggleOrStart(Context ctx, InputMethodService service) {
        ActiveSession existing = currentSession;
        if (existing != null && !existing.cancelled.get()) {
            finishActive();
            return true;
        }
        return startSession(ctx, service);
    }

    public static boolean startSession(Context ctx, InputMethodService service) {
        if (service == null) return false;
        Context baseCtx = ctx != null ? ctx : service;
        Context appCtx = baseCtx.getApplicationContext() != null ? baseCtx.getApplicationContext() : baseCtx;
        EditorInfo editorInfo = service.getCurrentInputEditorInfo();
        if (RamblerTextPipeline.isSensitiveOrIncognitoField(editorInfo)) {
            return false;
        }

        HexOfflineSettings.Snapshot hexCfg = HexOfflineSettings.snapshot(appCtx);
        ActiveSession session = new ActiveSession(appCtx, service, editorInfo, hexCfg);
        currentSession = session;

        MAIN.post(() -> attachBarAndStartUi(session));

        OfflineSpeechBackend backend = getSpeechBackend();
        if (backend == null || !backend.isReady(appCtx, hexCfg.engine, hexCfg.language)) {
            String msg = backend != null
                    ? backend.getMissingModelMessage(appCtx, hexCfg.engine, hexCfg.language)
                    : "Offline ASR model not installed yet. Tap Download Models to set up Shobdo/Whisper.";
            MAIN.post(() -> {
                HexOfflineVoiceBarView bar = barViewRef.get();
                if (bar != null) bar.setMissingModelBanner(msg);
            });
            return true;
        }

        if (hexCfg.soundsEnabled) {
            RamblerDictationSounds.playCue(appCtx, RamblerDictationSounds.Cue.START);
        }

        WORKER.execute(() -> runCaptureAndAsr(session, backend));
        return true;
    }

    public static void finishActive() {
        ActiveSession s = currentSession;
        if (s == null) return;
        s.stopRequested.set(true);
    }

    public static void cancelActive() {
        ActiveSession s = currentSession;
        if (s != null) {
            s.cancelled.set(true);
            s.stopRequested.set(true);
            if (currentSession == s) currentSession = null;
        }
        MAIN.post(() -> {
            clearComposingSafely(s == null ? null : s.service);
            detachBar();
        });
    }

    private static void runCaptureAndAsr(ActiveSession session, OfflineSpeechBackend backend) {
        RamblerDirectAsrEngine.AudioRecorderFactory factory = recorderFactoryOverride != null
                ? recorderFactoryOverride : RamblerDirectAsrEngine.defaultRecorderFactory();
        RamblerDirectAsrEngine.AudioRecorder recorder = null;
        long lastSpeechUptimeMs = SystemClock.uptimeMillis();
        long lastPartialAtMs = 0L;
        boolean sawSpeech = false;

        try {
            recorder = factory.create();
            if (recorder == null || !recorder.start(SAMPLE_RATE_HZ)) {
                finishOnError(session, "Unable to open microphone for offline dictation.");
                return;
            }
            short[] chunk = new short[READ_CHUNK_SAMPLES];
            int maxSamples = SAMPLE_RATE_HZ * MAX_CAPTURE_SECONDS;

            while (!session.stopRequested.get() && !session.cancelled.get()
                    && session.sampleCount < maxSamples) {
                int read = recorder.read(chunk, 0, Math.min(chunk.length, maxSamples - session.sampleCount));
                if (read < 0) break;
                if (read == 0) continue;

                session.appendSamples(chunk, read);
                float rms = RamblerDirectAsrEngine.computeRmsLevel(chunk, read);
                long nowMs = SystemClock.uptimeMillis();

                if (rms >= SPEECH_VAD_THRESHOLD) {
                    sawSpeech = true;
                    lastSpeechUptimeMs = nowMs;
                }
                MAIN.post(() -> {
                    HexOfflineVoiceBarView bar = barViewRef.get();
                    if (bar != null) bar.setAudioLevel(rms);
                    RamblerVoiceOrbRuntime.setExternalSpeechLevel(Math.round(rms * 100f));
                });

                // Humming VAD pause streaming partial preview
                if (session.hexCfg.vadStreaming && sawSpeech
                        && (nowMs - lastSpeechUptimeMs) >= session.hexCfg.vadPauseMs
                        && (nowMs - lastPartialAtMs) >= Math.max(350L, session.hexCfg.vadPauseMs)) {
                    lastPartialAtMs = nowMs;
                    try {
                        short[] snap = session.snapshotSamples();
                        String partial = backend.transcribePartial(
                                session.appCtx, snap, snap.length,
                                session.hexCfg.engine, session.hexCfg.language);
                        if (partial != null && !partial.trim().isEmpty() && !session.cancelled.get()) {
                            String trimmed = partial.trim();
                            MAIN.post(() -> applyStreamingPartialOnMain(session, trimmed));
                        }
                    } catch (Throwable ignored) {}
                }

                // Auto-stop after sustained silence once user finished speaking
                if (sawSpeech && session.hexCfg.silenceAutoStopMs > 0
                        && (nowMs - lastSpeechUptimeMs) >= session.hexCfg.silenceAutoStopMs) {
                    break;
                }
            }
        } catch (Throwable err) {
            finishOnError(session, "Microphone capture failed.");
            return;
        } finally {
            if (recorder != null) {
                try { recorder.stopAndRelease(); } catch (Throwable ignored) {}
            }
        }

        if (session.cancelled.get()) return;
        MAIN.post(() -> {
            HexOfflineVoiceBarView bar = barViewRef.get();
            if (bar != null) bar.setStage(HexDotScopeSimulation.Stage.PROCESSING);
        });

        long captureMs = Math.max(1L, SystemClock.uptimeMillis() - session.startUptimeMs);
        short[] audio = session.snapshotSamples();
        if (audio.length == 0) {
            finishCleanNoText(session);
            return;
        }

        long asrStartMs = SystemClock.uptimeMillis();
        String rawTranscript;
        try {
            rawTranscript = backend.transcribeFinal(
                    session.appCtx, audio, audio.length,
                    session.hexCfg.engine, session.hexCfg.language);
        } catch (Throwable err) {
            finishOnError(session, "Offline transcription failed.");
            return;
        }
        long asrMs = Math.max(1L, SystemClock.uptimeMillis() - asrStartMs);

        if (session.cancelled.get() || rawTranscript == null || rawTranscript.trim().isEmpty()) {
            finishCleanNoText(session);
            return;
        }

        long postStartNs = System.nanoTime();
        HexVocabularyStore.VocabSnapshot vocab = HexVocabularyStore.snapshot(session.appCtx);
        List<HexLearnedFixesStore.FixRule> fixes = HexLearnedFixesStore.readActivePromoted(session.appCtx);
        boolean useBnNumerals = com.akshaykadam.pixelboard.extension.rambler.GboardRamblerScriptFixSettings
                .isBanglaDigitsEnabled(session.appCtx);

        HexSpokenText.FormattedOutput formatted = HexSpokenText.format(
                rawTranscript, session.hexCfg, vocab, fixes, useBnNumerals);

        String finalText = formatted.text;
        if (!formatted.clearedAll && !finalText.isEmpty()) {
            finalText = RamblerVoiceTranslateRuntime.translateForOfflineCommit(
                    session.appCtx, session.startInfo, finalText, session.hexCfg);
        }
        long postMs = Math.max(0L, (System.nanoTime() - postStartNs) / 1_000_000L);
        double audioSec = Math.max(0.1, audio.length / (double) SAMPLE_RATE_HZ);
        double rtf = (asrMs / 1000.0) / audioSec;

        HexOfflineSettings.recordLastSessionMetrics(
                session.appCtx, captureMs, asrMs, postMs, rtf,
                HexOfflineSettings.displayEngineName(session.hexCfg.engine), finalText);

        final String committed = finalText;
        final boolean clearedAll = formatted.clearedAll;
        final int delWords = formatted.deletePrecedingWords;

        MAIN.post(() -> commitFinalOnMain(session, committed, clearedAll, delWords));
    }

    private static void applyStreamingPartialOnMain(ActiveSession session, String partial) {
        if (session.cancelled.get()) return;
        HexOfflineVoiceBarView bar = barViewRef.get();
        if (bar != null) bar.setPartialText(partial);

        EditorInfo liveInfo = session.service.getCurrentInputEditorInfo();
        if (!RamblerByokCleanupEngine.isSameEditorField(session.startInfo, liveInfo)
                || RamblerTextPipeline.isSensitiveOrIncognitoField(liveInfo)) {
            return;
        }
        InputConnection ic = session.service.getCurrentInputConnection();
        if (ic != null) {
            ic.setComposingText(partial, 1);
        }
    }

    private static void commitFinalOnMain(
            ActiveSession session, String committed, boolean clearedAll, int delWords) {
        try {
            if (session.cancelled.get()) return;
            EditorInfo liveInfo = session.service.getCurrentInputEditorInfo();
            if (RamblerByokCleanupEngine.isSameEditorField(session.startInfo, liveInfo)
                    && !RamblerTextPipeline.isSensitiveOrIncognitoField(liveInfo)) {
                InputConnection ic = session.service.getCurrentInputConnection();
                if (ic != null) {
                    ic.beginBatchEdit();
                    try {
                        if (clearedAll || committed == null || committed.isEmpty()) {
                            ic.setComposingText("", 1);
                            ic.finishComposingText();
                            if (delWords > 0) {
                                deletePrecedingWords(ic, delWords);
                            }
                        } else if (delWords > 0) {
                            ic.setComposingText("", 1);
                            ic.finishComposingText();
                            deletePrecedingWords(ic, delWords);
                            ic.commitText(committed + " ", 1);
                        } else {
                            // Android commitText atomically replaces the active composing span without duplication
                            ic.commitText(committed + " ", 1);
                        }
                    } finally {
                        ic.endBatchEdit();
                    }
                    if (!clearedAll && committed != null && !committed.isEmpty()) {
                        if (session.hexCfg.soundsEnabled) {
                            RamblerDictationSounds.playCue(session.appCtx, RamblerDictationSounds.Cue.DONE);
                        }
                        RamblerVoiceTranslateRuntime.PendingTranslationUndo undo =
                                RamblerVoiceTranslateRuntime.peekPendingUndo();
                        if (undo != null) {
                            RamblerAtMentionStripRuntime.onTranslationCommitted(session.service, undo);
                        }
                        HexOfflineVoiceBarView bar = barViewRef.get();
                        if (bar != null) bar.refreshTranslateBadge();
                    }
                }
            }
        } finally {
            if (currentSession == session) currentSession = null;
            detachBar();
        }
    }

    private static void deletePrecedingWords(InputConnection ic, int words) {
        CharSequence before = ic.getTextBeforeCursor(256, 0);
        if (before == null || before.length() == 0) return;
        String s = before.toString();
        int idx = s.length();
        for (int w = 0; w < words && idx > 0; w++) {
            while (idx > 0 && Character.isWhitespace(s.charAt(idx - 1))) idx--;
            while (idx > 0 && !Character.isWhitespace(s.charAt(idx - 1))) idx--;
        }
        int deleteCount = s.length() - idx;
        if (deleteCount > 0) {
            ic.deleteSurroundingText(deleteCount, 0);
        }
    }

    private static void finishCleanNoText(ActiveSession session) {
        MAIN.post(() -> {
            clearComposingSafely(session.service);
            if (currentSession == session) currentSession = null;
            detachBar();
        });
    }

    private static void finishOnError(ActiveSession session, String message) {
        MAIN.post(() -> {
            HexOfflineVoiceBarView bar = barViewRef.get();
            if (bar != null) bar.setMissingModelBanner(message);
            if (currentSession == session) currentSession = null;
        });
    }

    private static void clearComposingSafely(InputMethodService service) {
        if (service == null) return;
        try {
            InputConnection ic = service.getCurrentInputConnection();
            if (ic != null) ic.finishComposingText();
        } catch (Throwable ignored) {}
    }

    private static void attachBarAndStartUi(ActiveSession session) {
        try {
            Dialog d = session.service.getWindow();
            Window w = d == null ? null : d.getWindow();
            View decor = w == null ? null : w.getDecorView();
            if (!(decor instanceof FrameLayout decorView)) return;

            detachBar();
            RamblerKeyboardThemeSampler.KeyboardPalette pal =
                    RamblerKeyboardThemeSampler.sampleFromInputView(session.service, decorView, null, false);

            HexOfflineVoiceBarView bar = new HexOfflineVoiceBarView(session.service);
            bar.applyPalette(pal);
            bar.refreshFromSettings();
            bar.setPartialText(null);
            bar.setListener(new HexOfflineVoiceBarView.Listener() {
                @Override public void onCancelClicked() { cancelActive(); }
                @Override public void onFinishClicked() { finishActive(); }
                @Override public void onMenuClicked() {
                    HexInlineMenuView.show(session.service, bar::refreshFromSettings);
                }
                @Override public void onTranslateChipClicked() {
                    RamblerVoiceTranslateSheet.show(session.service);
                }
                @Override public void onDownloadModelClicked() {
                    cancelActive();
                    Intent intent = new Intent(session.appCtx, RamblerEnhancementsActivity.class)
                            .putExtra(RamblerEnhancementsActivity.EXTRA_SECTION,
                                    RamblerEnhancementsActivity.SECTION_OFFLINE_VOICE)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    try { session.appCtx.startActivity(intent); } catch (Throwable ignored) {}
                }
                @Override public void onToggleVoiceOnlyClicked() {
                    boolean next = !HexOfflineSettings.snapshot(session.appCtx).voiceOnlyBar;
                    HexOfflineSettings.writeBoolean(
                            session.appCtx, HexOfflineSettings.PREF_KEY_VOICE_ONLY_BAR, next);
                    bar.setVoiceOnlyMode(next);
                }
            });

            FrameLayout host = new FrameLayout(session.service);
            host.setTag(BAR_OVERLAY_TAG);
            int m = Math.round(8 * session.service.getResources().getDisplayMetrics().density);
            FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
            barLp.setMargins(m, m, m, m);
            host.addView(bar, barLp);

            decorView.addView(host, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            barHostRef = new WeakReference<>(host);
            barViewRef = new WeakReference<>(bar);
            bar.startAnimating();
        } catch (Throwable ignored) {}
    }

    private static void detachBar() {
        HexOfflineVoiceBarView bar = barViewRef.get();
        if (bar != null) bar.stopAnimating();
        FrameLayout host = barHostRef.get();
        barViewRef = new WeakReference<>(null);
        barHostRef = new WeakReference<>(null);
        if (host != null && host.getParent() instanceof ViewGroup parent) {
            parent.removeView(host);
        }
    }
}

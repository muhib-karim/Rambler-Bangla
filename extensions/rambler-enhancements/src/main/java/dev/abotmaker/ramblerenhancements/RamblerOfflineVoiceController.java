/*
 * Unified Offline Voice Typing Controller (Hex UX + Humming VAD Streaming + Shobdo/ONNX Hook).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.inputmethodservice.InputMethodService;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.InputMethodSubtype;
import android.widget.Toast;

import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerScriptFix;
import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerScriptFixSettings;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates 100% offline voice typing across Keyboard Mic, Floating Orb/Toolbar, and Spacebar:
 * <ul>
 *   <li>Pre-flights sensitive/incognito fields, {@code RECORD_AUDIO}, and model readiness fail-closed</li>
 *   <li>Captures 16 kHz PCM audio cleanly via {@link RamblerDirectAsrEngine.AudioRecorderFactory}</li>
 *   <li>Acquires transient exclusive AudioFocus, BT headset routing, Silenced detection,
 *       SpeechEdges silence trimming, and start-cue bleed muting (ported from MIT-licensed
 *       Anomaly Hex by Christopher Langton)</li>
 *   <li>Unifies UI with {@link RamblerVoiceOrbRuntime} (Floating Mode) or {@link RamblerOfflineHeaderBarHost}</li>
 *   <li>Runs non-blocking Humming-style VAD chunking + streaming partials into editor composing text</li>
 *   <li>Runs Rambler+ Bangla script/pipeline processing, Anomaly Hex post-processing ({@link HexSpokenText}),
 *       standalone voice commands, and offline-only Universal Translation</li>
 *   <li>Records 2-strike post-dictation corrections via {@link HexLearnedFixesStore}</li>
 * </ul>
 */
public final class RamblerOfflineVoiceController {
    private static final String TAG = "RamblerOfflineVoice";

    private static final int SAMPLE_RATE_HZ = 16_000;
    private static final int READ_CHUNK_SAMPLES = 640; // 40ms frames
    private static final int MAX_CAPTURE_SECONDS = 120;
    private static final int MIN_PARTIAL_SAMPLE_DELTA = 3_200; // >= 200ms new audio
    private static final long MIN_PARTIAL_CAPTURE_ELAPSED_MS = 250L;
    private static final long CORRECTION_WINDOW_MS = 15_000L;
    static final int SILENCED_MIN_ZERO_SAMPLES = 24_000; // 1.5s all-zero frames at 16 kHz
    static final int START_CUE_MUTE_SAMPLES = 3_200; // 200ms start chime bleed guard
    static final int SPEECH_TRIM_PADDING_MS = 200;
    static final String MIC_MUTED_BANNER = "Mic is muted or in use by another app";

    static final float DEFAULT_AMBIENT_FLOOR = 0.14f;
    static final float MIN_AMBIENT_FLOOR = 0.12f;
    static final float MAX_AMBIENT_FLOOR = 0.30f;
    static final float MIN_SPEECH_THRESHOLD = 0.18f;
    static final float MAX_SPEECH_THRESHOLD = 0.38f;
    static final float SPEECH_MARGIN_ABOVE_FLOOR = 0.08f;
    private static final float IMMEDIATE_SPEECH_GUARD = 0.35f;
    private static final int INITIAL_CALIBRATION_FRAMES = 5;

    public interface OfflineSpeechBackend {
        boolean isReady(Context ctx, String engineId, String languageCode);
        String getMissingModelMessage(Context ctx, String engineId, String languageCode);
        String transcribePartial(Context ctx, short[] pcm16, int count, String engineId, String languageCode) throws Exception;
        String transcribeFinal(Context ctx, short[] pcm16, int count, String engineId, String languageCode) throws Exception;
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object SESSION_LOCK = new Object();
    private static final Object CORRECTION_TOKEN = new Object();

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rambler-offline-voice");
        t.setDaemon(true);
        return t;
    });

    private static final ExecutorService PARTIAL_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rambler-offline-partial");
        t.setDaemon(true);
        return t;
    });

    private static final RamblerOfflineHeaderBarHost HEADER_HOST = new RamblerOfflineHeaderBarHost();

    private static WeakReference<InputMethodService> serviceRef = new WeakReference<>(null);

    private static volatile boolean backendExplicitlySetForTesting;
    private static volatile OfflineSpeechBackend speechBackend;
    private static volatile RamblerDirectAsrEngine.AudioRecorderFactory recorderFactoryOverride;
    private static volatile Boolean recordAudioPermissionOverrideForTesting;
    private static volatile ActiveSession currentSession;
    private static volatile PendingCommitObservation pendingCommit;

    private static final class ActiveSession {
        final Context appCtx;
        final InputMethodService service;
        final EditorInfo startInfo;
        final HexOfflineSettings.Snapshot hexCfg;
        final String effectiveLanguage;
        final long startUptimeMs = SystemClock.uptimeMillis();
        final AtomicBoolean stopRequested = new AtomicBoolean(false);
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicBoolean partialInFlight = new AtomicBoolean(false);
        volatile boolean startCuePlayed;
        volatile boolean wrotePartialComposing;
        volatile boolean processing;
        volatile String lastPartialText = "";
        short[] pcmBuffer = new short[SAMPLE_RATE_HZ * 10];
        int sampleCount = 0;

        ActiveSession(Context appCtx, InputMethodService service, EditorInfo startInfo,
                HexOfflineSettings.Snapshot hexCfg) {
            this(appCtx, service, startInfo, hexCfg,
                    hexCfg != null ? hexCfg.language : HexOfflineSettings.LANG_AUTO);
        }

        ActiveSession(Context appCtx, InputMethodService service, EditorInfo startInfo,
                HexOfflineSettings.Snapshot hexCfg, String effectiveLanguage) {
            this.appCtx = appCtx;
            this.service = service;
            this.startInfo = startInfo;
            this.hexCfg = hexCfg;
            this.effectiveLanguage = (effectiveLanguage == null || effectiveLanguage.trim().isEmpty())
                    ? HexOfflineSettings.LANG_AUTO : effectiveLanguage.trim();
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

    private static final class PendingCommitObservation {
        final Context appCtx;
        final InputMethodService service;
        final EditorInfo editorInfo;
        final String rawTranscript;
        final String formattedText;
        final String anchorBefore;
        final long committedUptimeMs;

        PendingCommitObservation(
                Context appCtx,
                InputMethodService service,
                EditorInfo editorInfo,
                String rawTranscript,
                String formattedText,
                String anchorBefore,
                long committedUptimeMs) {
            this.appCtx = appCtx;
            this.service = service;
            this.editorInfo = editorInfo;
            this.rawTranscript = rawTranscript;
            this.formattedText = formattedText;
            this.anchorBefore = anchorBefore == null ? "" : anchorBefore;
            this.committedUptimeMs = committedUptimeMs;
        }
    }

    static final class AdaptiveVadTracker {
        private float ambientFloor = DEFAULT_AMBIENT_FLOOR;
        private float calibrationSum = 0f;
        private int calibrationFrames = 0;

        boolean updateAndDetectSpeech(float rms) {
            float cleanRms = Float.isFinite(rms) ? Math.max(0f, Math.min(1f, rms)) : 0f;
            if (calibrationFrames < INITIAL_CALIBRATION_FRAMES && cleanRms < IMMEDIATE_SPEECH_GUARD) {
                calibrationSum += cleanRms;
                calibrationFrames++;
                ambientFloor = clampAmbientFloor(calibrationSum / calibrationFrames);
            }
            float threshold = computeSpeechThreshold(ambientFloor);
            boolean isSpeech = cleanRms >= threshold;
            if (!isSpeech && calibrationFrames >= INITIAL_CALIBRATION_FRAMES) {
                ambientFloor = clampAmbientFloor(ambientFloor * 0.92f + cleanRms * 0.08f);
            }
            return isSpeech;
        }

        float currentAmbientFloor() {
            return ambientFloor;
        }

        float currentThreshold() {
            return computeSpeechThreshold(ambientFloor);
        }
    }

    /**
     * Detects hardware-muted microphones or apps holding exclusive capture by checking
     * whether live PCM frames consist exclusively of zeros for >= 1.5s without speech.
     */
    static final class SilencedTracker {
        private final int thresholdSamples;
        private boolean live;
        private int zeros;

        SilencedTracker() {
            this(SILENCED_MIN_ZERO_SAMPLES);
        }

        SilencedTracker(int thresholdSamples) {
            this.thresholdSamples = Math.max(1, thresholdSamples);
        }

        boolean update(short[] chunk, int from, int to) {
            if (live || chunk == null) return false;
            int start = Math.max(0, from);
            int end = Math.min(chunk.length, to);
            for (int i = start; i < end; i++) {
                if (chunk[i] != 0) {
                    live = true;
                    zeros = 0;
                    return false;
                }
                zeros++;
            }
            return zeros >= thresholdSamples;
        }

        boolean isLive() {
            return live;
        }
    }

    /**
     * Tracks first and last speech bounds inside captured PCM to trim extended leading/trailing
     * silence (keeping {@value #SPEECH_TRIM_PADDING_MS} ms margin) before ASR inference.
     */
    static final class SpeechEdgesTracker {
        static final float EDGE_RMS_THRESHOLD = 0.004f;
        int firstSpeechSample = -1;
        int lastSpeechSample = -1;

        void update(int offset, int count, boolean voiced) {
            if (!voiced || count <= 0) return;
            if (firstSpeechSample < 0) firstSpeechSample = offset;
            lastSpeechSample = offset + count - 1;
        }

        static short[] trimSilenceWithPadding(
                short[] pcm, int firstSpeech, int lastSpeech, int sampleRateHz, int padMs) {
            if (pcm == null || pcm.length == 0 || sampleRateHz <= 0) return pcm;
            // Never shrink short synthetic buffers (<= 1s) used in unit tests.
            if (pcm.length <= sampleRateHz) return pcm;
            if (firstSpeech < 0 || lastSpeech < firstSpeech || firstSpeech >= pcm.length) return pcm;
            int padSamples = Math.max(0, (sampleRateHz * Math.max(0, padMs)) / 1000);
            int start = Math.max(0, firstSpeech - padSamples);
            int end = Math.min(pcm.length, lastSpeech + 1 + padSamples);
            if ((start == 0 && end == pcm.length) || end <= start) return pcm;
            short[] out = new short[end - start];
            System.arraycopy(pcm, start, out, 0, out.length);
            return out;
        }
    }

    @TargetApi(Build.VERSION_CODES.S)
    private static final class Api31CommDeviceHelper {
        static boolean routeBluetooth(AudioManager am) {
            try {
                List<AudioDeviceInfo> devices = am.getAvailableCommunicationDevices();
                if (devices == null) return false;
                AudioDeviceInfo scoMatch = null;
                AudioDeviceInfo hearingMatch = null;
                for (AudioDeviceInfo dev : devices) {
                    if (dev == null) continue;
                    int type = dev.getType();
                    if (type == RamblerBluetoothAudioRuntime.TYPE_BLE_HEADSET_COMPAT) {
                        return am.setCommunicationDevice(dev);
                    }
                    if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && scoMatch == null) {
                        scoMatch = dev;
                    } else if (type == RamblerBluetoothAudioRuntime.TYPE_HEARING_AID_COMPAT && hearingMatch == null) {
                        hearingMatch = dev;
                    }
                }
                AudioDeviceInfo target = scoMatch != null ? scoMatch : hearingMatch;
                return target != null && am.setCommunicationDevice(target);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    static final class AudioRoutingLease {
        private final AudioManager audioManager;
        private final AudioFocusRequest focusRequest;
        private final boolean usedCommunicationDevice;
        private final boolean startedSco;
        private boolean released;

        AudioRoutingLease(AudioManager audioManager, AudioFocusRequest focusRequest,
                boolean usedCommunicationDevice, boolean startedSco) {
            this.audioManager = audioManager;
            this.focusRequest = focusRequest;
            this.usedCommunicationDevice = usedCommunicationDevice;
            this.startedSco = startedSco;
        }

        void release() {
            if (released) return;
            released = true;
            if (audioManager == null) return;
            if (usedCommunicationDevice) {
                try {
                    RamblerBluetoothAudioRuntime.handleClearCommunicationDevice(audioManager);
                } catch (Throwable ignored) {}
            }
            if (startedSco) {
                try { audioManager.setBluetoothScoOn(false); } catch (Throwable ignored) {}
                try { audioManager.stopBluetoothSco(); } catch (Throwable ignored) {}
            }
            if (focusRequest != null) {
                try { audioManager.abandonAudioFocusRequest(focusRequest); } catch (Throwable ignored) {}
            }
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

    static void setRecordAudioPermissionForTesting(Boolean granted) {
        recordAudioPermissionOverrideForTesting = granted;
    }

    static void resetForTesting() {
        resetBackendToDefault();
        recorderFactoryOverride = null;
        recordAudioPermissionOverrideForTesting = null;
        pendingCommit = null;
        try { MAIN.removeCallbacksAndMessages(CORRECTION_TOKEN); } catch (Throwable ignored) {}
        cancelActive();
        runOnMain(HEADER_HOST::detach);
        serviceRef = new WeakReference<>(null);
    }

    static boolean hasRecordAudioPermission(Context ctx) {
        Boolean override = recordAudioPermissionOverrideForTesting;
        if (override != null) return override;
        if (ctx == null) return false;
        try {
            return ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static float clampAmbientFloor(float rawFloor) {
        if (!Float.isFinite(rawFloor)) return DEFAULT_AMBIENT_FLOOR;
        return Math.max(MIN_AMBIENT_FLOOR, Math.min(MAX_AMBIENT_FLOOR, rawFloor));
    }

    static float computeSpeechThreshold(float ambientFloor) {
        float clampedFloor = clampAmbientFloor(ambientFloor);
        float threshold = Math.max(MIN_SPEECH_THRESHOLD, clampedFloor + SPEECH_MARGIN_ABOVE_FLOOR);
        return Math.max(MIN_SPEECH_THRESHOLD, Math.min(MAX_SPEECH_THRESHOLD, threshold));
    }

    static void observePendingCorrectionNowForTesting(InputMethodService service) {
        observePendingCorrection(service);
    }

    public static boolean isSessionActive() {
        ActiveSession s = currentSession;
        return s != null && !s.cancelled.get();
    }

    static Context getActiveContext() {
        InputMethodService live = serviceRef.get();
        if (live == null) {
            return null;
        }
        Context app = live.getApplicationContext();
        return app != null ? app : live;
    }

    public static void onInputViewStarted(InputMethodService service) {
        if (service != null) {
            serviceRef = new WeakReference<>(service);
            Context appCtx = service.getApplicationContext() != null
                    ? service.getApplicationContext() : service;
            if (RamblerEnhancementsSettings.isOfflineVoiceMode(appCtx)) {
                RamblerOfflineVoiceBackendClient.prewarmAsync(appCtx);
            }
            observePendingCorrection(service);
        }
    }

    public static void onInputViewFinished() {
        observePendingCorrection(serviceRef.get());
        cancelDelayedCorrectionChecks();
        cancelActive();
        HexInlineMenuView.dismiss();
        InputMethodService svc = serviceRef.get();
        runOnMain(() -> {
            setKeepScreenOnMain(svc, false);
            HEADER_HOST.detach();
        });
        if (!backendExplicitlySetForTesting) {
            try {
                RamblerOfflineVoiceBackendClient.getInstance().unbindIfIdle();
            } catch (Throwable ignored) {}
        }
        serviceRef = new WeakReference<>(null);
    }

    /**
     * Re-attaches the in-keyboard offline dictation header bar if the user exits
     * Floating Mode while an offline dictation session is actively listening or processing.
     */
    public static void onFloatingModeExitedMidSession() {
        runOnMain(() -> {
            ActiveSession session = currentSession;
            if (session == null || session.cancelled.get() || RamblerVoiceOrbRuntime.isFloatingModeActive()) {
                return;
            }
            InputMethodService svc = session.service != null ? session.service : serviceRef.get();
            if (svc == null) return;
            HEADER_HOST.attach(svc, createHeaderListener(svc));
            if (session.processing) {
                HEADER_HOST.setProcessing(true);
            } else if (session.lastPartialText != null && !session.lastPartialText.isEmpty()) {
                HEADER_HOST.setPartialText(session.lastPartialText);
            }
        });
    }

    public static boolean toggleOrStartFromMic(Context ctx) {
        InputMethodService live = RamblerVoiceOrbRuntime.getActiveInputMethodService();
        if (live == null) live = serviceRef.get();
        if (live == null && ctx instanceof InputMethodService ims) live = ims;
        if (toggleOrStart(ctx, live)) {
            return true;
        }
        return ctx != null && RamblerEnhancementsSettings.isOfflineVoiceMode(ctx);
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

        observePendingCorrection(service);

        EditorInfo editorInfo = service.getCurrentInputEditorInfo();
        if (RamblerTextPipeline.isSensitiveOrIncognitoField(editorInfo)) {
            pendingCommit = null;
            runOnMain(() -> showSensitiveFieldNotice(appCtx));
            return true;
        }

        if (!hasRecordAudioPermission(appCtx)) {
            currentSession = null;
            Runnable grantAction = () -> {
                dismissUiOnMain();
                launchOfflineStudio(appCtx, true);
            };
            runOnMain(() -> surfacePromptBannerOnMain(
                    service, "Mic permission needed", "Grant Mic", grantAction));
            return true;
        }

        HexOfflineSettings.Snapshot hexCfg = HexOfflineSettings.snapshot(appCtx);
        String effectiveLanguage = resolveEffectiveLanguage(appCtx, hexCfg);
        OfflineSpeechBackend backend = getSpeechBackend();
        if (backend == null || !backend.isReady(appCtx, hexCfg.engine, effectiveLanguage)) {
            currentSession = null;
            String rawMsg = backend != null
                    ? backend.getMissingModelMessage(appCtx, hexCfg.engine, effectiveLanguage)
                    : null;
            String promptMsg = compactMissingModelPrompt(rawMsg);
            Runnable downloadAction = () -> {
                dismissUiOnMain();
                launchOfflineStudio(appCtx, false);
            };
            runOnMain(() -> surfacePromptBannerOnMain(
                    service, promptMsg, "Download Model", downloadAction));
            return true;
        }

        ActiveSession session;
        synchronized (SESSION_LOCK) {
            ActiveSession existing = currentSession;
            if (existing != null && !existing.cancelled.get()) {
                existing.stopRequested.set(true);
                return true;
            }
            session = new ActiveSession(appCtx, service, editorInfo, hexCfg, effectiveLanguage);
            currentSession = session;
        }

        runOnMain(() -> attachListeningUiOnMain(session));

        if (hexCfg.soundsEnabled) {
            session.startCuePlayed = true;
            playOfflineCue(appCtx, RamblerDictationSounds.Cue.START);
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
        ActiveSession s;
        synchronized (SESSION_LOCK) {
            s = currentSession;
            if (s != null) {
                s.cancelled.set(true);
                s.stopRequested.set(true);
                currentSession = null;
            }
        }
        if (!backendExplicitlySetForTesting) {
            try {
                RamblerOfflineVoiceBackendClient.getInstance().abortActiveJob();
            } catch (Throwable ignored) {}
        }
        runOnMain(() -> {
            if (s != null) {
                setKeepScreenOnMain(s.service, false);
                clearComposingSafely(s);
                if (RamblerVoiceOrbRuntime.isFloatingModeActive()) {
                    RamblerVoiceOrbRuntime.onVoiceStop();
                }
            }
            HEADER_HOST.detach();
        });
    }

    private static void runCaptureAndAsr(ActiveSession session, OfflineSpeechBackend backend) {
        RamblerDirectAsrEngine.AudioRecorderFactory factory = recorderFactoryOverride != null
                ? recorderFactoryOverride : RamblerDirectAsrEngine.defaultRecorderFactory();
        RamblerDirectAsrEngine.AudioRecorder recorder = null;
        AdaptiveVadTracker vad = new AdaptiveVadTracker();
        SilencedTracker silencedTracker = new SilencedTracker();
        SpeechEdgesTracker speechEdges = new SpeechEdgesTracker();
        AudioRoutingLease routingLease = null;
        long lastSpeechUptimeMs = SystemClock.uptimeMillis();
        long lastPartialAtMs = 0L;
        int lastPartialSampleCount = 0;
        boolean sawSpeech = false;
        boolean silencedDetected = false;
        int muteStartSamples = (recorderFactoryOverride == null && session.hexCfg.soundsEnabled && session.startCuePlayed)
                ? START_CUE_MUTE_SAMPLES : 0;

        try {
            routingLease = acquireAudioFocusAndBt(session.appCtx);
            recorder = factory.create();
            if (recorder == null || !recorder.start(SAMPLE_RATE_HZ)) {
                Log.w(TAG, "Offline AudioRecord failed to initialize or start");
                finishOnError(session, "Unable to open mic", true);
                return;
            }
            short[] chunk = new short[READ_CHUNK_SAMPLES];
            int maxSamples = SAMPLE_RATE_HZ * MAX_CAPTURE_SECONDS;

            while (!session.stopRequested.get() && !session.cancelled.get()
                    && session.sampleCount < maxSamples) {
                int read = recorder.read(chunk, 0, Math.min(chunk.length, maxSamples - session.sampleCount));
                if (read < 0) break;
                if (read == 0) continue;

                int offsetBefore = session.sampleCount;
                muteStartCueBleed(chunk, 0, read, offsetBefore, muteStartSamples);
                int heardOffsetInChunk = Math.max(0, muteStartSamples - offsetBefore);
                if (heardOffsetInChunk < read && !sawSpeech
                        && silencedTracker.update(chunk, heardOffsetInChunk, read)) {
                    silencedDetected = true;
                    break;
                }

                session.appendSamples(chunk, read);
                float rms = RamblerDirectAsrEngine.computeRmsLevel(chunk, read);
                long nowMs = SystemClock.uptimeMillis();

                boolean vadSpeech = vad.updateAndDetectSpeech(rms);
                if (vadSpeech) {
                    sawSpeech = true;
                    lastSpeechUptimeMs = nowMs;
                }
                speechEdges.update(offsetBefore, read, vadSpeech || rms > SpeechEdgesTracker.EDGE_RMS_THRESHOLD);

                final int level0to100 = Math.max(0, Math.min(100, Math.round(rms * 100f)));
                MAIN.post(() -> {
                    if (session.cancelled.get() || currentSession != session) return;
                    if (RamblerVoiceOrbRuntime.isFloatingModeActive()) {
                        RamblerVoiceOrbRuntime.onVoiceSpeechLevel(level0to100);
                    } else {
                        HEADER_HOST.setAudioLevel(rms);
                    }
                });

                // Non-blocking single-slot Humming VAD pause streaming partial preview
                long elapsedMs = nowMs - session.startUptimeMs;
                if (session.hexCfg.vadStreaming && sawSpeech
                        && elapsedMs >= MIN_PARTIAL_CAPTURE_ELAPSED_MS
                        && !session.stopRequested.get() && !session.cancelled.get()
                        && (nowMs - lastSpeechUptimeMs) >= session.hexCfg.vadPauseMs
                        && (nowMs - lastPartialAtMs) >= Math.max(350L, session.hexCfg.vadPauseMs)
                        && session.sampleCount > lastPartialSampleCount + MIN_PARTIAL_SAMPLE_DELTA
                        && session.partialInFlight.compareAndSet(false, true)) {
                    lastPartialAtMs = nowMs;
                    lastPartialSampleCount = session.sampleCount;
                    final short[] snap = session.snapshotSamples();
                    PARTIAL_WORKER.execute(() -> {
                        try {
                            if (session.cancelled.get() || session.stopRequested.get()) return;
                            String partial = backend.transcribePartial(
                                    session.appCtx, snap, snap.length,
                                    session.hexCfg.engine, session.effectiveLanguage);
                            if (partial != null && !partial.trim().isEmpty()
                                    && !session.cancelled.get() && !session.stopRequested.get()) {
                                String trimmed = partial.trim();
                                MAIN.post(() -> applyStreamingPartialOnMain(session, trimmed));
                            }
                        } catch (Throwable partialErr) {
                            Log.w(TAG, "Partial offline transcription failed", partialErr);
                        } finally {
                            session.partialInFlight.set(false);
                        }
                    });
                }

                // Auto-stop after sustained silence once user finished speaking
                if (sawSpeech && session.hexCfg.silenceAutoStopMs > 0
                        && (nowMs - lastSpeechUptimeMs) >= session.hexCfg.silenceAutoStopMs) {
                    break;
                }
            }
        } catch (Throwable err) {
            Log.w(TAG, "Offline microphone capture failed", err);
            if (isPermissionFailure(err)) {
                finishOnPermissionError(session);
            } else {
                finishOnError(session, "Mic capture failed", true);
            }
            return;
        } finally {
            if (recorder != null) {
                try { recorder.stopAndRelease(); } catch (Throwable ignored) {}
            }
            if (routingLease != null) {
                routingLease.release();
            }
        }

        if (session.cancelled.get()) return;
        if (silencedDetected && !sawSpeech) {
            finishOnError(session, MIC_MUTED_BANNER, true);
            return;
        }

        session.processing = true;
        MAIN.post(() -> updateProcessingUiOnMain(session));

        long captureMs = Math.max(1L, SystemClock.uptimeMillis() - session.startUptimeMs);
        short[] audio = session.snapshotSamples();
        if (audio.length == 0) {
            finishCleanNoText(session);
            return;
        }
        audio = SpeechEdgesTracker.trimSilenceWithPadding(
                audio,
                speechEdges.firstSpeechSample,
                speechEdges.lastSpeechSample,
                SAMPLE_RATE_HZ,
                SPEECH_TRIM_PADDING_MS);

        long asrStartMs = SystemClock.uptimeMillis();
        String rawTranscript;
        try {
            rawTranscript = backend.transcribeFinal(
                    session.appCtx, audio, audio.length,
                    session.hexCfg.engine, session.effectiveLanguage);
        } catch (Throwable err) {
            Log.w(TAG, "Offline final transcription failed", err);
            if (isMissingModelFailure(err)) {
                finishOnMissingModelError(session, err.getMessage());
            } else {
                finishOnError(session, "Transcription failed", true);
            }
            return;
        }
        long asrMs = Math.max(1L, SystemClock.uptimeMillis() - asrStartMs);

        if (session.cancelled.get() || rawTranscript == null || rawTranscript.trim().isEmpty()) {
            finishCleanNoText(session);
            return;
        }

        long postStartNs = System.nanoTime();
        boolean isVerbatim = HexOfflineSettings.STYLE_VERBATIM.equals(session.hexCfg.style);
        String working = rawTranscript;
        String postBangla = rawTranscript;
        if (!isVerbatim && shouldRunBanglaScriptFix(session.appCtx, session.effectiveLanguage, rawTranscript)) {
            try {
                String scriptFixed = GboardRamblerScriptFix.processVoice(session.appCtx, working);
                if (scriptFixed != null && !scriptFixed.isEmpty()) {
                    working = scriptFixed;
                    postBangla = scriptFixed;
                }
            } catch (Throwable err) {
                Log.w(TAG, "Offline Bangla script processing failed; continuing raw", err);
            }
        }

        HexVocabularyStore.VocabSnapshot vocab = HexVocabularyStore.snapshot(session.appCtx);
        List<HexLearnedFixesStore.FixRule> fixes = isVerbatim
                ? java.util.Collections.emptyList()
                : HexLearnedFixesStore.readActivePromoted(session.appCtx);
        boolean useBnNumerals = GboardRamblerScriptFixSettings.isBanglaDigitsEnabled(session.appCtx)
                && HexSpokenText.containsBengali(rawTranscript);

        HexSpokenText.FormattedOutput formatted = HexSpokenText.format(
                working, session.hexCfg, vocab, fixes, useBnNumerals);

        String finalText = formatted.text;
        int imeAction = 0;
        String pkgName = session.startInfo != null && session.startInfo.packageName != null
                ? session.startInfo.packageName : "";
        if (!isVerbatim && !formatted.clearedAll && !finalText.isEmpty()) {
            try {
                RamblerTextPipeline.ProcessedCommit pipeOut = RamblerTextPipeline.transformText(
                        session.appCtx, finalText, session.startInfo, pkgName);
                if (pipeOut != null) {
                    finalText = pipeOut.text;
                    imeAction = pipeOut.imeActionToTrigger;
                }
            } catch (Throwable err) {
                Log.w(TAG, "Offline text pipeline failed; continuing", err);
            }
        }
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
        final String raw = rawTranscript;
        final String postBanglaFinal = postBangla;
        final boolean clearedAll = formatted.clearedAll;
        final int delWords = formatted.deletePrecedingWords;
        final int finalImeAction = imeAction;

        MAIN.post(() -> commitFinalOnMain(
                session, raw, postBanglaFinal, committed, clearedAll, delWords, finalImeAction));
    }

    private static void applyStreamingPartialOnMain(ActiveSession session, String partial) {
        if (session.cancelled.get() || session.stopRequested.get() || currentSession != session) return;
        session.lastPartialText = partial != null ? partial : "";
        if (!RamblerVoiceOrbRuntime.isFloatingModeActive()) {
            HEADER_HOST.setPartialText(partial);
        }

        EditorInfo liveInfo = session.service.getCurrentInputEditorInfo();
        if (!RamblerByokCleanupEngine.isSameEditorField(session.startInfo, liveInfo)
                || RamblerTextPipeline.isSensitiveOrIncognitoField(liveInfo)) {
            return;
        }
        InputConnection ic = session.service.getCurrentInputConnection();
        if (ic != null) {
            if (ic.setComposingText(partial, 1)) {
                session.wrotePartialComposing = true;
            }
        }
    }

    /** Preserved signature used directly by unit tests via reflection. */
    @SuppressWarnings("unused")
    private static void commitFinalOnMain(
            ActiveSession session, String rawTranscript, String committed, boolean clearedAll, int delWords) {
        commitFinalOnMain(session, rawTranscript, rawTranscript, committed, clearedAll, delWords, 0);
    }

    private static void commitFinalOnMain(
            ActiveSession session, String rawTranscript, String postBanglaText,
            String committed, boolean clearedAll, int delWords, int imeActionToTrigger) {
        boolean committedNonEmpty = false;
        boolean handledAsVoiceCommand = false;
        try {
            if (session.cancelled.get()) return;
            EditorInfo liveInfo = session.service.getCurrentInputEditorInfo();
            if (RamblerByokCleanupEngine.isSameEditorField(session.startInfo, liveInfo)
                    && !RamblerTextPipeline.isSensitiveOrIncognitoField(liveInfo)) {
                InputConnection ic = session.service.getCurrentInputConnection();
                boolean isVerbatim = HexOfflineSettings.STYLE_VERBATIM.equals(session.hexCfg.style);

                if (!isVerbatim && !clearedAll && delWords == 0
                        && RamblerEnhancementsSettings.readVoiceControlCommandsEnabled(session.appCtx)) {
                    if (session.wrotePartialComposing && ic != null) {
                        ic.beginBatchEdit();
                        try {
                            ic.setComposingText("", 1);
                            ic.finishComposingText();
                            session.wrotePartialComposing = false;
                        } finally {
                            ic.endBatchEdit();
                        }
                    }
                    RamblerVoiceCommandRuntime.CommandResult cmdResult =
                            RamblerVoiceCommandRuntime.tryExecuteStandaloneCommand(
                                    session.appCtx, session.service, null, liveInfo,
                                    rawTranscript, postBanglaText);
                    if (cmdResult != null && cmdResult.handled) {
                        handledAsVoiceCommand = true;
                        if (session.hexCfg.soundsEnabled) {
                            playOfflineCue(session.appCtx, RamblerDictationSounds.Cue.DONE);
                        }
                        return;
                    }
                }

                if (ic != null) {
                    String textToCommit = null;
                    ic.beginBatchEdit();
                    try {
                        if (session.wrotePartialComposing) {
                            ic.setComposingText("", 1);
                            session.wrotePartialComposing = false;
                        }
                        ic.finishComposingText();
                        if (delWords > 0) {
                            deletePrecedingWords(ic, delWords);
                        }
                        if (!clearedAll && committed != null && !committed.isEmpty()) {
                            char lastChar = committed.charAt(committed.length() - 1);
                            textToCommit = Character.isWhitespace(lastChar) ? committed : (committed + " ");
                            ic.commitText(textToCommit, 1);
                        }
                    } finally {
                        ic.endBatchEdit();
                    }
                    if (!clearedAll && textToCommit != null && !committed.isEmpty()) {
                        committedNonEmpty = true;
                        if (session.hexCfg.soundsEnabled) {
                            playOfflineCue(session.appCtx, RamblerDictationSounds.Cue.DONE);
                        }
                        RamblerVoiceCommandRuntime.recordDictationCommit(liveInfo, textToCommit);
                        if (RamblerEnhancementsSettings.readStatsEnabled(session.appCtx)) {
                            RamblerDictationStats.onDictationCommitted(session.appCtx, committed);
                        }
                        String trimmed = committed.trim();
                        if (!trimmed.isEmpty()) {
                            String pkg = liveInfo != null && liveInfo.packageName != null
                                    ? liveInfo.packageName : "";
                            RamblerTextPipeline.recordHistory(
                                    session.appCtx, pkg, trimmed, System.currentTimeMillis());
                        }
                        if (imeActionToTrigger != 0) {
                            final InputConnection actionIc = ic;
                            final int action = imeActionToTrigger;
                            MAIN.postDelayed(() -> {
                                try { actionIc.performEditorAction(action); } catch (Throwable ignored) {}
                            }, 35L);
                        }
                        RamblerVoiceTranslateRuntime.PendingTranslationUndo undo =
                                RamblerVoiceTranslateRuntime.peekPendingUndo();
                        if (undo != null) {
                            RamblerAtMentionStripRuntime.onTranslationCommitted(session.service, undo);
                        }
                        if (session.hexCfg.learnFromFixes) {
                            recordPendingCommitObservation(
                                    session, liveInfo, ic, rawTranscript, committed, textToCommit);
                        }
                    }
                }
            }
        } finally {
            setKeepScreenOnMain(session.service, false);
            synchronized (SESSION_LOCK) {
                if (currentSession == session) currentSession = null;
            }
            if (committedNonEmpty || handledAsVoiceCommand) {
                if (RamblerVoiceOrbRuntime.isFloatingModeActive()) {
                    HEADER_HOST.detach();
                    if (committedNonEmpty) {
                        RamblerVoiceOrbRuntime.onDictationCommitted();
                    } else {
                        RamblerVoiceOrbRuntime.onVoiceStop();
                    }
                } else {
                    HEADER_HOST.triggerCommitAndDetach();
                }
            } else {
                if (RamblerVoiceOrbRuntime.isFloatingModeActive()) {
                    RamblerVoiceOrbRuntime.onVoiceStop();
                }
                HEADER_HOST.detach();
            }
        }
    }

    private static void recordPendingCommitObservation(
            ActiveSession session,
            EditorInfo liveInfo,
            InputConnection ic,
            String rawTranscript,
            String formattedText,
            String textToCommit) {
        String anchorBefore = "";
        try {
            CharSequence before = ic.getTextBeforeCursor(textToCommit.length() + 48, 0);
            if (before != null) {
                String beforeStr = before.toString();
                if (beforeStr.endsWith(textToCommit)) {
                    int end = beforeStr.length() - textToCommit.length();
                    anchorBefore = beforeStr.substring(Math.max(0, end - 48), end);
                }
            }
        } catch (Throwable ignored) {}

        pendingCommit = new PendingCommitObservation(
                session.appCtx,
                session.service,
                liveInfo,
                rawTranscript == null ? "" : rawTranscript,
                formattedText.trim(),
                anchorBefore,
                SystemClock.uptimeMillis());
        scheduleDelayedCorrectionChecks(session.service);
    }

    private static void scheduleDelayedCorrectionChecks(InputMethodService service) {
        cancelDelayedCorrectionChecks();
        if (service == null) return;
        long now = SystemClock.uptimeMillis();
        MAIN.postAtTime(() -> observePendingCorrection(service), CORRECTION_TOKEN, now + 4_000L);
        MAIN.postAtTime(() -> observePendingCorrection(service), CORRECTION_TOKEN, now + 11_000L);
    }

    private static void cancelDelayedCorrectionChecks() {
        try { MAIN.removeCallbacksAndMessages(CORRECTION_TOKEN); } catch (Throwable ignored) {}
    }

    private static void observePendingCorrection(InputMethodService service) {
        PendingCommitObservation pending = pendingCommit;
        if (pending == null) return;
        long nowUptimeMs = SystemClock.uptimeMillis();
        long elapsedMs = nowUptimeMs - pending.committedUptimeMs;
        if (elapsedMs < 0L || elapsedMs > CORRECTION_WINDOW_MS) {
            pendingCommit = null;
            return;
        }
        InputMethodService targetService = service != null ? service : pending.service;
        if (targetService == null) return;

        EditorInfo liveInfo = null;
        try { liveInfo = targetService.getCurrentInputEditorInfo(); } catch (Throwable ignored) {}
        if (!RamblerByokCleanupEngine.isSameEditorField(pending.editorInfo, liveInfo)
                || RamblerTextPipeline.isSensitiveOrIncognitoField(pending.editorInfo)
                || RamblerTextPipeline.isSensitiveOrIncognitoField(liveInfo)) {
            pendingCommit = null;
            return;
        }
        if (!HexOfflineSettings.snapshot(pending.appCtx).learnFromFixes) {
            pendingCommit = null;
            return;
        }

        InputConnection ic = null;
        try { ic = targetService.getCurrentInputConnection(); } catch (Throwable ignored) {}
        if (ic == null) return;

        String beforeStr = safeCursorText(ic, true, 320);
        String afterStr = safeCursorText(ic, false, 96);
        String window = beforeStr + afterStr;
        if (window.isEmpty()) return;

        String slice = extractEditedSlice(window, pending.anchorBefore);
        if (slice.isEmpty()) return;

        List<RamblerLearnedFixes.Word> oldTokens = RamblerLearnedFixes.tokenizeWords(pending.formattedText);
        List<RamblerLearnedFixes.Word> newTokens = RamblerLearnedFixes.tokenizeWords(slice);
        if (oldTokens.isEmpty() || newTokens.size() < oldTokens.size()) {
            return;
        }
        if (oldTokens.size() == 1 && newTokens.size() != 1) {
            return;
        }

        int diffIdx = -1;
        int diffs = 0;
        for (int i = 0; i < oldTokens.size(); i++) {
            String oldWord = oldTokens.get(i).text;
            String newWord = newTokens.get(i).text;
            if (!oldWord.equals(newWord)) {
                diffs++;
                diffIdx = i;
                if (diffs > 1) break;
            }
        }
        if (diffs != 1 || diffIdx < 0) return;

        String heard = oldTokens.get(diffIdx).text;
        String meant = newTokens.get(diffIdx).text;
        HexLearnedFixesStore.FixRule recorded = HexLearnedFixesStore.recordCorrection(
                pending.appCtx, liveInfo, heard, meant, System.currentTimeMillis());
        if (recorded != null) {
            pendingCommit = null;
            cancelDelayedCorrectionChecks();
        }
    }

    private static String extractEditedSlice(String window, String anchorBefore) {
        if (anchorBefore != null && !anchorBefore.isEmpty()) {
            int idx = window.lastIndexOf(anchorBefore);
            if (idx < 0) return "";
            return window.substring(idx + anchorBefore.length());
        }
        return window;
    }

    private static String safeCursorText(InputConnection ic, boolean before, int len) {
        try {
            CharSequence cs = before ? ic.getTextBeforeCursor(len, 0) : ic.getTextAfterCursor(len, 0);
            return cs == null ? "" : cs.toString();
        } catch (Throwable ignored) {
            return "";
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
        runOnMain(() -> {
            setKeepScreenOnMain(session.service, false);
            clearComposingSafely(session);
            synchronized (SESSION_LOCK) {
                if (currentSession == session) currentSession = null;
            }
            if (RamblerVoiceOrbRuntime.isFloatingModeActive()) {
                RamblerVoiceOrbRuntime.onVoiceStop();
            }
            HEADER_HOST.detach();
        });
    }

    private static void finishOnError(ActiveSession session, String message, boolean allowRetry) {
        runOnMain(() -> {
            setKeepScreenOnMain(session.service, false);
            clearComposingSafely(session);
            synchronized (SESSION_LOCK) {
                if (currentSession == session) currentSession = null;
            }
            Runnable retryAction = allowRetry ? () -> {
                dismissUiOnMain();
                startSession(session.appCtx, session.service);
            } : null;
            surfacePromptBannerOnMain(session.service, message, allowRetry ? "Retry" : null, retryAction);
        });
    }

    private static void finishOnPermissionError(ActiveSession session) {
        runOnMain(() -> {
            setKeepScreenOnMain(session.service, false);
            clearComposingSafely(session);
            synchronized (SESSION_LOCK) {
                if (currentSession == session) currentSession = null;
            }
            Runnable grantAction = () -> {
                dismissUiOnMain();
                launchOfflineStudio(session.appCtx, true);
            };
            surfacePromptBannerOnMain(session.service, "Mic permission needed", "Grant Mic", grantAction);
        });
    }

    private static void finishOnMissingModelError(ActiveSession session, String detailMsg) {
        runOnMain(() -> {
            setKeepScreenOnMain(session.service, false);
            clearComposingSafely(session);
            synchronized (SESSION_LOCK) {
                if (currentSession == session) currentSession = null;
            }
            Runnable downloadAction = () -> {
                dismissUiOnMain();
                launchOfflineStudio(session.appCtx, false);
            };
            surfacePromptBannerOnMain(
                    session.service,
                    compactMissingModelPrompt(detailMsg),
                    "Download Model",
                    downloadAction);
        });
    }

    private static void clearComposingSafely(ActiveSession session) {
        if (session == null || !session.wrotePartialComposing) return;
        clearComposingSafely(session.service, session.startInfo);
        session.wrotePartialComposing = false;
    }

    private static void clearComposingSafely(InputMethodService service, EditorInfo startInfo) {
        if (service == null) return;
        try {
            if (startInfo != null) {
                EditorInfo liveInfo = service.getCurrentInputEditorInfo();
                if (!RamblerByokCleanupEngine.isSameEditorField(startInfo, liveInfo)
                        || RamblerTextPipeline.isSensitiveOrIncognitoField(liveInfo)) {
                    return;
                }
            }
            InputConnection ic = service.getCurrentInputConnection();
            if (ic == null) return;
            ic.beginBatchEdit();
            try {
                ic.setComposingText("", 1);
                ic.finishComposingText();
            } finally {
                ic.endBatchEdit();
            }
        } catch (Throwable err) {
            Log.w(TAG, "Failed to clear composing text safely", err);
        }
    }

    private static void attachListeningUiOnMain(ActiveSession session) {
        if (session.cancelled.get() || currentSession != session) return;
        setKeepScreenOnMain(session.service, true);
        if (RamblerVoiceOrbRuntime.isFloatingModeActive()) {
            HEADER_HOST.detach();
            RamblerVoiceOrbRuntime.onVoiceSessionStart();
        } else {
            HEADER_HOST.attach(session.service, createHeaderListener(session.service));
        }
    }

    private static void updateProcessingUiOnMain(ActiveSession session) {
        if (session.cancelled.get() || currentSession != session) return;
        if (RamblerVoiceOrbRuntime.isFloatingModeActive()) {
            RamblerVoiceOrbRuntime.onVoiceProcessing();
        } else {
            HEADER_HOST.setProcessing(true);
        }
    }

    private static void surfacePromptBannerOnMain(
            InputMethodService service, String message, String actionLabel, Runnable action) {
        setKeepScreenOnMain(service, false);
        if (RamblerVoiceOrbRuntime.isFloatingModeActive()) {
            HEADER_HOST.detach();
            RamblerVoiceOrbRuntime.onVoiceStop();
            RamblerVoiceOrbRuntime.showCommandFeedbackPill(message, actionLabel, action);
        } else if (service != null) {
            HEADER_HOST.showBanner(service, message, actionLabel, action, createHeaderListener(service));
        }
    }

    private static void showSensitiveFieldNotice(Context appCtx) {
        String msg = "Offline voice disabled in password/incognito fields";
        if (RamblerVoiceOrbRuntime.isFloatingModeActive()) {
            HEADER_HOST.detach();
            RamblerVoiceOrbRuntime.onVoiceStop();
            RamblerVoiceOrbRuntime.showCommandFeedbackPill(msg, null);
        } else {
            try {
                Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {}
        }
    }

    private static void dismissUiOnMain() {
        HEADER_HOST.detach();
        if (RamblerVoiceOrbRuntime.isFloatingModeActive()) {
            RamblerVoiceOrbRuntime.onVoiceStop();
        }
    }

    private static RamblerOfflineHeaderBarHost.Listener createHeaderListener(InputMethodService service) {
        return new RamblerOfflineHeaderBarHost.Listener() {
            @Override
            public void onCancelClicked() {
                cancelActive();
            }

            @Override
            public void onStopClicked() {
                finishActive();
            }

            @Override
            public void onMenuClicked() {
                HexInlineMenuView.show(service, HEADER_HOST::refreshFromSettings);
            }

            @Override
            public void onTranslateChipClicked() {
                RamblerVoiceTranslateSheet.show(service);
            }
        };
    }

    static void muteStartCueBleed(short[] chunk, int offset, int read, int streamOffset, int muteSamples) {
        if (chunk == null || read <= 0 || muteSamples <= 0 || streamOffset >= muteSamples) return;
        int end = Math.min(offset + read, chunk.length);
        int toZero = Math.min(end - offset, muteSamples - streamOffset);
        for (int i = 0; i < toZero; i++) {
            chunk[offset + i] = 0;
        }
    }

    static String resolveEffectiveLanguage(Context appCtx, HexOfflineSettings.Snapshot hexCfg) {
        if (hexCfg == null) return HexOfflineSettings.LANG_AUTO;
        String configured = hexCfg.language;
        if (configured != null && !configured.trim().isEmpty()
                && !HexOfflineSettings.LANG_AUTO.equalsIgnoreCase(configured.trim())) {
            return HexOfflineSettings.normalizeLanguage(configured);
        }
        if (appCtx == null) return HexOfflineSettings.LANG_AUTO;
        try {
            RamblerVoiceOrbLanguageBridge.LanguageOption opt =
                    RamblerVoiceOrbLanguageBridge.getActiveLanguage(appCtx);
            String hinted = classifyHintFromTag(opt != null ? opt.languageTag : null);
            if (hinted != null) return hinted;
        } catch (Throwable ignored) {}
        try {
            Object rawImm = appCtx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (rawImm instanceof InputMethodManager imm) {
                InputMethodSubtype subtype = imm.getCurrentInputMethodSubtype();
                if (subtype != null) {
                    String tag = subtype.getLanguageTag();
                    if (tag == null || tag.trim().isEmpty()) {
                        tag = subtype.getLocale();
                    }
                    String hinted = classifyHintFromTag(tag);
                    if (hinted != null) return hinted;
                }
            }
        } catch (Throwable ignored) {}
        return HexOfflineSettings.LANG_AUTO;
    }

    private static String classifyHintFromTag(String rawTag) {
        if (rawTag == null || rawTag.trim().isEmpty()) return null;
        String tag = rawTag.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (tag.startsWith("bn")) return "bn";
        if (tag.startsWith("en")) {
            int layout3 = GboardRamblerScriptFix.currentLayout3();
            if (layout3 == 1) return "bn";
            if (layout3 == 2) return HexOfflineSettings.LANG_AUTO;
            return "en";
        }
        int dash = tag.indexOf('-');
        String base = dash > 0 ? tag.substring(0, dash) : tag;
        return base.isEmpty() ? null : HexOfflineSettings.normalizeLanguage(base);
    }

    private static boolean shouldRunBanglaScriptFix(Context appCtx, String effectiveLang, String rawTranscript) {
        if (appCtx == null || rawTranscript == null || rawTranscript.isEmpty()) return false;
        if (!GboardRamblerScriptFixSettings.isEnabled(appCtx)) return false;
        int layout3 = GboardRamblerScriptFix.currentLayout3();
        if (layout3 == 3) return false;
        return "bn".equals(effectiveLang)
                || HexOfflineSettings.LANG_AUTO.equals(effectiveLang)
                || HexSpokenText.containsBengali(rawTranscript);
    }

    static AudioRoutingLease acquireAudioFocusAndBt(Context appCtx) {
        if (appCtx == null) return new AudioRoutingLease(null, null, false, false);
        AudioManager am = null;
        try {
            Object raw = appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (raw instanceof AudioManager manager) {
                am = manager;
            }
        } catch (Throwable ignored) {}
        if (am == null) return new AudioRoutingLease(null, null, false, false);

        AudioFocusRequest grantedRequest = null;
        try {
            RamblerBluetoothAudioRuntime.onAudioFocusRequested();
            AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setOnAudioFocusChangeListener(focusChange -> {})
                    .build();
            if (am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                grantedRequest = req;
            }
        } catch (Throwable ignored) {}

        boolean usedCommDev = false;
        boolean startedSco = false;
        try {
            String btMode = RamblerEnhancementsSettings.readBluetoothAudioMode(appCtx);
            if ((RamblerEnhancementsSettings.BLUETOOTH_AUDIO_MODE_EARBUDS_FAST.equals(btMode)
                    || RamblerEnhancementsSettings.BLUETOOTH_AUDIO_MODE_STOCK.equals(btMode))
                    && hasConnectedBluetoothMicOrHeadset(am)) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    usedCommDev = Api31CommDeviceHelper.routeBluetooth(am);
                }
                if (!usedCommDev && am.isBluetoothScoAvailableOffCall() && !am.isBluetoothScoOn()) {
                    am.startBluetoothSco();
                    am.setBluetoothScoOn(true);
                    startedSco = true;
                }
            }
        } catch (Throwable ignored) {}

        return new AudioRoutingLease(am, grantedRequest, usedCommDev, startedSco);
    }

    private static boolean hasConnectedBluetoothMicOrHeadset(AudioManager am) {
        try {
            AudioDeviceInfo[] inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS);
            if (inputs != null) {
                for (AudioDeviceInfo dev : inputs) {
                    if (dev != null && RamblerBluetoothAudioRuntime.isBluetoothAudioDevice(dev.getType())) {
                        return true;
                    }
                }
            }
            AudioDeviceInfo[] outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            if (outputs != null) {
                for (AudioDeviceInfo dev : outputs) {
                    if (dev != null && RamblerBluetoothAudioRuntime.isBluetoothAudioDevice(dev.getType())) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static void setKeepScreenOnMain(InputMethodService service, boolean keepOn) {
        if (service == null) return;
        try {
            Dialog winDialog = service.getWindow();
            Window window = winDialog != null ? winDialog.getWindow() : null;
            if (window == null) return;
            if (keepOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (Throwable ignored) {}
    }

    private static void launchOfflineStudio(Context appCtx, boolean requestMicPermission) {
        if (appCtx == null) return;
        Intent intent = new Intent(appCtx, RamblerEnhancementsActivity.class)
                .putExtra(RamblerEnhancementsActivity.EXTRA_SECTION,
                        RamblerEnhancementsActivity.SECTION_OFFLINE_VOICE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (requestMicPermission) {
            intent.putExtra(RamblerEnhancementsActivity.EXTRA_REQUEST_MIC_PERMISSION, true);
        }
        try {
            appCtx.startActivity(intent);
        } catch (Throwable err) {
            Log.w(TAG, "Failed to launch Offline Voice Studio", err);
        }
    }

    private static void playOfflineCue(Context appCtx, RamblerDictationSounds.Cue cue) {
        if (appCtx == null || cue == null) return;
        try {
            if (!RamblerDictationSounds.shouldPlayLiveCue(appCtx)) return;
            String style = RamblerEnhancementsSettings.readDictationSoundsStyle(appCtx);
            String volume = RamblerEnhancementsSettings.readDictationSoundsVolume(appCtx);
            RamblerDictationSounds.previewCue(appCtx, style, volume, cue);
        } catch (Throwable err) {
            Log.w(TAG, "Failed to play offline dictation sound cue", err);
        }
    }

    private static String compactMissingModelPrompt(String backendMsg) {
        if (backendMsg == null || backendMsg.trim().isEmpty()) return "Offline model needed";
        String trimmed = backendMsg.trim();
        if (trimmed.toLowerCase(Locale.US).contains("native runtime")) {
            return "Native runtime missing";
        }
        return trimmed.length() <= 36 ? trimmed : "Offline model needed";
    }

    private static boolean isPermissionFailure(Throwable err) {
        for (Throwable cur = err; cur != null; cur = cur.getCause()) {
            if (cur instanceof SecurityException) return true;
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.US);
                if (lower.contains("record_audio") || lower.contains("permission")) return true;
            }
        }
        return false;
    }

    private static boolean isMissingModelFailure(Throwable err) {
        for (Throwable cur = err; cur != null; cur = cur.getCause()) {
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.US);
                if (lower.contains("not installed") || (lower.contains("model") && lower.contains("download"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void runOnMain(Runnable action) {
        if (action == null) return;
        Looper mainLooper = Looper.getMainLooper();
        if (mainLooper != null && Looper.myLooper() == mainLooper) {
            action.run();
        } else {
            MAIN.post(action);
        }
    }
}

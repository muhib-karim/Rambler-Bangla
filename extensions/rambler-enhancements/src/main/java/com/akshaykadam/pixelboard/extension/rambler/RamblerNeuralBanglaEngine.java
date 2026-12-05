/*
 * On-device arm64-v8a neural Bangla + Mixed engine (Gemma-3-270M via llama.cpp JNI).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package com.akshaykadam.pixelboard.extension.rambler;

import android.content.Context;
import android.util.Log;

import com.akshaykadam.pixelboard.extension.ramblerlite.GboardRamblerLiteScriptRuntime;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zero-config on-device neural Bangla + Mixed dictation post-processor backed by
 * {@code librambler_neural_jni.so} (Gemma-3-270M via {@code llama.cpp}).
 *
 * <p>Fail-closed contract: {@link #tryProcessVoice(Context, String)} returns {@code null} on any
 * bypass mode ({@code ENGLISH_LATIN}/{@code UNSET}), disabled setting, missing/unverified model or
 * native library, protected-span overflow ({@code > 3} spans in a single clause), strict sentinel
 * unmask mismatch, inference timeout ({@value #DEFAULT_INFER_TIMEOUT_MS} ms), or runtime error,
 * allowing {@code RamblerTextPipeline} to fall seamlessly through to
 * {@link GboardRamblerScriptFix#processVoice(String)}.</p>
 */
public final class RamblerNeuralBanglaEngine {
    private static final String TAG = "RamblerNeuralEngine";

    public static final int MODE_BYPASS = -1;
    public static final int MODE_ALL_BANGLA_BN_DIGITS = 0;
    public static final int MODE_MIXED_BN_EN = 1;
    public static final int MODE_ALL_BANGLA_ASCII_DIGITS = 2;

    public static final int DEFAULT_INFER_TIMEOUT_MS = 1500;
    public static final long DEFAULT_IDLE_UNLOAD_DELAY_MS = 45_000L;
    public static final long DEFAULT_INIT_RETRY_COOLDOWN_MS = 60_000L;
    public static final int MAX_SPANS_PER_CLAUSE = 3;
    private static final int MAX_CLAUSES = 3;
    private static final int MAX_INPUT_UTF8_BYTES = 1200;

    private static final int TASK_PENDING = 0;
    private static final int TASK_RUNNING = 1;
    private static final int TASK_CANCELLED_BEFORE_START = 2;

    // Protected span matchers (reusing GboardRamblerScriptFix / GboardRamblerSegmentLock rules)
    private static final Pattern BACKTICK_SPAN =
            Pattern.compile("`[^`\\r\\n]+`");
    private static final Pattern SCHEME_URL_SPAN =
            Pattern.compile("https?://\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern WWW_URL_SPAN =
            Pattern.compile("\\bwww\\.[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+(?:[/?#]\\S*)?",
                    Pattern.CASE_INSENSITIVE);
    // Unambiguous tech TLDs only so missing-space sentence breaks ending in common words
    // (.to, .in, .us, .me, .it, .is, .no, .so, .do, .go, .at, .by, .be, .am, .as, .if, .of,
    // .on, .or, .up) are never falsely masked unless prefixed by http(s):// or www.
    private static final Pattern BARE_DOMAIN_SPAN = Pattern.compile(
            "(?<![A-Za-z0-9@._-])(?:[A-Za-z0-9-]+\\.)+"
                    + "(?:(?:com|org|net|edu|gov|co)(?:\\.(?:bd|uk|au|ca|de|jp|nz|sg|pk))?"
                    + "|io|dev|app|bd|ai|uk|de|jp|gg|xyz|pdf)"
                    + "(?:[/?#]\\S*)?(?![A-Za-z0-9-])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EMAIL_SPAN =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+");
    private static final Pattern HASHTAG_SPAN =
            Pattern.compile("(?<![A-Za-z0-9_])#[A-Za-z0-9_]+");
    private static final Pattern HANDLE_SPAN =
            Pattern.compile("(?<![A-Za-z0-9_.])@[A-Za-z0-9_]+");
    private static final Pattern SENTINEL_TOKEN =
            Pattern.compile("__P([0-2])__");
    private static final Pattern CLAUSE_BOUNDARY =
            Pattern.compile("[.!?\\u0964]+\\s+|\\r?\\n+");

    /**
     * Package-private seam allowing JVM unit tests to verify 3-mode routing, UTF-8 byte[]
     * roundtrip, sentinel masking and strict unmasking, timeout cancellation, and lifecycle
     * without loading {@code .so}.
     */
    interface InferenceBackend {
        boolean ensureLibraryLoaded(Context context);

        long init(String modelPath, int nThreads);

        byte[] infer(long handle, int mode, byte[] inputUtf8, int timeoutMs);

        void cancel(long handle);

        void free(long handle);
    }

    private static final InferenceBackend JNI_BACKEND = new InferenceBackend() {
        @Override
        public boolean ensureLibraryLoaded(Context context) {
            return RamblerNeuralLibraryLoader.ensureLoaded(context);
        }

        @Override
        public long init(String modelPath, int nThreads) {
            return nativeInit(modelPath, nThreads);
        }

        @Override
        public byte[] infer(long handle, int mode, byte[] inputUtf8, int timeoutMs) {
            return nativeInfer(handle, mode, inputUtf8, timeoutMs);
        }

        @Override
        public void cancel(long handle) {
            nativeCancel(handle);
        }

        @Override
        public void free(long handle) {
            nativeFree(handle);
        }
    };

    static final class SpanInterval {
        final int start;
        final int end;

        SpanInterval(int start, int end) {
            this.start = start;
            this.end = end;
        }
    }

    static final class MaskedClause {
        final String leadingWs;
        final String maskedText;
        final List<String> spans;
        final String separatorAfter;

        MaskedClause(String leadingWs, String maskedText, List<String> spans, String separatorAfter) {
            this.leadingWs = leadingWs == null ? "" : leadingWs;
            this.maskedText = maskedText;
            this.spans = spans;
            this.separatorAfter = separatorAfter == null ? "" : separatorAfter;
        }

        MaskedClause withAppendedSeparator(String extra) {
            if (extra == null || extra.isEmpty()) {
                return this;
            }
            return new MaskedClause(leadingWs, maskedText, spans, separatorAfter + extra);
        }
    }

    private static final Object EXEC_LOCK = new Object();
    private static final Object CANCEL_LOCK = new Object();
    private static final Object IDLE_LOCK = new Object();

    private static ExecutorService inferExecutor;
    private static ScheduledExecutorService idleScheduler;
    private static ScheduledFuture<?> pendingIdleUnload;

    private static final AtomicBoolean INFER_BUSY = new AtomicBoolean(false);
    private static final AtomicBoolean PRELOAD_QUEUED = new AtomicBoolean(false);

    private static volatile InferenceBackend backendOverrideForTesting;
    private static volatile String modelPathOverrideForTesting;
    private static volatile int inferTimeoutMs = DEFAULT_INFER_TIMEOUT_MS;
    private static volatile long idleUnloadDelayMs = DEFAULT_IDLE_UNLOAD_DELAY_MS;
    private static volatile long initRetryCooldownMs = DEFAULT_INIT_RETRY_COOLDOWN_MS;

    private static volatile long nativeHandle;
    private static volatile String loadedModelPath;
    private static volatile String failedInitModelPath;
    private static volatile long failedInitModelMtime;
    private static volatile long failedInitAtNanos;

    private RamblerNeuralBanglaEngine() {
    }

    // Exact JNI declarations matching rambler_neural_jni.cpp
    private static native long nativeInit(String modelPath, int nThreads);

    private static native byte[] nativeInfer(long handle, int mode, byte[] inputUtf8, int timeoutMs);

    private static native void nativeCancel(long handle);

    private static native void nativeFree(long handle);

    /**
     * big.LITTLE-friendly adaptive CPU thread count across Android devices: clamped to
     * {@code [2, 3]} so inference stays on prime/mid cores instead of stalling on LITTLE cores.
     */
    public static int resolveThreadCount() {
        return computeThreadCount(Runtime.getRuntime().availableProcessors());
    }

    static int computeThreadCount(int availableProcessors) {
        return Math.max(2, Math.min(3, availableProcessors / 2));
    }

    /**
     * Exact 3-mode routing:
     * <ul>
     *   <li>{@code ALL_BANGLA} + Bangla digits ON &rarr; {@code 0}</li>
     *   <li>{@code MIXED_BN_EN} &rarr; {@code 1}</li>
     *   <li>{@code ALL_BANGLA} + ASCII digits &rarr; {@code 2}</li>
     *   <li>{@code ENGLISH_LATIN} / {@code UNSET} &rarr; {@link #MODE_BYPASS} ({@code -1})</li>
     * </ul>
     */
    public static int resolveMode(Context ctx) {
        GboardRamblerLiteScriptRuntime.ActiveKeyboardMode kbMode =
                GboardRamblerLiteScriptRuntime.getActiveKeyboardMode();
        if (kbMode == null) {
            return MODE_BYPASS;
        }
        switch (kbMode) {
            case ALL_BANGLA:
                boolean bnDigits = ctx == null
                        ? GboardRamblerScriptFixSettings.isBanglaDigitsEnabled()
                        : GboardRamblerScriptFixSettings.isBanglaDigitsEnabled(ctx);
                return bnDigits ? MODE_ALL_BANGLA_BN_DIGITS : MODE_ALL_BANGLA_ASCII_DIGITS;
            case MIXED_BN_EN:
                return MODE_MIXED_BN_EN;
            case ENGLISH_LATIN:
            case UNSET:
            default:
                return MODE_BYPASS;
        }
    }

    public static boolean isModelLoaded() {
        return nativeHandle != 0L;
    }

    /**
     * Attempts on-device neural Bangla / Mixed post-processing for a voice commit.
     *
     * @return validated neural text on success, or {@code null} to fail closed into the heuristic
     *         {@link GboardRamblerScriptFix#processVoice(String)} fallback.
     */
    public static String tryProcessVoice(Context ctx, String text) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        try {
            boolean scriptEnabled = ctx == null
                    ? GboardRamblerScriptFixSettings.isEnabled()
                    : GboardRamblerScriptFixSettings.isEnabled(ctx);
            boolean neuralEnabled = ctx == null
                    ? GboardRamblerScriptFixSettings.isNeuralEnabled()
                    : GboardRamblerScriptFixSettings.isNeuralEnabled(ctx);
            if (!scriptEnabled || !neuralEnabled) {
                return null;
            }

            final int mode = resolveMode(ctx);
            if (mode == MODE_BYPASS) {
                return null;
            }

            cancelScheduledIdleUnload();

            final String modelPath = resolveVerifiedModelPath(ctx);
            if (modelPath == null) {
                // Zero-config: quietly kick off Wi-Fi auto-download if not yet installed.
                if (ctx != null) {
                    RamblerNeuralModelManager.ensureAutoDownloadAsync(ctx);
                }
                return null;
            }

            if (isCachedInitFailure(modelPath)) {
                return null;
            }

            // Preserve leading/trailing whitespace around core dictated span.
            int firstNonWs = 0;
            int len = text.length();
            while (firstNonWs < len && Character.isWhitespace(text.charAt(firstNonWs))) {
                firstNonWs++;
            }
            int lastNonWs = len;
            while (lastNonWs > firstNonWs && Character.isWhitespace(text.charAt(lastNonWs - 1))) {
                lastNonWs--;
            }
            String leadingWs = text.substring(0, firstNonWs);
            String core = text.substring(firstNonWs, lastNonWs);
            String trailingWs = text.substring(lastNonWs);

            // Fail closed if raw text already contains sentinel marker prefix to avoid collision.
            if (core.isEmpty() || core.contains("__P")) {
                return null;
            }

            final List<MaskedClause> clauses = prepareMaskedClauses(core);
            if (clauses == null || clauses.isEmpty()) {
                return null;
            }
            for (MaskedClause clause : clauses) {
                if (clause.maskedText.getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_UTF8_BYTES) {
                    return null;
                }
            }

            final InferenceBackend activeBackend = activeBackend();
            if (!INFER_BUSY.compareAndSet(false, true)) {
                // Previous inference still unwinding; fail closed without stalling UI commit.
                return null;
            }

            final Context appCtx = appContextOrSelf(ctx);
            final int timeoutMs = Math.max(50, inferTimeoutMs);
            final long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            final AtomicInteger taskState = new AtomicInteger(TASK_PENDING);

            Future<String> future;
            try {
                ExecutorService exec = ensureInferExecutor();
                future = exec.submit(() -> {
                    if (!taskState.compareAndSet(TASK_PENDING, TASK_RUNNING)) {
                        // Caller timed out/cancelled before this task began; caller released INFER_BUSY.
                        return null;
                    }
                    try {
                        long handle = ensureHandleInitializedOnWorker(appCtx, modelPath, activeBackend);
                        if (handle == 0L) {
                            return null;
                        }
                        StringBuilder combined = new StringBuilder(core.length() + 32);
                        for (int i = 0; i < clauses.size(); i++) {
                            MaskedClause clause = clauses.get(i);
                            long remMs = TimeUnit.NANOSECONDS.toMillis(
                                    deadlineNanos - System.nanoTime());
                            if (remMs <= 10L) {
                                return null;
                            }
                            byte[] inputUtf8 = clause.maskedText.getBytes(StandardCharsets.UTF_8);
                            if (inputUtf8.length == 0 || inputUtf8.length > MAX_INPUT_UTF8_BYTES) {
                                return null;
                            }
                            byte[] outBytes = activeBackend.infer(
                                    handle,
                                    mode,
                                    inputUtf8,
                                    (int) Math.min(Integer.MAX_VALUE, remMs));
                            String rawOut = decodeNativeUtf8(outBytes);
                            if (isDegenerateOutput(clause.maskedText, rawOut)) {
                                return null;
                            }
                            String unmasked = unmaskStrict(rawOut, clause.spans);
                            if (unmasked == null) {
                                return null;
                            }
                            combined.append(clause.leadingWs);
                            combined.append(unmasked);
                            combined.append(clause.separatorAfter);
                        }
                        return leadingWs + combined.toString() + trailingWs;
                    } catch (Throwable err) {
                        logWarningSafely("Neural Bangla worker inference failed", err);
                        return null;
                    } finally {
                        INFER_BUSY.set(false);
                    }
                });
            } catch (Throwable submitErr) {
                INFER_BUSY.set(false);
                return null;
            }

            try {
                return future.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeout) {
                releaseOrCancelTask(taskState, future, activeBackend);
                return null;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                releaseOrCancelTask(taskState, future, activeBackend);
                return null;
            } catch (Throwable err) {
                releaseOrCancelTask(taskState, future, activeBackend);
                return null;
            }
        } catch (Throwable err) {
            logWarningSafely("tryProcessVoice failed; falling back", err);
            return null;
        }
    }

    /**
     * Lifecycle hook called on {@code AgenticDictationExtension.onActivateInternal}. Cancels any
     * pending idle unload and quietly triggers Wi-Fi background model download if needed.
     */
    public static void onExtensionActivate(Context ctx) {
        try {
            cancelScheduledIdleUnload();
            if (ctx != null) {
                RamblerNeuralModelManager.ensureAutoDownloadAsync(ctx);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Lifecycle hook called when voice dictation starts: cancels idle unload, ensures zero-config
     * background download on Wi-Fi, and lazily preloads the GGUF model asynchronously when an
     * eligible Bangla keyboard mode is active.
     */
    public static void onVoiceStart(Context ctx) {
        try {
            cancelScheduledIdleUnload();
            boolean scriptEnabled = ctx == null
                    ? GboardRamblerScriptFixSettings.isEnabled()
                    : GboardRamblerScriptFixSettings.isEnabled(ctx);
            boolean neuralEnabled = ctx == null
                    ? GboardRamblerScriptFixSettings.isNeuralEnabled()
                    : GboardRamblerScriptFixSettings.isNeuralEnabled(ctx);
            if (!scriptEnabled || !neuralEnabled) {
                return;
            }
            if (ctx != null) {
                RamblerNeuralModelManager.ensureAutoDownloadAsync(ctx);
            }
            if (resolveMode(ctx) == MODE_BYPASS) {
                return;
            }
            final String modelPath = resolveVerifiedModelPath(ctx);
            if (modelPath == null || isCachedInitFailure(modelPath)) {
                return;
            }
            if (nativeHandle != 0L && modelPath.equals(loadedModelPath)) {
                return;
            }
            if (!PRELOAD_QUEUED.compareAndSet(false, true)) {
                return;
            }
            final Context appCtx = appContextOrSelf(ctx);
            final InferenceBackend activeBackend = activeBackend();
            try {
                ensureInferExecutor().execute(() -> {
                    try {
                        ensureHandleInitializedOnWorker(appCtx, modelPath, activeBackend);
                    } catch (Throwable ignored) {
                    } finally {
                        PRELOAD_QUEUED.set(false);
                    }
                });
            } catch (Throwable ignored) {
                PRELOAD_QUEUED.set(false);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Lifecycle hook called when the input view finishes or window hides: schedules a debounced
     * 45-second idle unload to reclaim native RAM when the keyboard is not in use.
     */
    public static void onInputViewFinished() {
        try {
            if (nativeHandle == 0L && !PRELOAD_QUEUED.get()) {
                return;
            }
            long delay = Math.max(10L, idleUnloadDelayMs);
            synchronized (IDLE_LOCK) {
                if (pendingIdleUnload != null) {
                    pendingIdleUnload.cancel(false);
                }
                pendingIdleUnload = ensureIdleScheduler().schedule(() -> {
                    try {
                        submitUnloadAsync(activeBackend());
                    } catch (Throwable ignored) {
                    }
                }, delay, TimeUnit.MILLISECONDS);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Alias for {@link #onInputViewFinished()} invoked from {@code onWindowHidden}. */
    public static void onWindowHidden() {
        onInputViewFinished();
    }

    /**
     * Lifecycle hook called on low-memory trim, IME destroy, or user disabling/clearing the model:
     * cancels any pending timer/inference and immediately queues native handle release.
     */
    public static void onLowMemoryOrDestroy() {
        try {
            cancelScheduledIdleUnload();
            InferenceBackend activeBackend = activeBackend();
            cancelActiveInference(activeBackend);
            submitUnloadAsync(activeBackend);
        } catch (Throwable ignored) {
        }
    }

    private static void cancelScheduledIdleUnload() {
        synchronized (IDLE_LOCK) {
            if (pendingIdleUnload != null) {
                pendingIdleUnload.cancel(false);
                pendingIdleUnload = null;
            }
        }
    }

    private static void releaseOrCancelTask(
            AtomicInteger taskState,
            Future<?> future,
            InferenceBackend activeBackend) {
        if (taskState.compareAndSet(TASK_PENDING, TASK_CANCELLED_BEFORE_START)) {
            // Task had not started yet: cancel before execution and release INFER_BUSY here so it
            // can never remain permanently locked out.
            try {
                future.cancel(true);
            } finally {
                INFER_BUSY.set(false);
            }
        } else {
            // Worker already owns INFER_BUSY and will release it in its finally block.
            cancelActiveInference(activeBackend);
            future.cancel(false);
        }
    }

    private static void submitUnloadAsync(InferenceBackend backend) {
        if (nativeHandle == 0L && !PRELOAD_QUEUED.get() && !INFER_BUSY.get()) {
            return;
        }
        try {
            ensureInferExecutor().execute(() -> unloadOnWorker(backend));
        } catch (Throwable ignored) {
        }
    }

    private static void cancelActiveInference(InferenceBackend backend) {
        synchronized (CANCEL_LOCK) {
            long handle = nativeHandle;
            if (handle != 0L) {
                try {
                    backend.cancel(handle);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static long ensureHandleInitializedOnWorker(
            Context appCtx,
            String modelPath,
            InferenceBackend backend) {
        if (nativeHandle != 0L && modelPath.equals(loadedModelPath)) {
            return nativeHandle;
        }
        if (nativeHandle != 0L) {
            unloadOnWorker(backend);
        }
        if (!backend.ensureLibraryLoaded(appCtx)) {
            return 0L;
        }
        int threads = resolveThreadCount();
        long handle = backend.init(modelPath, threads);
        if (handle == 0L) {
            markInitFailure(modelPath);
            return 0L;
        }
        synchronized (CANCEL_LOCK) {
            nativeHandle = handle;
            loadedModelPath = modelPath;
        }
        failedInitModelPath = null;
        failedInitModelMtime = 0L;
        failedInitAtNanos = 0L;
        return handle;
    }

    private static void unloadOnWorker(InferenceBackend backend) {
        long toFree;
        synchronized (CANCEL_LOCK) {
            toFree = nativeHandle;
            nativeHandle = 0L;
            loadedModelPath = null;
        }
        if (toFree != 0L) {
            try {
                backend.free(toFree);
            } catch (Throwable ignored) {
            }
        }
    }

    private static String resolveVerifiedModelPath(Context ctx) {
        String override = modelPathOverrideForTesting;
        if (override != null) {
            return override.isEmpty() ? null : override;
        }
        File verified = RamblerNeuralModelManager.getVerifiedModelFile(ctx);
        return verified == null ? null : verified.getAbsolutePath();
    }

    private static boolean isCachedInitFailure(String modelPath) {
        String failed = failedInitModelPath;
        if (failed == null || !failed.equals(modelPath)) {
            return false;
        }
        long currentMtime = new File(modelPath).lastModified();
        if (currentMtime != failedInitModelMtime) {
            return false;
        }
        long failedAt = failedInitAtNanos;
        if (failedAt == 0L) {
            return false;
        }
        long cooldownMs = Math.max(0L, initRetryCooldownMs);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - failedAt);
        return elapsedMs >= 0L && elapsedMs < cooldownMs;
    }

    private static void markInitFailure(String modelPath) {
        failedInitModelPath = modelPath;
        failedInitModelMtime = new File(modelPath).lastModified();
        failedInitAtNanos = System.nanoTime();
    }

    /**
     * Decodes raw UTF-8 output bytes from {@code nativeInfer} without relying on JNI
     * {@code NewStringUTF} (which aborts ART on 4-byte UTF-8 emoji sequences), stripping any
     * replacement ({@code U+FFFD}) or stray control artifacts cleanly while preserving ZWJ/ZWNJ.
     */
    static String decodeNativeUtf8(byte[] outBytes) {
        if (outBytes == null || outBytes.length == 0) {
            return null;
        }
        String decoded = new String(outBytes, StandardCharsets.UTF_8);
        StringBuilder cleaned = new StringBuilder(decoded.length());
        for (int i = 0; i < decoded.length(); i++) {
            char c = decoded.charAt(i);
            if (c == '\uFFFD'
                    || c == '\u007F'
                    || (c < 0x20 && c != '\n' && c != '\r' && c != '\t')
                    || (c >= 0x80 && c <= 0x9F)) {
                continue;
            }
            cleaned.append(c);
        }
        return cleaned.length() == 0 ? null : cleaned.toString();
    }

    // -------------------------------------------------------------------------
    // Fail-closed protected-span masking (__P0__..__P2__) & strict 1-to-1 unmask
    // -------------------------------------------------------------------------

    /**
     * Splits into clauses only if total protected spans exceed {@value #MAX_SPANS_PER_CLAUSE},
     * masking each clause with {@code __P0__..__P2__}. Returns {@code null} (fail-closed) if any
     * single clause has more than 3 protected spans or exceeds {@value #MAX_CLAUSES} clauses.
     */
    static List<MaskedClause> prepareMaskedClauses(String core) {
        if (core == null || core.isEmpty() || core.contains("__P")) {
            return null;
        }
        List<SpanInterval> allSpans = findProtectedSpans(core);
        if (allSpans.size() <= MAX_SPANS_PER_CLAUSE) {
            int[] bounds = trimBounds(core);
            if (bounds[0] >= bounds[1]) {
                return null;
            }
            String lead = core.substring(0, bounds[0]);
            String trimmed = core.substring(bounds[0], bounds[1]);
            String trail = core.substring(bounds[1]);
            List<SpanInterval> trimmedSpans = findProtectedSpans(trimmed);
            return Collections.singletonList(maskSingleClause(lead, trimmed, trimmedSpans, trail));
        }

        // Split on sentence/newline boundaries strictly outside protected spans, preserving all
        // leading/trailing whitespace and punctuation separators verbatim.
        List<MaskedClause> clauses = new ArrayList<MaskedClause>(MAX_CLAUSES);
        StringBuilder pendingPrefix = new StringBuilder();
        Matcher boundary = CLAUSE_BOUNDARY.matcher(core);
        int clauseStart = 0;
        while (boundary.find()) {
            int boundaryEnd = boundary.end();
            // Keep punctuation with the clause; separate trailing whitespace/newline.
            int splitPoint = boundary.start();
            while (splitPoint < boundaryEnd && !Character.isWhitespace(core.charAt(splitPoint))) {
                splitPoint++;
            }
            if (isInsideAnySpan(splitPoint, allSpans) || isInsideAnySpan(boundary.start(), allSpans)) {
                continue;
            }
            String piece = core.substring(clauseStart, splitPoint);
            String sep = core.substring(splitPoint, boundaryEnd);
            int[] bounds = trimBounds(piece);
            String pieceCore = bounds[0] < bounds[1] ? piece.substring(bounds[0], bounds[1]) : "";
            if (pieceCore.isEmpty() || isOnlySeparatorPunctuation(pieceCore)) {
                String rawGap = piece + sep;
                if (clauses.isEmpty()) {
                    pendingPrefix.append(rawGap);
                } else {
                    int lastIdx = clauses.size() - 1;
                    clauses.set(lastIdx, clauses.get(lastIdx).withAppendedSeparator(rawGap));
                }
            } else {
                if (clauses.size() >= MAX_CLAUSES) {
                    return null;
                }
                List<SpanInterval> pieceSpans = findProtectedSpans(pieceCore);
                if (pieceSpans.size() > MAX_SPANS_PER_CLAUSE) {
                    return null;
                }
                String lead = pendingPrefix.toString() + piece.substring(0, bounds[0]);
                pendingPrefix.setLength(0);
                String trail = piece.substring(bounds[1]) + sep;
                clauses.add(maskSingleClause(lead, pieceCore, pieceSpans, trail));
            }
            clauseStart = boundaryEnd;
        }

        if (clauseStart < core.length()) {
            String tail = core.substring(clauseStart);
            int[] bounds = trimBounds(tail);
            String tailCore = bounds[0] < bounds[1] ? tail.substring(bounds[0], bounds[1]) : "";
            if (tailCore.isEmpty() || isOnlySeparatorPunctuation(tailCore)) {
                if (clauses.isEmpty()) {
                    return null;
                }
                int lastIdx = clauses.size() - 1;
                clauses.set(lastIdx, clauses.get(lastIdx).withAppendedSeparator(tail));
            } else {
                if (clauses.size() >= MAX_CLAUSES) {
                    return null;
                }
                List<SpanInterval> tailSpans = findProtectedSpans(tailCore);
                if (tailSpans.size() > MAX_SPANS_PER_CLAUSE) {
                    return null;
                }
                String lead = pendingPrefix.toString() + tail.substring(0, bounds[0]);
                pendingPrefix.setLength(0);
                String trail = tail.substring(bounds[1]);
                clauses.add(maskSingleClause(lead, tailCore, tailSpans, trail));
            }
        }
        return clauses.isEmpty() ? null : clauses;
    }

    private static int[] trimBounds(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && Character.isWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && Character.isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return new int[] { start, end };
    }

    private static boolean isOnlySeparatorPunctuation(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c) && c != '.' && c != '!' && c != '?' && c != '\u0964') {
                return false;
            }
        }
        return true;
    }

    static MaskedClause maskSingleClause(
            String leadingWs,
            String text,
            List<SpanInterval> spans,
            String separatorAfter) {
        if (spans.isEmpty()) {
            return new MaskedClause(leadingWs, text, Collections.<String>emptyList(), separatorAfter);
        }
        StringBuilder sb = new StringBuilder(text.length());
        List<String> captured = new ArrayList<String>(spans.size());
        int cursor = 0;
        for (int i = 0; i < spans.size(); i++) {
            SpanInterval span = spans.get(i);
            sb.append(text, cursor, span.start);
            sb.append("__P").append(i).append("__");
            captured.add(text.substring(span.start, span.end));
            cursor = span.end;
        }
        sb.append(text, cursor, text.length());
        return new MaskedClause(leadingWs, sb.toString(), captured, separatorAfter);
    }

    /**
     * Left-to-right non-overlapping protected span finder covering inline backticks, emails, URLs,
     * {@code #hashtags}, {@code @handles}, and emoji / ZWJ grapheme clusters (without falsely
     * matching Bengali ZWJ sequences).
     */
    static List<SpanInterval> findProtectedSpans(String text) {
        if (text == null || text.isEmpty()) {
            return Collections.emptyList();
        }
        List<SpanInterval> candidates = new ArrayList<SpanInterval>();
        collectPatternSpans(candidates, BACKTICK_SPAN, text, false);
        collectPatternSpans(candidates, SCHEME_URL_SPAN, text, true);
        collectPatternSpans(candidates, WWW_URL_SPAN, text, true);
        collectPatternSpans(candidates, EMAIL_SPAN, text, false);
        collectPatternSpans(candidates, BARE_DOMAIN_SPAN, text, true);
        collectPatternSpans(candidates, HASHTAG_SPAN, text, false);
        collectPatternSpans(candidates, HANDLE_SPAN, text, false);
        collectEmojiSpans(candidates, text);

        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }

        Collections.sort(candidates, new Comparator<SpanInterval>() {
            @Override
            public int compare(SpanInterval a, SpanInterval b) {
                int cmp = Integer.compare(a.start, b.start);
                if (cmp != 0) {
                    return cmp;
                }
                return Integer.compare(b.end, a.end); // longest match wins at same start
            }
        });

        List<SpanInterval> merged = new ArrayList<SpanInterval>(candidates.size());
        int prevEnd = -1;
        for (SpanInterval candidate : candidates) {
            if (candidate.start >= prevEnd && candidate.end > candidate.start) {
                merged.add(candidate);
                prevEnd = candidate.end;
            }
        }
        return merged;
    }

    private static void collectPatternSpans(
            List<SpanInterval> out,
            Pattern pattern,
            String text,
            boolean trimUrlTrailingPunct) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            int start = m.start();
            int end = m.end();
            if (trimUrlTrailingPunct) {
                end = trimTrailingUrlPunctuation(text, start, end);
            }
            if (end > start) {
                out.add(new SpanInterval(start, end));
            }
        }
    }

    private static int trimTrailingUrlPunctuation(String text, int start, int end) {
        int cur = end;
        while (cur > start) {
            char c = text.charAt(cur - 1);
            if (c == '.' || c == ',' || c == ';' || c == ':' || c == '!' || c == '?'
                    || c == '\u0964' || c == '"' || c == '\'' || c == '\u2019' || c == '\u201d') {
                cur--;
            } else if ((c == ')' && !hasBalancedChar(text, start, cur, '(', ')'))
                    || (c == ']' && !hasBalancedChar(text, start, cur, '[', ']'))
                    || (c == '}' && !hasBalancedChar(text, start, cur, '{', '}'))) {
                cur--;
            } else {
                break;
            }
        }
        return cur;
    }

    private static boolean hasBalancedChar(String text, int start, int end, char open, char close) {
        int depth = 0;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
            }
        }
        return depth >= 0;
    }

    private static void collectEmojiSpans(List<SpanInterval> out, String text) {
        int len = text.length();
        int i = 0;
        while (i < len) {
            int end = findEmojiClusterEnd(text, i);
            if (end > i) {
                out.add(new SpanInterval(i, end));
                i = end;
            } else {
                i += Character.charCount(text.codePointAt(i));
            }
        }
    }

    /**
     * Returns the exclusive UTF-16 end index if an emoji / ZWJ / flag / keycap grapheme cluster
     * begins at {@code start}, or {@code -1} otherwise. Never matches Bengali ZWJ clusters.
     */
    static int findEmojiClusterEnd(String text, int start) {
        int len = text.length();
        if (start >= len) {
            return -1;
        }
        int end = consumeSingleEmojiAtom(text, start);
        if (end <= start) {
            return -1;
        }
        while (end < len && text.charAt(end) == '\u200D') {
            int nextAtomEnd = consumeSingleEmojiAtom(text, end + 1);
            if (nextAtomEnd <= end + 1) {
                break;
            }
            end = nextAtomEnd;
        }
        return end;
    }

    private static int consumeSingleEmojiAtom(String text, int pos) {
        int len = text.length();
        if (pos >= len) {
            return -1;
        }
        int cp = text.codePointAt(pos);
        int next = pos + Character.charCount(cp);

        // Keycap sequence: [0-9#*] + optional FE0F + 20E3
        if ((cp >= '0' && cp <= '9') || cp == '#' || cp == '*') {
            int k = next;
            if (k < len && text.charAt(k) == '\uFE0F') {
                k++;
            }
            if (k < len && text.charAt(k) == '\u20E3') {
                return k + 1;
            }
            return -1;
        }

        // Regional indicator flag pair (e.g. Bangladesh flag U+1F1E7 U+1F1E9)
        if (isRegionalIndicator(cp)) {
            if (next < len) {
                int cp2 = text.codePointAt(next);
                if (isRegionalIndicator(cp2)) {
                    return next + Character.charCount(cp2);
                }
            }
            return next;
        }

        if (!isEmojiBase(cp)) {
            return -1;
        }

        // Consume optional variation selector, skin tone modifier, combining keycap, or tag subtags.
        while (next < len) {
            int mod = text.codePointAt(next);
            if (mod == 0xFE0F || mod == 0xFE0E || isSkinToneModifier(mod)
                    || mod == 0x20E3 || isTagChar(mod)) {
                next += Character.charCount(mod);
            } else {
                break;
            }
        }
        return next;
    }

    private static boolean isRegionalIndicator(int cp) {
        return cp >= 0x1F1E6 && cp <= 0x1F1FF;
    }

    private static boolean isSkinToneModifier(int cp) {
        return cp >= 0x1F3FB && cp <= 0x1F3FF;
    }

    private static boolean isTagChar(int cp) {
        return cp >= 0xE0020 && cp <= 0xE007F;
    }

    private static boolean isEmojiBase(int cp) {
        if (cp >= 0x1F000 && cp <= 0x1FAFF) {
            return true;
        }
        if (cp >= 0x2600 && cp <= 0x27BF) {
            return true;
        }
        if (cp >= 0x231A && cp <= 0x23FA) {
            return true;
        }
        return cp == 0x203C || cp == 0x2049
                || cp == 0x2122 || cp == 0x2139
                || (cp >= 0x2194 && cp <= 0x21AA)
                || cp == 0x25AA || cp == 0x25AB
                || cp == 0x25B6 || cp == 0x25C0
                || (cp >= 0x25FB && cp <= 0x25FE)
                || cp == 0x2B05 || cp == 0x2B06 || cp == 0x2B07
                || cp == 0x2B1B || cp == 0x2B1C
                || cp == 0x2B50 || cp == 0x2B55
                || cp == 0x3030 || cp == 0x303D
                || cp == 0x3297 || cp == 0x3299;
    }

    private static boolean isInsideAnySpan(int index, List<SpanInterval> spans) {
        for (SpanInterval span : spans) {
            if (index > span.start && index < span.end) {
                return true;
            }
        }
        return false;
    }

    /**
     * Strict 1-to-1 ordered sentinel restoration ({@code __P0__..__P(n-1)__} in exact order).
     * Returns {@code null} if any expected sentinel is missing, duplicated, swapped, zero-padded
     * ({@code __P00__}), out of range, if any malformed {@code __P} residue appears, or if the
     * model leaked prompt/chat control tags or empty text.
     */
    static String unmaskStrict(String modelOutput, List<String> spans) {
        if (modelOutput == null) {
            return null;
        }
        String trimmed = modelOutput.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (containsControlOrPromptTag(trimmed)) {
            return null;
        }
        int expectedCount = spans == null ? 0 : spans.size();
        if (expectedCount == 0) {
            return trimmed.contains("__P") ? null : trimmed;
        }

        int expectedIdx = 0;
        Matcher matcher = SENTINEL_TOKEN.matcher(trimmed);
        StringBuilder rebuilt = new StringBuilder(trimmed.length() + 32);
        int lastEnd = 0;
        while (matcher.find()) {
            String between = trimmed.substring(lastEnd, matcher.start());
            if (between.contains("__P")) {
                return null;
            }
            int idx = matcher.group(1).charAt(0) - '0';
            if (idx != expectedIdx || idx >= expectedCount) {
                return null;
            }
            rebuilt.append(between);
            rebuilt.append(spans.get(idx));
            lastEnd = matcher.end();
            expectedIdx++;
        }
        String tail = trimmed.substring(lastEnd);
        if (tail.contains("__P")) {
            return null;
        }
        if (expectedIdx != expectedCount) {
            return null;
        }
        rebuilt.append(tail);
        return rebuilt.toString();
    }

    static boolean containsControlOrPromptTag(String text) {
        if (text == null) {
            return false;
        }
        return text.contains("[BN0]")
                || text.contains("[BN1]")
                || text.contains("[BN2]")
                || text.contains("<start_of_turn>")
                || text.contains("<end_of_turn>")
                || text.contains("<bos>")
                || text.contains("<eos>");
    }

    static boolean isDegenerateOutput(String maskedInput, String rawModelOutput) {
        if (rawModelOutput == null || rawModelOutput.trim().isEmpty()) {
            return true;
        }
        String trimmedOut = rawModelOutput.trim();
        if (containsControlOrPromptTag(trimmedOut)) {
            return true;
        }
        String trimmedIn = maskedInput == null ? "" : maskedInput.trim();
        int maxAllowedLen = Math.max(256, trimmedIn.length() * 4);
        if (trimmedOut.length() > maxAllowedLen) {
            return true;
        }
        int inputNonWs = countNonWhitespaceChars(trimmedIn);
        if (inputNonWs >= 12) {
            int outNonWs = countNonWhitespaceChars(trimmedOut);
            if (trimmedOut.length() * 100 < trimmedIn.length() * 35
                    || outNonWs * 100 < inputNonWs * 35) {
                return true;
            }
        }
        return false;
    }

    private static int countNonWhitespaceChars(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                count++;
            }
        }
        return count;
    }

    // -------------------------------------------------------------------------
    // Executors & testing seams
    // -------------------------------------------------------------------------

    private static ExecutorService ensureInferExecutor() {
        synchronized (EXEC_LOCK) {
            if (inferExecutor == null || inferExecutor.isShutdown()) {
                inferExecutor = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "rambler-neural-infer");
                    t.setDaemon(true);
                    t.setPriority(Thread.NORM_PRIORITY);
                    return t;
                });
            }
            return inferExecutor;
        }
    }

    private static ScheduledExecutorService ensureIdleScheduler() {
        synchronized (EXEC_LOCK) {
            if (idleScheduler == null || idleScheduler.isShutdown()) {
                idleScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "rambler-neural-idle");
                    t.setDaemon(true);
                    t.setPriority(Thread.MIN_PRIORITY);
                    return t;
                });
            }
            return idleScheduler;
        }
    }

    private static InferenceBackend activeBackend() {
        InferenceBackend override = backendOverrideForTesting;
        return override != null ? override : JNI_BACKEND;
    }

    private static Context appContextOrSelf(Context ctx) {
        if (ctx == null) {
            return null;
        }
        try {
            Context app = ctx.getApplicationContext();
            return app != null ? app : ctx;
        } catch (Throwable ignored) {
            return ctx;
        }
    }

    private static void logWarningSafely(String message, Throwable throwable) {
        try {
            Log.w(TAG, message, throwable);
        } catch (Throwable ignored) {
        }
    }

    static void setBackendForTesting(InferenceBackend backend) {
        backendOverrideForTesting = backend;
    }

    static void setModelPathOverrideForTesting(String modelPath) {
        modelPathOverrideForTesting = modelPath;
    }

    static void setTimeoutMsForTesting(int timeoutMs) {
        inferTimeoutMs = timeoutMs;
    }

    static void setIdleUnloadDelayMsForTesting(long delayMs) {
        idleUnloadDelayMs = delayMs;
    }

    static void setInitRetryCooldownMsForTesting(long cooldownMs) {
        initRetryCooldownMs = cooldownMs;
    }

    static boolean isInferBusyForTesting() {
        return INFER_BUSY.get();
    }

    static void resetForTesting() {
        cancelScheduledIdleUnload();
        InferenceBackend prevBackend = activeBackend();
        cancelActiveInference(prevBackend);

        ExecutorService oldInfer;
        ScheduledExecutorService oldIdle;
        synchronized (EXEC_LOCK) {
            oldInfer = inferExecutor;
            inferExecutor = null;
            oldIdle = idleScheduler;
            idleScheduler = null;
        }
        if (oldIdle != null) {
            oldIdle.shutdownNow();
        }
        if (oldInfer != null) {
            try {
                Future<?> unloadFuture = oldInfer.submit(() -> unloadOnWorker(prevBackend));
                oldInfer.shutdown();
                unloadFuture.get(2, TimeUnit.SECONDS);
            } catch (Throwable ignored) {
                oldInfer.shutdownNow();
            }
            try {
                oldInfer.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            if (oldInfer.isTerminated() && nativeHandle != 0L) {
                unloadOnWorker(prevBackend);
            }
        } else if (nativeHandle != 0L) {
            unloadOnWorker(prevBackend);
        }

        INFER_BUSY.set(false);
        PRELOAD_QUEUED.set(false);
        backendOverrideForTesting = null;
        modelPathOverrideForTesting = null;
        inferTimeoutMs = DEFAULT_INFER_TIMEOUT_MS;
        idleUnloadDelayMs = DEFAULT_IDLE_UNLOAD_DELAY_MS;
        initRetryCooldownMs = DEFAULT_INIT_RETRY_COOLDOWN_MS;
        failedInitModelPath = null;
        failedInitModelMtime = 0L;
        failedInitAtNanos = 0L;
    }
}

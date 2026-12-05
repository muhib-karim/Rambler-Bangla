/*
 * Zero-config resumable background GGUF model manager for Rambler Neural Bangla.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package com.akshaykadam.pixelboard.extension.rambler;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Manages automatic background download, resumable HTTP Range transfer, GGUF magic + SHA-256
 * verification, and atomic local staging of {@code rambler-gemma3-270m.gguf}.
 *
 * <p>Zero-config &amp; fail-closed security contract:
 * <ul>
 *   <li>Requires NO API keys and NO manual configuration from the user.</li>
 *   <li>Strictly allowlists HTTPS hosts:
 *       {@code github.com/muhib-karim/Rambler-Bangla/releases/download/},
 *       {@code objects.githubusercontent.com}, and
 *       {@code release-assets.githubusercontent.com} (checked on every redirect hop).</li>
 *   <li>If {@link #MODEL_EXPECTED_SHA256} is a placeholder or blank, treats the release as not yet
 *       published and fails closed cleanly without throwing or making network requests.</li>
 *   <li>Verifies GGUF magic bytes ({@code GGUF}) and full streaming SHA-256 before atomic rename.</li>
 * </ul>
 */
public final class RamblerNeuralModelManager {
    private static final String TAG = "RamblerNeuralModel";

    public static final String MODEL_DIR_NAME = "rambler-neural";
    public static final String MODEL_FILENAME = "rambler-gemma3-270m.gguf";
    public static final String MODEL_RELEASE_TAG = "neural-v1";
    public static final String MODEL_RELEASE_URL =
            "https://github.com/muhib-karim/Rambler-Bangla/releases/download/"
                    + MODEL_RELEASE_TAG + "/" + MODEL_FILENAME;
    /**
     * Expected SHA-256 hex digest for the published {@code rambler-gemma3-270m.gguf} release asset
     * ({@code neural-v1}, imatrix {@code Q5_K_M} with {@code Q8_0} token embeddings, 247.98 MiB).
     * If overridden to a placeholder or blank string, downloads are safely treated as not yet
     * published and the engine fails closed to the built-in heuristic pipeline.
     */
    public static final String MODEL_EXPECTED_SHA256 =
            "caddd4f843f0c7c9292d25b8dfd0fb976334383e4e8172c42e0603569f894e6f";

    private static final String ALLOWED_GITHUB_HOST = "github.com";
    private static final String ALLOWED_GITHUB_RELEASE_PREFIX =
            "/muhib-karim/Rambler-Bangla/releases/download/";
    private static final String ALLOWED_OBJECTS_HOST = "objects.githubusercontent.com";
    private static final String ALLOWED_RELEASE_ASSETS_HOST = "release-assets.githubusercontent.com";

    private static final String PART_SUFFIX = ".part";
    private static final String META_SUFFIX = ".meta";
    private static final String SHA_STAMP_SUFFIX = ".sha256";

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int MAX_REDIRECTS = 5;
    private static final int MIN_GGUF_HEADER_BYTES = 24;
    private static final long MAX_MODEL_BYTES = 512L * 1024L * 1024L;
    private static final long AUTO_RETRY_BACKOFF_MS = 15L * 60L * 1000L;

    public interface StatusListener {
        void onStatusChanged(String statusText, int percent);
    }

    static final class ContentRange {
        final long start;
        final long end;
        final long total;

        ContentRange(long start, long end, long total) {
            this.start = start;
            this.end = end;
            this.total = total;
        }
    }

    private static final Object FILE_OP_LOCK = new Object();
    private static final AtomicBoolean DOWNLOAD_IN_PROGRESS = new AtomicBoolean(false);
    private static final AtomicBoolean CANCEL_REQUESTED = new AtomicBoolean(false);
    private static final AtomicBoolean VERIFY_IN_PROGRESS = new AtomicBoolean(false);
    private static final AtomicLong CLEAR_GENERATION = new AtomicLong(0L);
    private static final AtomicReference<HttpURLConnection> ACTIVE_CONNECTION =
            new AtomicReference<HttpURLConnection>();
    private static final CopyOnWriteArraySet<StatusListener> LISTENERS =
            new CopyOnWriteArraySet<StatusListener>();

    private static volatile String activeReleaseUrl = MODEL_RELEASE_URL;
    private static volatile String activeExpectedSha256 = MODEL_EXPECTED_SHA256;
    private static volatile Boolean unmeteredNetworkOverrideForTesting;
    private static volatile Boolean payloadPackagedOverrideForTesting;

    private static volatile int downloadPercent;
    private static volatile long downloadedBytes;
    private static volatile long totalBytes;
    private static volatile boolean waitingForWifi;
    private static volatile String lastError;
    private static volatile long lastAutoFailureMs;
    private static volatile String lastVerifiedFailureKey;

    private RamblerNeuralModelManager() {
    }

    public static void addStatusListener(StatusListener listener) {
        if (listener != null) {
            LISTENERS.add(listener);
        }
    }

    public static void removeStatusListener(StatusListener listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    /**
     * Returns {@code true} only when a valid 64-hex SHA-256 digest is pinned AND the configured
     * release URL passes the strict HTTPS allowlist.
     */
    public static boolean isModelPublished() {
        String sha = activeExpectedSha256;
        String url = activeReleaseUrl;
        return RamblerNeuralLibraryLoader.isValidSha256Hex(sha) && isAllowedModelUrl(url);
    }

    public static String getActiveReleaseUrl() {
        return activeReleaseUrl;
    }

    public static String getActiveExpectedSha256() {
        return activeExpectedSha256;
    }

    /**
     * Strictly allowlists HTTPS URLs to the official {@code muhib-karim/Rambler-Bangla} GitHub
     * Releases download path and GitHub's official release asset CDN hosts.
     */
    public static boolean isAllowedModelUrl(String rawUrl) {
        if (rawUrl == null) {
            return false;
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()
                || trimmed.indexOf('\n') >= 0
                || trimmed.indexOf('\r') >= 0
                || trimmed.indexOf(' ') >= 0
                || trimmed.indexOf('\\') >= 0) {
            return false;
        }
        try {
            URI rawUri = new URI(trimmed);
            URI normalizedUri = rawUri.normalize();
            URL url = new URL(trimmed);

            if (!"https".equalsIgnoreCase(url.getProtocol())
                    || !"https".equalsIgnoreCase(normalizedUri.getScheme())) {
                return false;
            }
            if (url.getUserInfo() != null
                    || rawUri.getRawUserInfo() != null
                    || normalizedUri.getRawUserInfo() != null) {
                return false;
            }
            int uriPort = normalizedUri.getPort();
            int urlPort = url.getPort();
            if ((uriPort != -1 && uriPort != 443) || (urlPort != -1 && urlPort != 443)) {
                return false;
            }
            String host = url.getHost();
            String uriHost = normalizedUri.getHost();
            if (host == null || uriHost == null || !host.equalsIgnoreCase(uriHost)) {
                return false;
            }
            String hostLower = host.toLowerCase(Locale.US);

            // Inspect raw and normalized decoded PATH ONLY (separate from signed query strings).
            String rawPath = rawUri.getRawPath();
            String decodedPath = normalizedUri.getPath();
            if (rawPath == null || decodedPath == null || !decodedPath.startsWith("/")) {
                return false;
            }
            String rawPathLower = rawPath.toLowerCase(Locale.US);
            if (rawPathLower.contains("..")
                    || rawPathLower.contains("%2e")
                    || rawPathLower.contains("%2f")
                    || rawPathLower.contains("%5c")
                    || rawPath.indexOf('\\') >= 0) {
                return false;
            }
            String decodedPathLower = decodedPath.toLowerCase(Locale.US);
            if (decodedPath.contains("..")
                    || decodedPath.indexOf('\\') >= 0
                    || decodedPathLower.contains("%2e")
                    || decodedPathLower.contains("%2f")) {
                return false;
            }
            for (String segment : decodedPath.split("/")) {
                if (".".equals(segment) || "..".equals(segment)) {
                    return false;
                }
            }

            if (ALLOWED_GITHUB_HOST.equals(hostLower)) {
                return decodedPath.startsWith(ALLOWED_GITHUB_RELEASE_PREFIX)
                        && decodedPath.length() > ALLOWED_GITHUB_RELEASE_PREFIX.length();
            }
            if (ALLOWED_OBJECTS_HOST.equals(hostLower)
                    || ALLOWED_RELEASE_ASSETS_HOST.equals(hostLower)) {
                return decodedPath.length() > 1;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Checks whether the given 4+ byte buffer begins with the GGUF magic header ({@code GGUF}).
     */
    public static boolean hasValidGgufMagic(byte[] header) {
        return header != null
                && header.length >= 4
                && header[0] == 'G'
                && header[1] == 'G'
                && header[2] == 'U'
                && header[3] == 'F';
    }

    /**
     * Checks whether {@code file} exists, meets minimum GGUF header size (24 bytes), and begins
     * with ASCII {@code "GGUF"} magic bytes.
     */
    public static boolean hasValidGgufMagic(File file) {
        if (file == null || !file.isFile() || file.length() < MIN_GGUF_HEADER_BYTES) {
            return false;
        }
        byte[] header = new byte[4];
        try (InputStream in = new FileInputStream(file)) {
            int read = 0;
            while (read < 4) {
                int n = in.read(header, read, 4 - read);
                if (n < 0) {
                    return false;
                }
                read += n;
            }
            return hasValidGgufMagic(header);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static File getModelDirectory(Context ctx) {
        if (ctx == null) {
            return null;
        }
        try {
            Context app = ctx.getApplicationContext();
            Context base = app != null ? app : ctx;
            // Direct Boot: never touch CE getFilesDir() while user is locked.
            if (!RamblerNeuralLibraryLoader.isUserUnlocked(base)) {
                return null;
            }
            File filesDir = base.getFilesDir();
            if (filesDir == null) {
                return null;
            }
            return new File(filesDir, MODEL_DIR_NAME);
        } catch (Throwable ignored) {
            // Direct-Boot locked or unavailable context: fail closed.
            return null;
        }
    }

    public static File getModelFile(Context ctx) {
        File dir = getModelDirectory(ctx);
        return dir == null ? null : new File(dir, MODEL_FILENAME);
    }

    /**
     * Returns the verified on-disk {@code rambler-gemma3-270m.gguf} file in O(1) time without
     * computing SHA-256 on the caller/UI thread.
     *
     * <p>If a candidate GGUF file exists but its {@code .sha256} stamp is missing or stale,
     * returns {@code null} synchronously and triggers async background verification/stamp repair.</p>
     */
    public static File getVerifiedModelFile(Context ctx) {
        if (!isModelPublished()) {
            return null;
        }
        File dir = getModelDirectory(ctx);
        if (dir == null) {
            return null;
        }
        File target = new File(dir, MODEL_FILENAME);
        File stamp = new File(dir, MODEL_FILENAME + SHA_STAMP_SUFFIX);
        String expectedSha = activeExpectedSha256;
        if (hasValidStampFast(target, stamp, expectedSha)) {
            return target;
        }
        if (target.isFile() && hasValidGgufMagic(target) && target.length() <= MAX_MODEL_BYTES) {
            triggerAsyncStampVerification(ctx, target, stamp, expectedSha);
        }
        return null;
    }

    /**
     * Fast, non-blocking integrity check safe for UI/IME threads: validates GGUF header magic,
     * file size bounds, and matching {@code .sha256} stamp ({@code sha256:byteLength}).
     * Never hashes the full model file.
     */
    static boolean hasValidStampFast(File target, File stampFile, String expectedSha256) {
        if (target == null
                || !RamblerNeuralLibraryLoader.isValidSha256Hex(expectedSha256)
                || !hasValidGgufMagic(target)
                || target.length() > MAX_MODEL_BYTES) {
            return false;
        }
        String expectedStamp = expectedSha256.trim().toLowerCase(Locale.US) + ":" + target.length();
        String existingStamp = readSmallTextFile(stampFile);
        return expectedStamp.equals(existingStamp);
    }

    /**
     * Background-only full verification helper (checks fast stamp first, then streaming SHA-256).
     * Never call from UI thread.
     */
    static boolean verifyInstalledModel(File target, File stampFile, String expectedSha256) {
        if (hasValidStampFast(target, stampFile, expectedSha256)) {
            return true;
        }
        if (target == null
                || !RamblerNeuralLibraryLoader.isValidSha256Hex(expectedSha256)
                || !hasValidGgufMagic(target)
                || target.length() > MAX_MODEL_BYTES) {
            return false;
        }
        String expectedStamp = expectedSha256.trim().toLowerCase(Locale.US) + ":" + target.length();
        String actualSha = RamblerNeuralLibraryLoader.sha256(target);
        if (expectedSha256.trim().equalsIgnoreCase(actualSha)) {
            synchronized (FILE_OP_LOCK) {
                if (target.isFile()) {
                    writeSmallTextFile(stampFile, expectedStamp);
                }
            }
            return true;
        }
        return false;
    }

    private static void triggerAsyncStampVerification(
            Context ctx,
            File target,
            File stampFile,
            String expectedSha256) {
        final String key = target.length() + ":" + target.lastModified() + ":" + expectedSha256;
        if (key.equals(lastVerifiedFailureKey)) {
            return;
        }
        if (!VERIFY_IN_PROGRESS.compareAndSet(false, true)) {
            return;
        }
        final Context appCtx = (ctx != null && ctx.getApplicationContext() != null)
                ? ctx.getApplicationContext() : ctx;
        final long startGen = CLEAR_GENERATION.get();
        Thread verifier = new Thread(() -> {
            try {
                if (CLEAR_GENERATION.get() != startGen || !target.isFile()) {
                    return;
                }
                if (verifyInstalledModel(target, stampFile, expectedSha256)) {
                    lastVerifiedFailureKey = null;
                    notifyListeners(appCtx);
                } else {
                    lastVerifiedFailureKey = key;
                }
            } catch (Throwable ignored) {
            } finally {
                VERIFY_IN_PROGRESS.set(false);
            }
        }, "rambler-neural-model-verify");
        verifier.setDaemon(true);
        verifier.start();
    }

    public static boolean isDownloading() {
        return DOWNLOAD_IN_PROGRESS.get();
    }

    public static int getDownloadPercent() {
        return downloadPercent;
    }

    public static String getLastError() {
        return lastError;
    }

    public static boolean hasLocalModelOrPartial(Context ctx) {
        File dir = getModelDirectory(ctx);
        if (dir == null || !dir.isDirectory()) {
            return false;
        }
        return new File(dir, MODEL_FILENAME).exists()
                || new File(dir, MODEL_FILENAME + PART_SUFFIX).exists();
    }

    /**
     * Automatically starts a background download on Wi-Fi / unmetered network when Rambler Bangla
     * and the neural engine are enabled and the verified model is not yet installed.
     * Zero manual user steps required. Never throws.
     */
    public static void ensureAutoDownloadAsync(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            // Direct Boot: never touch CE storage or record failure backoff while user is locked.
            if (!RamblerNeuralLibraryLoader.isUserUnlocked(ctx)) {
                return;
            }
            if (!GboardRamblerScriptFixSettings.isEnabled(ctx)
                    || !GboardRamblerScriptFixSettings.isNeuralEnabled(ctx)) {
                return;
            }
            if (!RamblerNeuralLibraryLoader.isSupportedAbi() || !isPayloadPackagedInternal()) {
                return;
            }
            if (!isModelPublished()) {
                return;
            }
            if (getVerifiedModelFile(ctx) != null) {
                waitingForWifi = false;
                return;
            }
            if (DOWNLOAD_IN_PROGRESS.get()) {
                return;
            }
            if (!isUnmeteredNetwork(ctx)) {
                if (!waitingForWifi) {
                    waitingForWifi = true;
                    notifyListeners(ctx);
                }
                return;
            }
            waitingForWifi = false;
            long now = System.currentTimeMillis();
            long prevFail = lastAutoFailureMs;
            if (prevFail > 0L && (now - prevFail) < AUTO_RETRY_BACKOFF_MS) {
                return;
            }
            startDownloadAsync(ctx, false, null);
        } catch (Throwable ignored) {
            // Never disrupt Gboard.
        }
    }

    /**
     * Starts (or resumes) the GGUF model download in a background daemon thread.
     *
     * @param userInitiated when {@code true}, allows download over any network (including cellular)
     *                      and clears any automatic retry backoff.
     * @param onCompleteListener optional one-shot callback invoked once on terminal state (never
     *                           leaked into persistent {@code LISTENERS}).
     * @return {@code true} if a download thread was started.
     */
    public static boolean startDownloadAsync(
            Context ctx,
            boolean userInitiated,
            StatusListener onCompleteListener) {
        if (ctx == null) {
            notifyOneShot(null, onCompleteListener);
            return false;
        }
        if (!RamblerNeuralLibraryLoader.isUserUnlocked(ctx)) {
            notifyOneShot(ctx, onCompleteListener);
            return false;
        }
        if (!RamblerNeuralLibraryLoader.isSupportedAbi()) {
            lastError = "Requires 64-bit arm64-v8a device";
            notifyListeners(ctx);
            notifyOneShot(ctx, onCompleteListener);
            return false;
        }
        if (!isPayloadPackagedInternal()) {
            lastError = "Native neural library not packaged in this build";
            notifyListeners(ctx);
            notifyOneShot(ctx, onCompleteListener);
            return false;
        }
        if (!isModelPublished()) {
            lastError = "Model release not yet published";
            notifyListeners(ctx);
            notifyOneShot(ctx, onCompleteListener);
            return false;
        }
        if (!userInitiated && !isUnmeteredNetwork(ctx)) {
            waitingForWifi = true;
            notifyListeners(ctx);
            notifyOneShot(ctx, onCompleteListener);
            return false;
        }
        if (!DOWNLOAD_IN_PROGRESS.compareAndSet(false, true)) {
            notifyOneShot(ctx, onCompleteListener);
            return false;
        }

        final Context appCtx = ctx.getApplicationContext() != null
                ? ctx.getApplicationContext() : ctx;
        final String url = activeReleaseUrl;
        final String expectedSha = activeExpectedSha256;
        final long startGeneration = CLEAR_GENERATION.get();
        if (userInitiated) {
            lastAutoFailureMs = 0L;
        }
        CANCEL_REQUESTED.set(false);
        waitingForWifi = false;
        lastError = null;
        notifyListeners(appCtx);

        Thread worker = new Thread(() -> {
            try {
                boolean ok = downloadModelBlocking(appCtx, url, expectedSha, startGeneration);
                if (!ok && !userInitiated && !CANCEL_REQUESTED.get()
                        && CLEAR_GENERATION.get() == startGeneration
                        && RamblerNeuralLibraryLoader.isUserUnlocked(appCtx)) {
                    lastAutoFailureMs = System.currentTimeMillis();
                }
            } catch (Throwable err) {
                lastError = safeMessage(err);
                if (!userInitiated && !CANCEL_REQUESTED.get()
                        && CLEAR_GENERATION.get() == startGeneration
                        && RamblerNeuralLibraryLoader.isUserUnlocked(appCtx)) {
                    lastAutoFailureMs = System.currentTimeMillis();
                }
                logWarningSafely("Neural model download failed", err);
            } finally {
                DOWNLOAD_IN_PROGRESS.set(false);
                notifyListeners(appCtx);
                notifyOneShot(appCtx, onCompleteListener);
            }
        }, "rambler-neural-model-dl");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    /**
     * Requests cancellation of any active download and disconnects the active HTTP socket
     * asynchronously on a daemon thread so UI callers never block.
     */
    public static void cancelDownload() {
        CANCEL_REQUESTED.set(true);
        final HttpURLConnection conn = ACTIVE_CONNECTION.getAndSet(null);
        if (conn != null) {
            Thread cancelThread = new Thread(() -> {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }, "rambler-neural-dl-cancel");
            cancelThread.setDaemon(true);
            cancelThread.start();
        }
    }

    /**
     * Cancels any active download, unloads the native engine, and removes the installed model and
     * partial/metadata files without ever deadlocking the UI thread on network I/O.
     */
    public static boolean clearModel(Context ctx) {
        CLEAR_GENERATION.incrementAndGet();
        cancelDownload();
        RamblerNeuralBanglaEngine.onLowMemoryOrDestroy();
        File dir = getModelDirectory(ctx);
        boolean deletedAny = false;
        synchronized (FILE_OP_LOCK) {
            if (dir != null && dir.isDirectory()) {
                deletedAny |= deleteQuietly(new File(dir, MODEL_FILENAME));
                deletedAny |= deleteQuietly(new File(dir, MODEL_FILENAME + PART_SUFFIX));
                deletedAny |= deleteQuietly(new File(dir, MODEL_FILENAME + META_SUFFIX));
                deletedAny |= deleteQuietly(new File(dir, MODEL_FILENAME + SHA_STAMP_SUFFIX));
            }
            downloadPercent = 0;
            downloadedBytes = 0L;
            totalBytes = 0L;
            waitingForWifi = false;
            lastError = null;
            lastAutoFailureMs = 0L;
            lastVerifiedFailureKey = null;
        }
        notifyListeners(ctx);
        return deletedAny;
    }

    /**
     * Concise status badge string for {@code RamblerEnhancementsActivity}:
     * {@code "Ready"}, {@code "Downloading X%"}, {@code "Waiting for Wi-Fi"}, or
     * {@code "Fallback active"}.
     */
    public static String getStatusText(Context ctx) {
        if (DOWNLOAD_IN_PROGRESS.get()) {
            int pct = Math.max(0, Math.min(100, downloadPercent));
            return "Downloading " + pct + "%";
        }
        boolean neuralEnabled = ctx == null
                ? GboardRamblerScriptFixSettings.isNeuralEnabled()
                : GboardRamblerScriptFixSettings.isNeuralEnabled(ctx);
        if (!neuralEnabled) {
            return "Fallback active";
        }
        if (RamblerNeuralLibraryLoader.isSupportedAbi()
                && isPayloadPackagedInternal()
                && getVerifiedModelFile(ctx) != null) {
            return "Ready";
        }
        if (waitingForWifi && isModelPublished()) {
            return "Waiting for Wi-Fi";
        }
        return "Fallback active";
    }

    /**
     * Human-readable summary line for {@code RamblerEnhancementsActivity}.
     */
    public static String getStatusDetail(Context ctx) {
        if (DOWNLOAD_IN_PROGRESS.get()) {
            if (totalBytes > 0L) {
                return String.format(Locale.US,
                        "Downloading offline Gemma-3 270M model: %d%% (%.1f / %.1f MB)",
                        downloadPercent,
                        downloadedBytes / (1024.0 * 1024.0),
                        totalBytes / (1024.0 * 1024.0));
            }
            return "Downloading offline Gemma-3 270M model (" + downloadPercent + "%)...";
        }
        boolean neuralEnabled = ctx == null
                ? GboardRamblerScriptFixSettings.isNeuralEnabled()
                : GboardRamblerScriptFixSettings.isNeuralEnabled(ctx);
        if (!neuralEnabled) {
            return "Neural engine paused; built-in heuristic Bangla engine is active.";
        }
        if (!RamblerNeuralLibraryLoader.isSupportedAbi()) {
            return "Device is not 64-bit arm64-v8a; built-in heuristic Bangla engine is active.";
        }
        if (!isPayloadPackagedInternal()) {
            return "Native neural library not yet bundled in this build; built-in heuristic engine is active.";
        }
        File verified = getVerifiedModelFile(ctx);
        if (verified != null) {
            String ramState = RamblerNeuralBanglaEngine.isModelLoaded() ? "warm in RAM" : "ready on disk";
            return String.format(Locale.US,
                    "Verified offline model installed (%.1f MB, %s). Zero cloud calls or API keys.",
                    verified.length() / (1024.0 * 1024.0),
                    ramState);
        }
        if (!isModelPublished()) {
            return "Offline neural weights pending release; built-in heuristic Bangla engine is active.";
        }
        if (waitingForWifi) {
            return "Waiting for Wi-Fi to auto-download offline model (tap to download now).";
        }
        if (lastError != null && !lastError.isEmpty()) {
            return "Last download attempt failed (" + lastError + "). Built-in heuristic fallback is active.";
        }
        return "Will auto-download offline Gemma-3 270M model on Wi-Fi. Built-in heuristic fallback is active.";
    }

    private static boolean downloadModelBlocking(
            Context appCtx,
            String url,
            String expectedSha256,
            long startGeneration) throws IOException {
        if (!isAllowedModelUrl(url) || !RamblerNeuralLibraryLoader.isValidSha256Hex(expectedSha256)) {
            lastError = "Invalid release configuration";
            return false;
        }
        if (!RamblerNeuralLibraryLoader.isUserUnlocked(appCtx)) {
            return false;
        }
        File dir = getModelDirectory(appCtx);
        if (dir == null) {
            lastError = "Storage unavailable";
            return false;
        }
        synchronized (FILE_OP_LOCK) {
            if (!dir.exists() && !dir.mkdirs()) {
                lastError = "Could not create model directory";
                return false;
            }
        }

        File targetFile = new File(dir, MODEL_FILENAME);
        File partFile = new File(dir, MODEL_FILENAME + PART_SUFFIX);
        File metaFile = new File(dir, MODEL_FILENAME + META_SUFFIX);
        File stampFile = new File(dir, MODEL_FILENAME + SHA_STAMP_SUFFIX);

        if (verifyInstalledModel(targetFile, stampFile, expectedSha256)) {
            downloadPercent = 100;
            return true;
        }

        try {
            // Two attempts max (allows one clean retry on HTTP 416 or mismatched Range start).
            for (int attempt = 0; attempt < 2; attempt++) {
                if (CANCEL_REQUESTED.get() || CLEAR_GENERATION.get() != startGeneration) {
                    lastError = "Download cancelled";
                    return false;
                }

                long existingLen = 0L;
                String ifRange = null;
                synchronized (FILE_OP_LOCK) {
                    Properties meta = readMeta(metaFile);
                    if (partFile.isFile() && partFile.length() > 0L) {
                        String metaSha = meta.getProperty("sha256", "");
                        String metaUrl = meta.getProperty("url", "");
                        if (expectedSha256.equalsIgnoreCase(metaSha) && url.equals(metaUrl)
                                && partFile.length() <= MAX_MODEL_BYTES) {
                            existingLen = partFile.length();
                            ifRange = nonEmpty(
                                    meta.getProperty("etag"),
                                    meta.getProperty("lastModified"));
                        } else {
                            deleteQuietly(partFile);
                            deleteQuietly(metaFile);
                        }
                    }
                }

                HttpURLConnection conn = openSafeConnectionWithRedirects(url, existingLen, ifRange);
                try {
                    int code = conn.getResponseCode();
                    if (code == 416) {
                        // Range not satisfiable: maybe .part is already complete!
                        if (verifyAndFinalizePartFileInternal(
                                partFile, targetFile, stampFile, metaFile,
                                expectedSha256, startGeneration, true)) {
                            downloadPercent = 100;
                            lastError = null;
                            return true;
                        }
                        synchronized (FILE_OP_LOCK) {
                            deleteQuietly(partFile);
                            deleteQuietly(metaFile);
                        }
                        continue;
                    }

                    boolean append;
                    long expectedTotal;
                    if (code == HttpURLConnection.HTTP_PARTIAL && existingLen > 0L) {
                        ContentRange range = parseContentRange(conn.getHeaderField("Content-Range"));
                        if (range == null || range.start != existingLen) {
                            synchronized (FILE_OP_LOCK) {
                                deleteQuietly(partFile);
                                deleteQuietly(metaFile);
                            }
                            continue;
                        }
                        append = true;
                        expectedTotal = range.total > 0L
                                ? range.total
                                : (existingLen + Math.max(0L, conn.getContentLengthLong()));
                    } else if (code == HttpURLConnection.HTTP_OK) {
                        append = false;
                        existingLen = 0L;
                        expectedTotal = conn.getContentLengthLong();
                    } else {
                        lastError = "HTTP " + code;
                        if (code >= 400 && code < 500 && code != 408 && code != 429) {
                            synchronized (FILE_OP_LOCK) {
                                deleteQuietly(partFile);
                                deleteQuietly(metaFile);
                            }
                        }
                        return false;
                    }

                    if (expectedTotal > MAX_MODEL_BYTES) {
                        lastError = "Model exceeds maximum allowed size";
                        synchronized (FILE_OP_LOCK) {
                            deleteQuietly(partFile);
                            deleteQuietly(metaFile);
                        }
                        return false;
                    }

                    synchronized (FILE_OP_LOCK) {
                        if (CANCEL_REQUESTED.get() || CLEAR_GENERATION.get() != startGeneration) {
                            lastError = "Download cancelled";
                            return false;
                        }
                        saveMeta(
                                metaFile,
                                url,
                                expectedSha256,
                                conn.getHeaderField("ETag"),
                                conn.getHeaderField("Last-Modified"),
                                expectedTotal);
                    }

                    long written = transferToPartFile(
                            conn.getInputStream(),
                            partFile,
                            append,
                            existingLen,
                            expectedTotal,
                            startGeneration,
                            appCtx);
                    if (written < 0L || CANCEL_REQUESTED.get()
                            || CLEAR_GENERATION.get() != startGeneration) {
                        lastError = "Download cancelled";
                        return false;
                    }

                    if (!verifyAndFinalizePartFileInternal(
                            partFile, targetFile, stampFile, metaFile,
                            expectedSha256, startGeneration, true)) {
                        lastError = "Model integrity check failed";
                        return false;
                    }

                    downloadPercent = 100;
                    lastError = null;
                    waitingForWifi = false;
                    lastVerifiedFailureKey = null;
                    return true;
                } finally {
                    ACTIVE_CONNECTION.compareAndSet(conn, null);
                    conn.disconnect();
                }
            }
            lastError = "Resumable download retry exhausted";
            return false;
        } finally {
            // If clearModel() ran concurrently while we were downloading, remove any .part/.meta
            // written before our loop noticed CLEAR_GENERATION changed.
            if (CLEAR_GENERATION.get() != startGeneration) {
                synchronized (FILE_OP_LOCK) {
                    deleteQuietly(partFile);
                    deleteQuietly(metaFile);
                }
            }
        }
    }

    /**
     * Streams response bytes into {@code partFile}. If the stream ends cleanly (TCP EOF) with
     * fewer bytes than {@code expectedTotal}, throws {@link IOException} ("Truncated download")
     * while PRESERVING {@code partFile} and its {@code .meta} for HTTP {@code Range} resumption.
     *
     * @return total bytes now in {@code partFile}, or {@code -1L} if cancelled/cleared.
     */
    static long transferToPartFile(
            InputStream rawIn,
            File partFile,
            boolean append,
            long existingLen,
            long expectedTotal,
            long startGeneration,
            Context appCtx) throws IOException {
        long currentBytes = existingLen;
        totalBytes = expectedTotal;
        downloadedBytes = currentBytes;
        int lastPct = expectedTotal > 0L
                ? (int) Math.min(99L, (currentBytes * 100L) / expectedTotal)
                : 0;
        downloadPercent = lastPct;
        notifyListeners(appCtx);

        try (InputStream in = new BufferedInputStream(rawIn);
             FileOutputStream out = new FileOutputStream(partFile, append)) {
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (CANCEL_REQUESTED.get() || CLEAR_GENERATION.get() != startGeneration) {
                    return -1L;
                }
                currentBytes += n;
                if (currentBytes > MAX_MODEL_BYTES) {
                    out.flush();
                    throw new IOException("Model exceeds maximum allowed size");
                }
                out.write(buf, 0, n);
                downloadedBytes = currentBytes;
                if (expectedTotal > 0L) {
                    int pct = (int) Math.min(99L, (currentBytes * 100L) / expectedTotal);
                    if (pct != lastPct) {
                        lastPct = pct;
                        downloadPercent = pct;
                        notifyListeners(appCtx);
                    }
                }
            }
            out.flush();
        } catch (IOException ioErr) {
            if ("Model exceeds maximum allowed size".equals(ioErr.getMessage())) {
                synchronized (FILE_OP_LOCK) {
                    deleteQuietly(partFile);
                }
            }
            throw ioErr;
        }

        if (CANCEL_REQUESTED.get() || CLEAR_GENERATION.get() != startGeneration) {
            return -1L;
        }

        if (expectedTotal > 0L && currentBytes < expectedTotal) {
            // Preserve .part and .meta on clean TCP EOF so next attempt resumes via HTTP Range.
            throw new IOException("Truncated download ("
                    + currentBytes + " / " + expectedTotal + " bytes)");
        }
        return currentBytes;
    }

    /**
     * Verifies GGUF magic bytes and full streaming SHA-256 of {@code partFile} and atomically
     * promotes it to {@code targetFile}. Fails closed and deletes {@code partFile} on any mismatch.
     */
    static boolean verifyAndFinalizePartFile(
            File partFile,
            File targetFile,
            File stampFile,
            File metaFile,
            String expectedSha256) {
        return verifyAndFinalizePartFileInternal(
                partFile, targetFile, stampFile, metaFile,
                expectedSha256, CLEAR_GENERATION.get(), false);
    }

    private static boolean verifyAndFinalizePartFileInternal(
            File partFile,
            File targetFile,
            File stampFile,
            File metaFile,
            String expectedSha256,
            long expectedGeneration,
            boolean checkCancel) {
        if (partFile == null || targetFile == null
                || !RamblerNeuralLibraryLoader.isValidSha256Hex(expectedSha256)) {
            synchronized (FILE_OP_LOCK) {
                deleteQuietly(partFile);
                deleteQuietly(metaFile);
            }
            return false;
        }
        if (!hasValidGgufMagic(partFile) || partFile.length() > MAX_MODEL_BYTES) {
            synchronized (FILE_OP_LOCK) {
                deleteQuietly(partFile);
                deleteQuietly(metaFile);
            }
            return false;
        }
        // Perform streaming SHA-256 OUTSIDE FILE_OP_LOCK so clearModel() never blocks on hashing.
        String actualSha = RamblerNeuralLibraryLoader.sha256(partFile);
        if (!expectedSha256.trim().equalsIgnoreCase(actualSha)) {
            synchronized (FILE_OP_LOCK) {
                deleteQuietly(partFile);
                deleteQuietly(metaFile);
            }
            return false;
        }
        synchronized (FILE_OP_LOCK) {
            if (checkCancel && (CANCEL_REQUESTED.get()
                    || CLEAR_GENERATION.get() != expectedGeneration)) {
                deleteQuietly(partFile);
                deleteQuietly(metaFile);
                return false;
            }
            if (!partFile.renameTo(targetFile)) {
                if (targetFile.exists() && !targetFile.delete()) {
                    deleteQuietly(partFile);
                    return false;
                }
                if (!partFile.renameTo(targetFile)) {
                    deleteQuietly(partFile);
                    return false;
                }
            }
            if (stampFile != null) {
                writeSmallTextFile(
                        stampFile,
                        expectedSha256.trim().toLowerCase(Locale.US) + ":" + targetFile.length());
            }
            deleteQuietly(metaFile);
            return true;
        }
    }

    /**
     * Opens an HTTPS connection following up to {@link #MAX_REDIRECTS} redirects while validating
     * EVERY hop against {@link #isAllowedModelUrl(String)} and publishing the active connection
     * to {@link #ACTIVE_CONNECTION} so {@link #cancelDownload()} can abort it immediately.
     */
    private static HttpURLConnection openSafeConnectionWithRedirects(
            String startUrl,
            long rangeStart,
            String ifRange) throws IOException {
        String currentUrl = startUrl;
        for (int hops = 0; hops <= MAX_REDIRECTS; hops++) {
            if (CANCEL_REQUESTED.get()) {
                throw new IOException("Download cancelled");
            }
            if (!isAllowedModelUrl(currentUrl)) {
                throw new IOException("Blocked disallowed model URL host");
            }
            URL parsed = new URL(currentUrl);
            HttpURLConnection conn = (HttpURLConnection) parsed.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "Rambler-Bangla-Neural/1.0");
            conn.setRequestProperty("Accept", "application/octet-stream");
            if (rangeStart > 0L) {
                conn.setRequestProperty("Range", "bytes=" + rangeStart + "-");
                if (ifRange != null && !ifRange.trim().isEmpty()) {
                    conn.setRequestProperty("If-Range", ifRange.trim());
                }
            }
            ACTIVE_CONNECTION.set(conn);
            if (CANCEL_REQUESTED.get()) {
                ACTIVE_CONNECTION.compareAndSet(conn, null);
                conn.disconnect();
                throw new IOException("Download cancelled");
            }
            int code;
            try {
                code = conn.getResponseCode();
            } catch (IOException err) {
                ACTIVE_CONNECTION.compareAndSet(conn, null);
                conn.disconnect();
                throw err;
            }
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307
                    || code == 308) {
                String location = conn.getHeaderField("Location");
                ACTIVE_CONNECTION.compareAndSet(conn, null);
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("Redirect missing Location header");
                }
                URL nextUrl = new URL(parsed, location.trim());
                currentUrl = nextUrl.toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    /**
     * Parses an HTTP {@code Content-Range} header of the form {@code bytes <start>-<end>/<total>}.
     */
    static ContentRange parseContentRange(String header) {
        if (header == null) {
            return null;
        }
        String trimmed = header.trim();
        if (!trimmed.regionMatches(true, 0, "bytes ", 0, 6)) {
            return null;
        }
        String spec = trimmed.substring(6).trim();
        int slash = spec.indexOf('/');
        int dash = spec.indexOf('-');
        if (dash <= 0 || slash <= dash + 1) {
            return null;
        }
        try {
            long start = Long.parseLong(spec.substring(0, dash).trim());
            long end = Long.parseLong(spec.substring(dash + 1, slash).trim());
            String totalStr = spec.substring(slash + 1).trim();
            long total = "*".equals(totalStr) ? -1L : Long.parseLong(totalStr);
            if (start < 0L || end < start) {
                return null;
            }
            if (total >= 0L && end >= total) {
                return null;
            }
            return new ContentRange(start, end, total);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static boolean isUnmeteredNetwork(Context ctx) {
        Boolean override = unmeteredNetworkOverrideForTesting;
        if (override != null) {
            return override.booleanValue();
        }
        if (ctx == null) {
            return false;
        }
        try {
            Context app = ctx.getApplicationContext();
            Context base = app != null ? app : ctx;
            ConnectivityManager cm =
                    (ConnectivityManager) base.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            Network active = cm.getActiveNetwork();
            if (active == null) {
                return false;
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            if (caps == null) {
                return false;
            }
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return false;
            }
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    && !cm.isActiveNetworkMetered();
        } catch (Throwable ignored) {
            // Fail closed: never auto-download on cellular if network state cannot be checked.
            return false;
        }
    }

    private static boolean isPayloadPackagedInternal() {
        Boolean override = payloadPackagedOverrideForTesting;
        if (override != null) {
            return override.booleanValue();
        }
        return RamblerNeuralLibraryLoader.isPayloadPackaged();
    }

    private static void notifyOneShot(Context ctx, StatusListener listener) {
        if (listener == null) {
            return;
        }
        final String status = getStatusText(ctx);
        final int pct = downloadPercent;
        Runnable dispatch = () -> {
            try {
                listener.onStatusChanged(status, pct);
            } catch (Throwable ignored) {
            }
        };
        try {
            Looper mainLooper = Looper.getMainLooper();
            if (mainLooper != null) {
                new Handler(mainLooper).post(dispatch);
                return;
            }
        } catch (Throwable ignored) {
        }
        dispatch.run();
    }

    private static void notifyListeners(Context ctx) {
        if (LISTENERS.isEmpty()) {
            return;
        }
        final String status = getStatusText(ctx);
        final int pct = downloadPercent;
        Runnable dispatch = () -> {
            for (StatusListener l : LISTENERS) {
                try {
                    l.onStatusChanged(status, pct);
                } catch (Throwable ignored) {
                }
            }
        };
        try {
            Looper mainLooper = Looper.getMainLooper();
            if (mainLooper != null) {
                new Handler(mainLooper).post(dispatch);
                return;
            }
        } catch (Throwable ignored) {
        }
        dispatch.run();
    }

    private static Properties readMeta(File metaFile) {
        Properties props = new Properties();
        if (metaFile == null || !metaFile.isFile()) {
            return props;
        }
        try (InputStream in = new FileInputStream(metaFile)) {
            props.load(in);
        } catch (Throwable ignored) {
        }
        return props;
    }

    private static void saveMeta(
            File metaFile,
            String url,
            String sha256,
            String etag,
            String lastModified,
            long expectedTotal) {
        if (metaFile == null) {
            return;
        }
        Properties props = new Properties();
        props.setProperty("url", url == null ? "" : url);
        props.setProperty("sha256", sha256 == null ? "" : sha256);
        if (etag != null && !etag.trim().isEmpty()) {
            props.setProperty("etag", etag.trim());
        }
        if (lastModified != null && !lastModified.trim().isEmpty()) {
            props.setProperty("lastModified", lastModified.trim());
        }
        if (expectedTotal > 0L) {
            props.setProperty("totalBytes", Long.toString(expectedTotal));
        }
        try (FileOutputStream out = new FileOutputStream(metaFile, false)) {
            props.store(out, "Rambler neural model download metadata");
        } catch (Throwable ignored) {
        }
    }

    private static String readSmallTextFile(File file) {
        if (file == null || !file.isFile() || file.length() > 4096L) {
            return null;
        }
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int read = 0;
            while (read < buf.length) {
                int n = in.read(buf, read, buf.length - read);
                if (n < 0) {
                    break;
                }
                read += n;
            }
            return new String(buf, 0, read, StandardCharsets.UTF_8).trim();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeSmallTextFile(File file, String content) {
        if (file == null || content == null) {
            return;
        }
        try (FileOutputStream out = new FileOutputStream(file, false)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Throwable ignored) {
        }
    }

    private static boolean deleteQuietly(File file) {
        if (file == null || !file.exists()) {
            return false;
        }
        try {
            return file.delete();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String nonEmpty(String a, String b) {
        if (a != null && !a.trim().isEmpty()) {
            return a.trim();
        }
        if (b != null && !b.trim().isEmpty()) {
            return b.trim();
        }
        return null;
    }

    private static String safeMessage(Throwable t) {
        if (t == null) {
            return "unknown";
        }
        String msg = t.getMessage();
        return (msg == null || msg.trim().isEmpty()) ? t.getClass().getSimpleName() : msg.trim();
    }

    private static void logWarningSafely(String message, Throwable throwable) {
        try {
            Log.w(TAG, message, throwable);
        } catch (Throwable ignored) {
        }
    }

    static void setReleaseConfigForTesting(String url, String expectedSha256) {
        activeReleaseUrl = url == null ? MODEL_RELEASE_URL : url;
        activeExpectedSha256 = expectedSha256 == null ? MODEL_EXPECTED_SHA256 : expectedSha256;
    }

    static void setUnmeteredNetworkOverrideForTesting(Boolean override) {
        unmeteredNetworkOverrideForTesting = override;
    }

    static void setPayloadPackagedOverrideForTesting(Boolean override) {
        payloadPackagedOverrideForTesting = override;
    }

    static int listenerCountForTesting() {
        return LISTENERS.size();
    }

    static long getLastAutoFailureMsForTesting() {
        return lastAutoFailureMs;
    }

    static long getClearGenerationForTesting() {
        return CLEAR_GENERATION.get();
    }

    static void resetForTesting() {
        CLEAR_GENERATION.incrementAndGet();
        cancelDownload();
        CANCEL_REQUESTED.set(false);
        DOWNLOAD_IN_PROGRESS.set(false);
        VERIFY_IN_PROGRESS.set(false);
        ACTIVE_CONNECTION.set(null);
        LISTENERS.clear();
        activeReleaseUrl = MODEL_RELEASE_URL;
        activeExpectedSha256 = MODEL_EXPECTED_SHA256;
        unmeteredNetworkOverrideForTesting = null;
        payloadPackagedOverrideForTesting = null;
        downloadPercent = 0;
        downloadedBytes = 0L;
        totalBytes = 0L;
        waitingForWifi = false;
        lastError = null;
        lastAutoFailureMs = 0L;
        lastVerifiedFailureKey = null;
    }
}

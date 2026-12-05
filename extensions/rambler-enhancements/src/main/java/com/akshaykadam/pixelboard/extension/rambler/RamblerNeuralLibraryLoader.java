/*
 * Fail-closed arm64-v8a native library loader for Rambler Neural Bangla (llama.cpp JNI).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package com.akshaykadam.pixelboard.extension.rambler;

import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.os.UserManager;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * Extracts, SHA-256 verifies, marks read-only (Android 14+ W^X Safer DCL), and loads
 * {@code librambler_neural_jni.so} on {@code arm64-v8a} 64-bit processes.
 *
 * <p>Fail-closed contract: {@link #ensureLoaded(Context)} never throws and returns {@code false}
 * on any ABI mismatch, missing packaged payload, I/O failure, integrity mismatch, or link error.</p>
 */
public final class RamblerNeuralLibraryLoader {
    private static final String TAG = "RamblerNeuralLoader";
    public static final String SUPPORTED_ABI = "arm64-v8a";
    private static final String PAYLOAD_DIR = "rambler-neural";
    private static final long STALE_TEMP_AGE_MS = 60_000L;

    private static volatile boolean loaded;
    private static volatile boolean permanentFailure;
    private static volatile String lastFailureReason;
    private static volatile Boolean supportedAbiOverrideForTesting;
    private static volatile Boolean userUnlockedOverrideForTesting;

    private RamblerNeuralLibraryLoader() {
    }

    public static boolean isLoaded() {
        return loaded;
    }

    /**
     * Checks tiny generated {@link RamblerNeuralPayloadMeta} with zero heap overhead
     * (never triggers class initialization of the multi-MB {@link RamblerNeuralNativePayload}).
     */
    public static boolean isPayloadPackaged() {
        try {
            return RamblerNeuralPayloadMeta.isAvailable()
                    && isValidSha256Hex(RamblerNeuralPayloadMeta.sha256())
                    && RamblerNeuralPayloadMeta.chunkCount() > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Direct-Boot guard: returns {@code false} while credential-encrypted (CE) storage is locked.
     */
    static boolean isUserUnlocked(Context context) {
        Boolean override = userUnlockedOverrideForTesting;
        if (override != null) {
            return override.booleanValue();
        }
        if (context == null) {
            return true;
        }
        try {
            UserManager userManager = context.getSystemService(UserManager.class);
            if (userManager != null) {
                return userManager.isUserUnlocked();
            }
        } catch (Throwable ignored) {
            try {
                Object service = context.getSystemService(Context.USER_SERVICE);
                if (service instanceof UserManager) {
                    return ((UserManager) service).isUserUnlocked();
                }
            } catch (Throwable ignored2) {
            }
        }
        return true;
    }

    public static String getLastFailureReason() {
        return lastFailureReason;
    }

    /**
     * Returns {@code true} only on a 64-bit process supporting {@code arm64-v8a}.
     */
    public static boolean isSupportedAbi() {
        Boolean override = supportedAbiOverrideForTesting;
        if (override != null) {
            return override.booleanValue();
        }
        try {
            String[] supportedAbis = Build.SUPPORTED_ABIS;
            if (supportedAbis == null) {
                return false;
            }
            boolean hasArm64 = false;
            for (String abi : supportedAbis) {
                if (SUPPORTED_ABI.equals(abi)) {
                    hasArm64 = true;
                    break;
                }
            }
            if (!hasArm64) {
                return false;
            }
            try {
                if (!Process.is64Bit()) {
                    return false;
                }
            } catch (Throwable ignored) {
                // On non-Android JVM environments, Process.is64Bit() may be a stub.
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Ensures {@code librambler_neural_jni.so} is verified and loaded into the current process.
     *
     * @return {@code true} if the native library is loaded and ready for JNI calls; {@code false}
     *         otherwise (never throws).
     */
    public static synchronized boolean ensureLoaded(Context context) {
        if (loaded) {
            return true;
        }
        if (permanentFailure) {
            return false;
        }
        // Direct Boot: never touch CE storage or mark permanent failure while user is locked.
        if (!isUserUnlocked(context)) {
            lastFailureReason = "Device locked (Direct Boot)";
            return false;
        }
        if (!isSupportedAbi()) {
            permanentFailure = true;
            lastFailureReason = "Requires 64-bit arm64-v8a device";
            return false;
        }
        if (!isPayloadPackaged()) {
            permanentFailure = true;
            lastFailureReason = "Native neural binary not bundled";
            return false;
        }

        Context appContext = resolveAppContext(context);
        if (appContext == null) {
            lastFailureReason = "Application context unavailable";
            return false;
        }
        if (!isUserUnlocked(appContext)) {
            lastFailureReason = "Device locked (Direct Boot)";
            return false;
        }

        try {
            File payloadFile = materializePayload(appContext);
            if (payloadFile == null) {
                return false;
            }
            System.load(payloadFile.getAbsolutePath());
            loaded = true;
            lastFailureReason = null;
            return true;
        } catch (UnsatisfiedLinkError linkError) {
            permanentFailure = true;
            lastFailureReason = "Native link failed: " + safeMessage(linkError);
            logWarningSafely("Failed to load neural JNI library", linkError);
            return false;
        } catch (Throwable throwable) {
            lastFailureReason = "Native load failed: " + safeMessage(throwable);
            logWarningSafely("Failed to materialize or load neural JNI library", throwable);
            return false;
        }
    }

    private static File materializePayload(Context context) throws IOException {
        if (!isUserUnlocked(context)) {
            lastFailureReason = "Device locked (Direct Boot)";
            return null;
        }
        String expectedSha = RamblerNeuralPayloadMeta.sha256();
        if (!isValidSha256Hex(expectedSha)) {
            permanentFailure = true;
            lastFailureReason = "Invalid packaged payload SHA-256";
            return null;
        }

        File baseDir = context.getDir(PAYLOAD_DIR, Context.MODE_PRIVATE);
        File payloadDirectory = new File(baseDir, RamblerNeuralPayloadMeta.abi());
        if (!payloadDirectory.exists() && !payloadDirectory.mkdirs()) {
            throw new IOException("Failed to create neural payload directory");
        }

        String libraryName = RamblerNeuralPayloadMeta.libraryName();
        File targetFile = new File(payloadDirectory, libraryName);
        if (targetFile.isFile() && expectedSha.equalsIgnoreCase(sha256(targetFile))) {
            return requireReadOnly(targetFile);
        }

        // Only reference the heavy chunked Base64 payload class when extraction is actually needed.
        return extractFromPayload(payloadDirectory, targetFile, libraryName, expectedSha);
    }

    private static File extractFromPayload(
            File payloadDirectory,
            File targetFile,
            String libraryName,
            String expectedSha) throws IOException {
        String[] chunks = RamblerNeuralNativePayload.base64Chunks();
        if (chunks == null || chunks.length == 0) {
            permanentFailure = true;
            lastFailureReason = "Packaged native payload is empty";
            return null;
        }

        cleanupStaleTempFiles(payloadDirectory, libraryName);
        File tempFile = new File(payloadDirectory, buildUniqueTempName(libraryName));

        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (Throwable err) {
            throw new IOException("SHA-256 unavailable", err);
        }

        boolean gzipped = RamblerNeuralNativePayload.isGzipped();
        boolean success = false;
        try (InputStream rawStream = new ChunkedBase64InputStream(chunks);
             InputStream payloadStream = gzipped ? new GZIPInputStream(rawStream, 32 * 1024) : rawStream;
             FileOutputStream outputStream = new FileOutputStream(tempFile, false)) {
            // Android 14+ W^X Safer Dynamic Code Loading: mark read-only while FD is open.
            requireReadOnly(tempFile);
            byte[] buffer = new byte[32 * 1024];
            int read;
            while ((read = payloadStream.read(buffer)) != -1) {
                outputStream.write(buffer, 0, read);
                digest.update(buffer, 0, read);
            }
            outputStream.flush();
            success = true;
        } finally {
            if (!success) {
                deleteQuietly(tempFile);
            }
        }

        String actualSha = toHex(digest.digest());
        if (!expectedSha.equalsIgnoreCase(actualSha)) {
            deleteQuietly(tempFile);
            permanentFailure = true;
            lastFailureReason = "Packaged native payload SHA-256 mismatch";
            return null;
        }

        if (!tempFile.renameTo(targetFile)) {
            deleteForReplacement(targetFile, "existing neural library");
            if (!tempFile.renameTo(targetFile)) {
                deleteQuietly(tempFile);
                throw new IOException("Failed to finalize neural native library");
            }
        }
        return requireReadOnly(targetFile);
    }

    static String buildUniqueTempName(String libraryName) {
        return libraryName + "." + safePid() + "." + System.nanoTime() + ".tmp";
    }

    private static int safePid() {
        try {
            return Process.myPid();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static void cleanupStaleTempFiles(File directory, String libraryName) {
        if (directory == null || !directory.isDirectory() || libraryName == null) {
            return;
        }
        File[] files = directory.listFiles();
        if (files == null) {
            return;
        }
        String prefix = libraryName + ".";
        String legacyTemp = libraryName + ".tmp";
        long now = System.currentTimeMillis();
        for (File f : files) {
            if (f == null || !f.isFile()) {
                continue;
            }
            String name = f.getName();
            if (legacyTemp.equals(name)) {
                deleteQuietly(f);
            } else if (name.startsWith(prefix) && name.endsWith(".tmp")) {
                long ageMs = now - f.lastModified();
                if (ageMs < 0L || ageMs > STALE_TEMP_AGE_MS) {
                    deleteQuietly(f);
                }
            }
        }
    }

    private static File requireReadOnly(File file) throws IOException {
        if (!file.setReadOnly()) {
            throw new IOException("Failed to mark neural native library read-only");
        }
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(file.toPath());
            if (perms.contains(PosixFilePermission.OWNER_WRITE)
                    || perms.contains(PosixFilePermission.GROUP_WRITE)
                    || perms.contains(PosixFilePermission.OTHERS_WRITE)) {
                throw new IOException("Neural native library remains writable");
            }
        } catch (UnsupportedOperationException ignored) {
            if (file.canWrite()) {
                throw new IOException("Neural native library remains writable");
            }
        }
        return file;
    }

    private static void deleteForReplacement(File file, String description) throws IOException {
        if (!file.exists()) {
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        file.setWritable(true);
        if (!file.delete()) {
            throw new IOException("Failed to replace " + description);
        }
    }

    private static void deleteQuietly(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        try {
            //noinspection ResultOfMethodCallIgnored
            file.setWritable(true);
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        } catch (Throwable ignored) {
        }
    }

    private static Context resolveAppContext(Context context) {
        if (context != null) {
            Context app = context.getApplicationContext();
            return app != null ? app : context;
        }
        Context reflected = reflectedApplicationContext(
                "android.app.ActivityThread",
                "currentApplication");
        if (reflected != null) {
            Context app = reflected.getApplicationContext();
            return app != null ? app : reflected;
        }
        reflected = reflectedApplicationContext(
                "android.app.AppGlobals",
                "getInitialApplication");
        if (reflected != null) {
            Context app = reflected.getApplicationContext();
            return app != null ? app : reflected;
        }
        return null;
    }

    private static Context reflectedApplicationContext(String className, String methodName) {
        try {
            Class<?> owner = Class.forName(className);
            Method method = owner.getDeclaredMethod(methodName);
            Object application = method.invoke(null);
            return application instanceof Context ? (Context) application : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static byte[] decodeBase64(String value) {
        try {
            return android.util.Base64.decode(value, android.util.Base64.DEFAULT);
        } catch (Throwable ignored) {
            try {
                return java.util.Base64.getMimeDecoder().decode(value);
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }

    /**
     * Streams decoded bytes chunk-by-chunk from {@code BASE64_CHUNKS} without concatenating the
     * entire multi-megabyte payload in heap memory.
     */
    private static final class ChunkedBase64InputStream extends InputStream {
        private final String[] chunks;
        private int chunkIndex;
        private byte[] current;
        private int offset;

        ChunkedBase64InputStream(String[] chunks) {
            this.chunks = chunks != null ? chunks : new String[0];
        }

        private boolean ensureBuffer() throws IOException {
            while (current == null || offset >= current.length) {
                if (chunkIndex >= chunks.length) {
                    return false;
                }
                String chunk = chunks[chunkIndex++];
                if (chunk == null || chunk.isEmpty()) {
                    continue;
                }
                byte[] decoded = decodeBase64(chunk);
                if (decoded == null) {
                    throw new IOException("Failed to decode Base64 native payload chunk");
                }
                current = decoded;
                offset = 0;
            }
            return true;
        }

        @Override
        public int read() throws IOException {
            if (!ensureBuffer()) {
                return -1;
            }
            return current[offset++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (b == null) {
                throw new NullPointerException();
            }
            if (off < 0 || len < 0 || len > b.length - off) {
                throw new IndexOutOfBoundsException();
            }
            if (len == 0) {
                return 0;
            }
            if (!ensureBuffer()) {
                return -1;
            }
            int avail = current.length - offset;
            int toCopy = Math.min(len, avail);
            System.arraycopy(current, offset, b, off, toCopy);
            offset += toCopy;
            return toCopy;
        }
    }

    static String sha256(File file) {
        if (file == null || !file.isFile()) {
            return "";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[32 * 1024];
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    md.update(buf, 0, n);
                }
            }
            return toHex(md.digest());
        } catch (Throwable ignored) {
            return "";
        }
    }

    static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int v = b & 0xFF;
            if (v < 16) {
                sb.append('0');
            }
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }

    static boolean isValidSha256Hex(String value) {
        if (value == null) {
            return false;
        }
        String s = value.trim();
        if (s.length() != 64) {
            return false;
        }
        for (int i = 0; i < 64; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    static void setSupportedAbiOverrideForTesting(Boolean override) {
        supportedAbiOverrideForTesting = override;
    }

    static void setUserUnlockedOverrideForTesting(Boolean override) {
        userUnlockedOverrideForTesting = override;
    }

    static boolean isPermanentFailureForTesting() {
        return permanentFailure;
    }

    static synchronized void resetForTesting() {
        loaded = false;
        permanentFailure = false;
        lastFailureReason = null;
        supportedAbiOverrideForTesting = null;
        userUnlockedOverrideForTesting = null;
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
}

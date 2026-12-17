/*
 * Safe Android 14-17 native library loader for Offline Voice Engine (.so.gz assets -> read-only DCL).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/**
 * Extracts and verifies bundled {@code .so.gz} native payloads ({@code libonnxruntime.so},
 * {@code libsherpa-onnx-jni.so}, {@code librambler_shobdo_ort.so}) from {@code assets/} into
 * app-private read-only storage and loads them in strict dependency order.
 */
public final class RamblerOfflineNativeLoader {
    private static final String TAG = "RamblerOfflineNative";
    private static final String PAYLOAD_DIR = "rambler-offline-native";
    private static final int IO_BUFFER_BYTES = 32 * 1024;
    private static volatile boolean loaded;
    private static volatile String lastError = "";

    private RamblerOfflineNativeLoader() {}

    public static boolean isLoaded() {
        return loaded;
    }

    public static String getLastError() {
        return lastError;
    }

    public static boolean ensureLoadedIfInitialized() {
        if (loaded) return true;
        Context ctx = resolveAnyContext();
        return ctx != null && ensureLoaded(ctx);
    }

    public static synchronized boolean ensureLoaded(Context context) {
        if (loaded) return true;
        Context ctx = context != null ? appContextOf(context) : resolveAnyContext();
        if (ctx == null) {
            lastError = "Application context unavailable";
            return false;
        }
        try {
            verifyArm64Abi();
            if (tryLoadFromSystemLibDir()) {
                loaded = true;
                lastError = "";
                return true;
            }
            File ort = materializeLibrary(ctx,
                    RamblerOfflineNativeManifest.ORT_ASSET,
                    RamblerOfflineNativeManifest.ORT_LIB,
                    RamblerOfflineNativeManifest.ORT_SHA256);
            File sherpa = materializeLibrary(ctx,
                    RamblerOfflineNativeManifest.SHERPA_ASSET,
                    RamblerOfflineNativeManifest.SHERPA_LIB,
                    RamblerOfflineNativeManifest.SHERPA_SHA256);
            File bridge = materializeLibrary(ctx,
                    RamblerOfflineNativeManifest.BRIDGE_ASSET,
                    RamblerOfflineNativeManifest.BRIDGE_LIB,
                    RamblerOfflineNativeManifest.BRIDGE_SHA256);

            // Load in strict dependency order so DT_NEEDED("libonnxruntime.so") & explicit dlopen resolve cleanly
            System.load(ort.getAbsolutePath());
            System.load(sherpa.getAbsolutePath());
            System.load(bridge.getAbsolutePath());
            RamblerOrtBridge.bindOrtLibraryPath(ort.getAbsolutePath());
            loaded = true;
            lastError = "";
            return true;
        } catch (Throwable err) {
            lastError = err.getClass().getSimpleName() + ": " + String.valueOf(err.getMessage());
            Log.w(TAG, "Offline native runtime load deferred/failed: " + lastError);
            return false;
        }
    }

    public static boolean hasPackagedAssets(Context ctx) {
        if (ctx == null) return false;
        try (InputStream in = ctx.getAssets().open(RamblerOfflineNativeManifest.SHERPA_ASSET)) {
            return in != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean tryLoadFromSystemLibDir() {
        try {
            System.loadLibrary("onnxruntime");
            System.loadLibrary("sherpa-onnx-jni");
            System.loadLibrary("rambler_shobdo_ort");
            RamblerOrtBridge.bindOrtLibraryPath("libonnxruntime.so");
            return true;
        } catch (UnsatisfiedLinkError ignored) {
            return false;
        }
    }

    private static void verifyArm64Abi() {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis == null || abis.length == 0) {
            return; // Some Robolectric/test envs leave SUPPORTED_ABIS sparse
        }
        for (String abi : abis) {
            if (RamblerOfflineNativeManifest.ABI.equals(abi)) {
                return;
            }
        }
        throw new UnsatisfiedLinkError("Offline voice native libraries require " + RamblerOfflineNativeManifest.ABI);
    }

    private static File materializeLibrary(
            Context ctx, String assetPath, String libName, String expectedSha256) throws Exception {
        File abiDir = new File(ctx.getDir(PAYLOAD_DIR, Context.MODE_PRIVATE), RamblerOfflineNativeManifest.ABI);
        if (!abiDir.exists() && !abiDir.mkdirs()) {
            throw new IOException("Cannot create native payload directory: " + abiDir);
        }
        File target = new File(abiDir, libName);
        if (target.isFile() && expectedSha256.equalsIgnoreCase(sha256File(target))) {
            return requireReadOnly(target);
        }

        File tmp = new File(abiDir, libName + ".tmp");
        deleteForReplacement(tmp, "stale temp native library");
        try (InputStream raw = ctx.getAssets().open(assetPath);
             GZIPInputStream gz = new GZIPInputStream(raw, IO_BUFFER_BYTES);
             FileOutputStream out = new FileOutputStream(tmp, false)) {
            // Android 14-17 Safer DCL: revoke write permission on opened FD/path while writing payload
            requireReadOnly(tmp);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[IO_BUFFER_BYTES];
            int n;
            while ((n = gz.read(buf)) != -1) {
                if (n > 0) {
                    md.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
            }
            out.flush();
            String actual = toHex(md.digest());
            if (!expectedSha256.equalsIgnoreCase(actual)) {
                throw new UnsatisfiedLinkError("SHA-256 mismatch for " + libName);
            }
        } catch (Throwable err) {
            deleteQuietly(tmp);
            throw err;
        }
        deleteForReplacement(target, "stale native library");
        if (!tmp.renameTo(target)) {
            deleteQuietly(tmp);
            throw new IOException("Atomic rename failed for native library: " + target);
        }
        return requireReadOnly(target);
    }

    private static File requireReadOnly(File f) throws IOException {
        if (f.canWrite() && !f.setReadOnly()) {
            throw new IOException("Failed to mark native payload read-only: " + f);
        }
        if (f.canWrite()) {
            throw new IOException("Native payload remains writable: " + f);
        }
        return f;
    }

    private static void deleteForReplacement(File f, String description) throws IOException {
        if (!f.exists()) {
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        f.setWritable(true);
        if (!f.delete()) {
            throw new IOException("Cannot replace " + description + ": " + f);
        }
    }

    private static void deleteQuietly(File f) {
        if (f != null && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.setWritable(true);
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private static String sha256File(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[IO_BUFFER_BYTES];
        try (InputStream in = new FileInputStream(f)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                if (n > 0) md.update(buf, 0, n);
            }
        }
        return toHex(md.digest());
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int v = b & 0xFF;
            if (v < 16) sb.append('0');
            sb.append(Integer.toHexString(v));
        }
        return sb.toString().toLowerCase(Locale.US);
    }

    private static Context resolveAnyContext() {
        Context ctx = RamblerFlagRuntime.resolveContext();
        if (ctx != null) return appContextOf(ctx);
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method curApp = at.getDeclaredMethod("currentApplication");
            Object obj = curApp.invoke(null);
            if (obj instanceof Context c) return appContextOf(c);
        } catch (Throwable ignored) {}
        return null;
    }

    private static Context appContextOf(Context ctx) {
        Context app = ctx.getApplicationContext();
        return app != null ? app : ctx;
    }
}

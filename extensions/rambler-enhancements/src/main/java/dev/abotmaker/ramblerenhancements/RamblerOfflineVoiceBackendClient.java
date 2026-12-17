/*
 * Client implementing RamblerOfflineVoiceController.OfflineSpeechBackend over :offline_voice IPC.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Default {@link RamblerOfflineVoiceController.OfflineSpeechBackend} and
 * {@link RamblerVoiceTranslateEngine.OfflineTranslatorBackend} communicating with
 * {@link RamblerOfflineInferenceService} in the isolated {@code :offline_voice} process.
 */
public final class RamblerOfflineVoiceBackendClient
        implements RamblerOfflineVoiceController.OfflineSpeechBackend,
        RamblerVoiceTranslateEngine.OfflineTranslatorBackend {
    private static final RamblerOfflineVoiceBackendClient INSTANCE = new RamblerOfflineVoiceBackendClient();
    private static final long BIND_TIMEOUT_MS = 5_000L;

    private final Object bindLock = new Object();
    private volatile IBinder remoteBinder;
    private volatile ServiceConnection activeConnection;
    private volatile CountDownLatch bindLatch;

    private RamblerOfflineVoiceBackendClient() {}

    public static RamblerOfflineVoiceBackendClient getInstance() {
        return INSTANCE;
    }

    @Override
    public boolean isReady(Context ctx, String engineId, String languageCode) {
        if (ctx == null) return false;
        if (!RamblerDirectAsrModelManager.hasNativeRuntimeSupport(ctx)) {
            return false;
        }
        return RamblerOfflineModelCatalog.resolveInstalledPackFor(ctx, engineId, languageCode) != null;
    }

    @Override
    public String getMissingModelMessage(Context ctx, String engineId, String languageCode) {
        if (!RamblerDirectAsrModelManager.hasNativeRuntimeSupport(ctx)) {
            return "Offline native runtime assets missing in this APK build.";
        }
        RamblerDirectAsrModelManager.ModelPackDescriptor rec =
                RamblerOfflineModelCatalog.recommendedPackFor(engineId, languageCode);
        String name = rec != null ? rec.displayName : "Shobdo / Whisper";
        return "Download " + name + " in Offline Studio to start offline dictation.";
    }

    @Override
    public String transcribePartial(
            Context ctx, short[] pcm16, int count, String engineId, String languageCode) throws Exception {
        return executeTranscription(ctx, pcm16, count, engineId, languageCode, true);
    }

    @Override
    public String transcribeFinal(
            Context ctx, short[] pcm16, int count, String engineId, String languageCode) throws Exception {
        return executeTranscription(ctx, pcm16, count, engineId, languageCode, false);
    }

    public String pingIsolatedService(Context ctx) throws Exception {
        IBinder binder = ensureBound(ctx);
        if (binder == null) {
            boolean ok = RamblerOfflineNativeLoader.ensureLoaded(ctx);
            String err = ok ? "" : RamblerOfflineNativeLoader.getLastError();
            return "{\"ok\":" + ok + ",\"nativeLoaded\":" + RamblerOfflineNativeLoader.isLoaded()
                    + ",\"process\":\"in-process-fallback\",\"error\":\"" + err.replace("\"", "'") + "\"}";
        }
        return RamblerOfflineIpc.ping(binder);
    }

    public void unloadIdleIfBound() {
        IBinder binder = remoteBinder;
        if (binder != null && binder.isBinderAlive()) {
            try { RamblerOfflineIpc.unloadIdle(binder); } catch (Throwable ignored) {}
        }
    }

    @Override
    public boolean isPairSupported(Context ctx, String sourceLang, String targetLang) {
        if (ctx == null || !RamblerDirectAsrModelManager.hasNativeRuntimeSupport(ctx)) {
            return false;
        }
        return !RamblerOfflineModelCatalog.resolveTranslationPlan(ctx, sourceLang, targetLang, null).isEmpty();
    }

    @Override
    public String translate(Context ctx, String text, String sourceLang, String targetLang) throws Exception {
        if (ctx == null || text == null || text.trim().isEmpty()) return "";
        List<RamblerOfflineModelCatalog.TranslationHop> plan =
                RamblerOfflineModelCatalog.resolveTranslationPlan(ctx, sourceLang, targetLang, text);
        if (plan.isEmpty()) {
            throw new IllegalStateException("Offline NMT pack not installed for " + sourceLang + " -> " + targetLang);
        }
        IBinder binder = ensureBound(ctx);
        String current = text.trim();
        for (int i = 0; i < plan.size(); i++) {
            RamblerOfflineModelCatalog.TranslationHop hop = plan.get(i);
            if (binder == null) {
                RamblerOfflineInferenceService fallback = new RamblerOfflineInferenceService();
                current = fallback.onTranslateOffline(hop.packId, current, hop.sourceLang, hop.targetLang);
            } else {
                current = RamblerOfflineIpc.translateOffline(binder, hop.packId, current, hop.sourceLang, hop.targetLang);
            }
            if (current == null || current.trim().isEmpty()) {
                return "";
            }
            current = current.trim();
        }
        return current;
    }

    private String executeTranscription(
            Context ctx, short[] pcm16, int count, String engineId, String languageCode, boolean isPartial)
            throws Exception {
        if (ctx == null || pcm16 == null || count <= 0) return "";
        RamblerDirectAsrModelManager.ModelPackDescriptor pack =
                RamblerOfflineModelCatalog.resolveInstalledPackFor(ctx, engineId, languageCode);
        if (pack == null) {
            throw new IllegalStateException(getMissingModelMessage(ctx, engineId, languageCode));
        }

        IBinder binder = ensureBound(ctx);
        if (binder == null) {
            // Fallback in environments where isolated process binding is unavailable
            RamblerOfflineInferenceService fallback = new RamblerOfflineInferenceService();
            return fallback.transcribeBufferedShorts(ctx, pack.id, languageCode, pcm16, count, isPartial, !isPartial);
        }

        String sid = UUID.randomUUID().toString();
        RamblerOfflineIpc.beginAudio(binder, sid);
        try {
            int offset = 0;
            while (offset < count) {
                int chunk = Math.min(RamblerOfflineIpc.MAX_SHORTS_PER_CHUNK, count - offset);
                RamblerOfflineIpc.appendAudioShorts(binder, sid, pcm16, offset, chunk);
                offset += chunk;
            }
            return RamblerOfflineIpc.transcribe(binder, sid, pack.id, languageCode, isPartial, !isPartial);
        } finally {
            try { RamblerOfflineIpc.endAudio(binder, sid); } catch (Throwable ignored) {}
        }
    }

    IBinder ensureBound(Context ctx) {
        if (ctx == null) return null;
        IBinder current = remoteBinder;
        if (current != null && current.isBinderAlive()) {
            return current;
        }
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        CountDownLatch latchToAwait;
        synchronized (bindLock) {
            current = remoteBinder;
            if (current != null && current.isBinderAlive()) {
                return current;
            }
            if (bindLatch == null || bindLatch.getCount() == 0) {
                bindLatch = new CountDownLatch(1);
                Intent intent = new Intent(appCtx, RamblerOfflineInferenceService.class);
                ServiceConnection conn = new ServiceConnection() {
                    @Override
                    public void onServiceConnected(ComponentName name, IBinder service) {
                        remoteBinder = service;
                        CountDownLatch l = bindLatch;
                        if (l != null) l.countDown();
                    }

                    @Override
                    public void onServiceDisconnected(ComponentName name) {
                        remoteBinder = null;
                    }

                    @Override
                    public void onBindingDied(ComponentName name) {
                        remoteBinder = null;
                    }
                };
                activeConnection = conn;
                boolean bound = false;
                try {
                    bound = appCtx.bindService(intent, conn, Context.BIND_AUTO_CREATE);
                } catch (Throwable ignored) {
                    bound = false;
                }
                if (!bound) {
                    bindLatch.countDown();
                    return null;
                }
            }
            latchToAwait = bindLatch;
        }
        try {
            latchToAwait.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        IBinder resolved = remoteBinder;
        return (resolved != null && resolved.isBinderAlive()) ? resolved : null;
    }

    void resetBindingForTesting(Context ctx) {
        synchronized (bindLock) {
            ServiceConnection conn = activeConnection;
            activeConnection = null;
            remoteBinder = null;
            bindLatch = null;
            if (conn != null && ctx != null) {
                try { ctx.unbindService(conn); } catch (Throwable ignored) {}
            }
        }
    }
}

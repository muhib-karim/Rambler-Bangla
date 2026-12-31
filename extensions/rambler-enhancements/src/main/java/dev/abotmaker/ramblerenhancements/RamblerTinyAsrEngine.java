/*
 * On-device Telegram TinyASR engine (dkaraush/tinyasr, Apache-2.0 License).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the Apache-2.0 / GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.util.Log;
import java.io.Closeable;
import java.io.File;
import java.util.Arrays;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Wraps {@link RamblerTinyAsrNative} for isolated {@code :offline_voice} transcription.
 * Uses {@code tinyasr_load_file} to stream INT4 weights from disk (~120 MB RAM for {@code bn.tzf})
 * and runs full-context {@code beam=4} decoding for final commits (or fast greedy {@code beam=1}
 * for live partial previews).
 */
public final class RamblerTinyAsrEngine implements Closeable {
    private static final String TAG = "RamblerTinyAsr";
    static final int DEFAULT_FINAL_BEAM = 4, DEFAULT_PARTIAL_BEAM = 1, MIN_AUDIO_SAMPLES = 1_600;
    private static final int MAX_CONTEXT_CHARS = 400;

    private final String defaultLang;
    private long handle;
    private String[] supportedLangs;

    private RamblerTinyAsrEngine(long handle, String defaultLang, String[] supportedLangs) {
        this.handle = handle;
        this.defaultLang = (defaultLang == null || defaultLang.trim().isEmpty()) ? "bn" : defaultLang.trim().toLowerCase(Locale.ROOT);
        this.supportedLangs = supportedLangs == null ? new String[0] : supportedLangs;
    }

    public static RamblerTinyAsrEngine open(Context ctx, File packDir, File vadFile, String preferredLang, int threads) {
        if (ctx == null || packDir == null || !packDir.isDirectory()) {
            throw new IllegalStateException("TinyASR model directory unavailable");
        }
        if (vadFile == null || !vadFile.isFile() || vadFile.length() <= 0L) {
            throw new IllegalStateException("TinyASR Silero VAD model missing (silero_vad.onnx)");
        }
        File tzf = resolveModelFile(packDir);
        if (tzf == null || !tzf.isFile() || tzf.length() <= 0L) {
            throw new IllegalStateException("TinyASR model file missing in " + packDir.getName());
        }
        if (!RamblerOfflineNativeLoader.ensureTinyAsrLoaded(ctx)) {
            throw new IllegalStateException("TinyASR native runtime load failed: " + RamblerOfflineNativeLoader.getLastError());
        }
        int safeThreads = Math.max(1, Math.min(4, threads));
        long h = RamblerTinyAsrNative.nativeLoadFile(tzf.getAbsolutePath(), vadFile.getAbsolutePath(), safeThreads);
        if (h == 0L) {
            String err = RamblerTinyAsrNative.nativeGetLastError();
            throw new IllegalStateException("TinyASR load failed: " + (err == null || err.isEmpty() ? "unknown error" : err));
        }
        String[] langs;
        try { langs = RamblerTinyAsrNative.nativeGetLanguages(h); } catch (Throwable ignored) { langs = new String[0]; }
        return new RamblerTinyAsrEngine(h, resolveSupportedLanguage(langs, preferredLang), langs);
    }

    public static void abortActive() {
        if (!RamblerOfflineNativeLoader.isTinyAsrLoaded()) return;
        try { RamblerTinyAsrNative.nativeAbort(); } catch (Throwable ignored) {}
    }

    public void abortActiveJob() { abortActive(); }

    public synchronized String transcribePcm16(short[] pcm16, int count, String langHint, boolean partial, String contextPrompt) {
        if (handle == 0L || pcm16 == null || count < MIN_AUDIO_SAMPLES) return "";
        int safeCount = Math.min(count, pcm16.length);
        float[] floats = RamblerSherpaAsrEngine.pcm16ToFloats(pcm16, safeCount);
        float[] stats = RamblerHexWhisperEngine.computeRmsAndPeak(floats);
        if (stats[0] < RamblerHexWhisperEngine.MIN_SPEECH_RMS || stats[1] < RamblerHexWhisperEngine.MIN_SPEECH_PEAK) {
            return "";
        }
        String lang = resolveSupportedLanguage(supportedLangs, langHint != null && !langHint.trim().isEmpty() ? langHint : defaultLang);
        String ctx = sanitizeContext(contextPrompt);
        int beam = partial ? DEFAULT_PARTIAL_BEAM : DEFAULT_FINAL_BEAM;
        long abortEpoch = RamblerTinyAsrNative.nativeCurrentAbortEpoch();
        String json;
        try {
            json = RamblerTinyAsrNative.nativeTranscribeFileJson(handle, lang, floats, floats.length, beam, ctx, "", abortEpoch);
        } catch (Throwable err) {
            Log.w(TAG, "TinyASR transcribe failed: " + err.getMessage(), err);
            throw new IllegalStateException("TinyASR transcription failed: " + err.getMessage(), err);
        }
        return joinPiecesJson(json);
    }

    @Override public synchronized void close() {
        long h = handle;
        handle = 0L;
        if (h != 0L && RamblerOfflineNativeLoader.isTinyAsrLoaded()) {
            try { RamblerTinyAsrNative.nativeFree(h); } catch (Throwable ignored) {}
        }
    }

    static File resolveModelFile(File packDir) {
        File bn = new File(packDir, "bn.tzf");
        if (bn.isFile() && bn.length() > 0L) return bn;
        File[] files = packDir.listFiles();
        if (files != null) {
            Arrays.sort(files);
            for (File f : files) {
                if (f.isFile() && f.getName().endsWith(".tzf") && f.length() > 0L) return f;
            }
        }
        return null;
    }

    static String resolveSupportedLanguage(String[] supported, String hint) {
        String clean = hint == null ? "" : hint.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (clean.startsWith("bn")) clean = "bn";
        else if (clean.startsWith("en")) clean = "en";
        else if (clean.isEmpty() || "auto".equals(clean)) clean = "bn";
        if (supported == null || supported.length == 0) return clean;
        for (String s : supported) if (s != null && s.equalsIgnoreCase(clean)) return s;
        for (String s : supported) if (s != null && s.equalsIgnoreCase("bn")) return s;
        return supported[0] != null && !supported[0].isEmpty() ? supported[0] : "bn";
    }

    static String sanitizeContext(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String clean = raw.replace('\r', ' ').replace('\n', ' ').trim();
        return clean.length() > MAX_CONTEXT_CHARS ? clean.substring(0, MAX_CONTEXT_CHARS) : clean;
    }

    /** Joins TinyASR's JSON array-of-piece-arrays ({@code [[{"text":"...","join":true}, ...], ...]}) into plain text. */
    static String joinPiecesJson(String piecesJson) {
        if (piecesJson == null || piecesJson.trim().isEmpty()) return "";
        String trimmed = piecesJson.trim();
        if ("[]".equals(trimmed)) return "";
        try {
            JSONArray pieces = new JSONArray(trimmed);
            StringBuilder out = new StringBuilder();
            for (int p = 0; p < pieces.length(); p++) {
                JSONArray words = pieces.optJSONArray(p);
                if (words == null) {
                    // Also handle flat word array gracefully.
                    JSONObject obj = pieces.optJSONObject(p);
                    if (obj != null) appendWord(out, obj);
                    continue;
                }
                for (int w = 0; w < words.length(); w++) {
                    JSONObject word = words.optJSONObject(w);
                    if (word != null) appendWord(out, word);
                }
            }
            return out.toString().replaceAll("[ \\t]{2,}", " ").trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void appendWord(StringBuilder out, JSONObject word) {
        String text = word.optString("text", "");
        if (text == null || text.isEmpty()) return;
        boolean join = word.optBoolean("join", false);
        if (!join && out.length() > 0) {
            char last = out.charAt(out.length() - 1);
            char first = text.charAt(0);
            if (!Character.isWhitespace(last) && !Character.isWhitespace(first)
                    && first != ',' && first != '.' && first != '\u0964' && first != '?' && first != '!' && first != ':' && first != ';') {
                out.append(' ');
            }
        }
        out.append(text);
    }
}

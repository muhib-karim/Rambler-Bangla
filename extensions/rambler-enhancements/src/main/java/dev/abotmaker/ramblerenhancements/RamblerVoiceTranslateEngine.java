/*
 * Universal Dictation Translation Engine (On-Device NMT Backend + Hard-Gated Cloud BYOK).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.view.inputmethod.EditorInfo;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Translates dictated text with zero-network isolation in Offline mode and fail-closed incognito checks. */
public final class RamblerVoiceTranslateEngine {
    public static final String REASON_OK = "ok", REASON_SAME_LANGUAGE = "same_language",
            REASON_OFFLINE_PACK_MISSING = "offline_pack_missing", REASON_SENSITIVE_FIELD = "sensitive_or_incognito",
            REASON_CLOUD_BLOCKED_IN_OFFLINE_MODE = "cloud_blocked_offline_mode", REASON_EMPTY = "empty_text",
            REASON_BYOK_MISSING_KEY = "byok_missing_api_key", REASON_HTTP_ERROR = "http_error",
            REASON_LEAKAGE_REJECTED = "leakage_rejected";

    public interface OfflineTranslatorBackend {
        boolean isPairSupported(Context ctx, String sourceLang, String targetLang);
        String translate(Context ctx, String text, String sourceLang, String targetLang) throws Exception;
    }

    public static final class TranslationResult {
        public final boolean ok;
        public final String translatedText, engineUsed, reason;
        public TranslationResult(boolean ok, String translatedText, String engineUsed, String reason) {
            this.ok = ok;
            this.translatedText = translatedText == null ? "" : translatedText;
            this.engineUsed = engineUsed == null ? "" : engineUsed;
            this.reason = reason == null ? "" : reason;
        }
    }

    private static volatile OfflineTranslatorBackend offlineBackend;
    private static volatile RamblerByokCleanupEngine.HttpTransport httpTransportForTesting;

    private RamblerVoiceTranslateEngine() {}

    public static void setOfflineBackend(OfflineTranslatorBackend b) { offlineBackend = b; }
    public static OfflineTranslatorBackend getOfflineBackend() {
        OfflineTranslatorBackend ov = offlineBackend; return ov != null ? ov : RamblerOfflineVoiceBackendClient.getInstance();
    }
    static void setHttpTransportForTesting(RamblerByokCleanupEngine.HttpTransport t) { httpTransportForTesting = t; }

    public static TranslationResult translateSync(
            Context ctx, EditorInfo editorInfo, String inputText,
            RamblerVoiceTranslateSettings.Snapshot translateCfg, boolean offlineVoiceModeActive) {
        if (RamblerTextPipeline.isSensitiveOrIncognitoField(editorInfo)) return fail("", REASON_SENSITIVE_FIELD);
        String text = inputText == null ? "" : inputText.trim();
        if (text.isEmpty()) return fail("", REASON_EMPTY);
        RamblerVoiceTranslateSettings.Snapshot cfg =
                translateCfg != null ? translateCfg : RamblerVoiceTranslateSettings.Snapshot.defaults();
        String src = cfg.sourceLang, dst = cfg.targetLang;
        if ((!"auto".equals(src) && src.equalsIgnoreCase(dst))
                || ("auto".equals(src) && dst.equalsIgnoreCase(detectScriptHeuristic(text)))) {
            return new TranslationResult(true, text, "identity", REASON_SAME_LANGUAGE);
        }
        boolean strictOffline = offlineVoiceModeActive || RamblerVoiceTranslateSettings.ENGINE_OFFLINE_ONNX.equals(cfg.engine);
        String eng = RamblerVoiceTranslateSettings.effectiveEngine(ctx, offlineVoiceModeActive);
        if (strictOffline && !RamblerVoiceTranslateSettings.ENGINE_OFFLINE_ONNX.equals(eng)) return fail("", REASON_CLOUD_BLOCKED_IN_OFFLINE_MODE);
        if (RamblerVoiceTranslateSettings.ENGINE_OFFLINE_ONNX.equals(eng) || strictOffline) {
            OfflineTranslatorBackend backend = getOfflineBackend();
            String nmt = RamblerVoiceTranslateSettings.ENGINE_OFFLINE_ONNX;
            if (backend == null || !backend.isPairSupported(ctx, src, dst)) return fail(nmt, REASON_OFFLINE_PACK_MISSING);
            try {
                String out = backend.translate(ctx, text, src, dst);
                return (out == null || out.trim().isEmpty()) ? fail(nmt, REASON_OFFLINE_PACK_MISSING) : new TranslationResult(true, out.trim(), nmt, REASON_OK);
            } catch (Throwable err) { return fail(nmt, REASON_OFFLINE_PACK_MISSING); }
        }
        return translateViaCloudByok(ctx, text, src, dst, eng);
    }

    private static TranslationResult translateViaCloudByok(Context ctx, String text, String src, String dst, String engineId) {
        if (ctx == null) return fail(engineId, REASON_BYOK_MISSING_KEY);
        String apiKey = RamblerEnhancementsSettings.readByokApiKey(ctx).trim();
        if (apiKey.isEmpty()) return fail(engineId, REASON_BYOK_MISSING_KEY);
        String srcName = "auto".equals(src) ? "the detected spoken language" : RamblerVoiceTranslateSettings.displayName(src);
        String prompt = "Translate accurately from " + srcName + " to " + RamblerVoiceTranslateSettings.displayName(dst)
                + ". Output ONLY the natural translation with zero explanations, quotes, or prefixes:\n\n" + text;
        String model = RamblerEnhancementsSettings.readByokModel(ctx), endpoint = RamblerEnhancementsSettings.readByokEndpoint(ctx);
        int timeoutMs = RamblerEnhancementsSettings.readByokTimeoutMs(ctx);
        try {
            boolean gemini = RamblerVoiceTranslateSettings.ENGINE_GEMINI_BYOK.equals(engineId);
            String token = RamblerByokCleanupEngine.sanitizeHeaderToken(apiKey), url, payload;
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Content-Type", "application/json");
            if (gemini) {
                String safeModel = (model == null || model.trim().isEmpty()) ? RamblerByokCleanupEngine.DEFAULT_GEMINI_MODEL : model.trim();
                url = RamblerByokCleanupEngine.resolveGeminiGenerateUrl("", safeModel);
                payload = new JSONObject().put("contents", new JSONArray().put(new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", prompt))))).toString();
                headers.put("x-goog-api-key", token);
            } else {
                String safeModel = (model == null || model.trim().isEmpty()) ? RamblerByokCleanupEngine.DEFAULT_OPENAI_COMPAT_MODEL : model.trim();
                url = (endpoint == null || endpoint.trim().isEmpty()) ? RamblerByokCleanupEngine.DEFAULT_OPENAI_COMPAT_ENDPOINT : endpoint.trim();
                if (!RamblerByokCleanupEngine.isAllowedEndpoint(url)) return fail(engineId, REASON_HTTP_ERROR);
                payload = new JSONObject().put("model", safeModel).put("temperature", 0.1).put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "system").put("content", "You are a translator. Return ONLY the translated text."))
                        .put(new JSONObject().put("role", "user").put("content", prompt))).toString();
                headers.put("Authorization", "Bearer " + token);
            }
            RamblerByokCleanupEngine.HttpTransport tx = httpTransportForTesting;
            RamblerByokCleanupEngine.HttpResponse resp = tx != null
                    ? tx.postJson(url, headers, payload, RamblerByokCleanupEngine.CONNECT_TIMEOUT_MS, timeoutMs)
                    : RamblerByokCleanupEngine.executeHttpPost(url, headers, "application/json",
                            payload.getBytes(StandardCharsets.UTF_8), RamblerByokCleanupEngine.CONNECT_TIMEOUT_MS, timeoutMs, "Blocked translation endpoint.");
            if (resp == null || resp.statusCode < 200 || resp.statusCode >= 300) return fail(engineId, REASON_HTTP_ERROR);
            String extracted = gemini ? RamblerByokCleanupEngine.parseGeminiResponse(resp.body) : RamblerByokCleanupEngine.parseOpenAiResponse(resp.body);
            return finalizeCloudOutput(extracted, engineId, text, src, dst);
        } catch (Throwable err) { return fail(engineId, REASON_HTTP_ERROR); }
    }

    static TranslationResult finalizeCloudOutput(String raw, String engineId, String sourceText, String srcLang, String dstLang) {
        if (raw == null || raw.trim().isEmpty()) return fail(engineId, REASON_HTTP_ERROR);
        String cleaned = raw.trim(), lower = cleaned.toLowerCase(Locale.ROOT);
        if (lower.startsWith("translation:") || lower.startsWith("here is the translation") || lower.startsWith("translated text:")) {
            return fail(engineId, REASON_LEAKAGE_REJECTED);
        }
        if (sourceText != null && !sourceText.trim().isEmpty()) {
            String srcTrim = sourceText.trim();
            int inLen = srcTrim.codePointCount(0, srcTrim.length()), outLen = cleaned.codePointCount(0, cleaned.length());
            boolean crossCompact = isCompactScript(srcLang, detectScriptHeuristic(srcTrim)) && !isCompactScript(dstLang, detectScriptHeuristic(cleaned));
            if (inLen > 0 && outLen > Math.max(crossCompact ? 24 : 18, inLen * 5)) return fail(engineId, REASON_LEAKAGE_REJECTED);
        }
        return new TranslationResult(true, cleaned, engineId, REASON_OK);
    }

    private static TranslationResult fail(String eng, String reason) { return new TranslationResult(false, "", eng, reason); }

    private static boolean isCompactScript(String hint, String script) {
        String s = script != null ? script : "", l = hint != null ? hint.trim().toLowerCase(Locale.ROOT) : "";
        return "zh".equals(s) || "ja".equals(s) || "ko".equals(s) || "bn".equals(s) || "hi".equals(s)
                || l.startsWith("zh") || l.startsWith("ja") || l.startsWith("ko") || l.startsWith("bn") || l.startsWith("hi");
    }

    static String detectScriptHeuristic(String text) {
        if (text == null || text.isEmpty()) return null;
        int bn = 0, ar = 0, hi = 0, cjk = 0, ja = 0, ko = 0, latin = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') bn++; else if (c >= '\u0600' && c <= '\u06FF') ar++;
            else if (c >= '\u0900' && c <= '\u097F') hi++; else if (c >= '\u3040' && c <= '\u30FF') ja++;
            else if (c >= '\uAC00' && c <= '\uD7AF') ko++; else if (c >= '\u4E00' && c <= '\u9FFF') cjk++;
            else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '\u00C0' && c <= '\u024F')) latin++;
        }
        int total = bn + ar + hi + ja + ko + cjk + latin;
        if (total == 0) return null;
        if (bn * 2 >= total) return "bn"; if (ar * 2 >= total) return "ar"; if (hi * 2 >= total) return "hi";
        if (ja > 0 && (ja + cjk) * 2 >= total) return "ja"; if (ko * 2 >= total) return "ko"; if (cjk * 2 >= total) return "zh";
        return null;
    }
}

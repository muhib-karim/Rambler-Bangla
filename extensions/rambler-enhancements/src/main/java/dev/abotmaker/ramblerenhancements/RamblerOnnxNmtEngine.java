/*
 * On-device MarianMT INT8 ONNX seq2seq translator backed by RamblerOrtBridge.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Loads an extracted offline INT8 ONNX MarianMT pack ({@code encoder_int8.onnx},
 * {@code decoder_int8.onnx}, {@code tokenizer.json}, {@code meta.json}) inside the
 * {@code :offline_voice} process and performs causal autoregressive translation.
 */
public final class RamblerOnnxNmtEngine implements Closeable {
    private static final int DEFAULT_MAX_SOURCE_LEN = 128;
    private static final int DEFAULT_MAX_TARGET_LEN = 128;
    private static final int SEGMENT_CHAR_SOFT_LIMIT = 220;

    private final RamblerUnigramTokenizer tokenizer;
    private final int maxSourceLen;
    private final int maxTargetLen;
    private final Map<String, String> langPrefixMap;
    private long encoderPtr;
    private long decoderPtr;

    private RamblerOnnxNmtEngine(
            long encoderPtr,
            long decoderPtr,
            RamblerUnigramTokenizer tokenizer,
            int maxSourceLen,
            int maxTargetLen,
            Map<String, String> langPrefixMap) {
        this.encoderPtr = encoderPtr;
        this.decoderPtr = decoderPtr;
        this.tokenizer = tokenizer;
        this.maxSourceLen = maxSourceLen;
        this.maxTargetLen = maxTargetLen;
        this.langPrefixMap = langPrefixMap;
    }

    public static RamblerOnnxNmtEngine open(Context ctx, File packDir, int intraOpThreads)
            throws IOException {
        if (ctx == null || packDir == null || !packDir.isDirectory()) {
            throw new IOException("Invalid offline NMT pack directory.");
        }
        if (!RamblerOfflineNativeLoader.ensureLoaded(ctx)) {
            throw new IllegalStateException(
                    "ONNX Runtime unavailable: " + RamblerOfflineNativeLoader.getLastError());
        }
        File metaFile = new File(packDir, "meta.json");
        if (!metaFile.isFile()) {
            throw new IOException("Missing NMT meta.json in " + packDir.getName());
        }
        JSONObject meta;
        try {
            meta = new JSONObject(readUtf8File(metaFile));
        } catch (JSONException e) {
            throw new IOException("Invalid NMT meta.json: " + e.getMessage(), e);
        }

        String encName = meta.optString("encoder_file", "encoder_int8.onnx");
        String decName = meta.optString("decoder_file", "decoder_int8.onnx");
        String tokName = meta.optString("tokenizer_file", "tokenizer.json");
        int maxSrc = Math.max(16, meta.optInt("max_source_len", DEFAULT_MAX_SOURCE_LEN));
        int maxTgt = Math.max(16, meta.optInt("max_target_len", DEFAULT_MAX_TARGET_LEN));

        Map<String, String> prefixMap = new HashMap<>();
        JSONObject pObj = meta.optJSONObject("lang_prefix_map");
        if (pObj != null) {
            Iterator<String> keys = pObj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String v = pObj.optString(k, "");
                if (k != null && !k.trim().isEmpty() && v != null && !v.trim().isEmpty()) {
                    prefixMap.put(k.trim().toLowerCase(Locale.ROOT), v.trim());
                }
            }
        }

        File encFile = new File(packDir, encName);
        File decFile = new File(packDir, decName);
        File tokFile = new File(packDir, tokName);
        if (!encFile.isFile() || !decFile.isFile() || !tokFile.isFile()) {
            throw new IOException("Incomplete NMT pack files in " + packDir.getName());
        }

        RamblerUnigramTokenizer tokenizer = RamblerUnigramTokenizer.fromFile(tokFile);
        int threads = Math.max(1, intraOpThreads);
        long encPtr = 0L;
        long decPtr = 0L;
        try {
            encPtr = RamblerOrtBridge.createSession(ctx, encFile.getAbsolutePath(), threads);
            decPtr = RamblerOrtBridge.createSession(ctx, decFile.getAbsolutePath(), threads);
            return new RamblerOnnxNmtEngine(
                    encPtr, decPtr, tokenizer, maxSrc, maxTgt,
                    Collections.unmodifiableMap(prefixMap));
        } catch (Throwable err) {
            if (decPtr != 0L) RamblerOrtBridge.releaseSession(decPtr);
            if (encPtr != 0L) RamblerOrtBridge.releaseSession(encPtr);
            if (err instanceof IOException) throw (IOException) err;
            if (err instanceof RuntimeException) throw (RuntimeException) err;
            throw new IOException("Failed opening NMT sessions: " + err.getMessage(), err);
        }
    }

    public synchronized String translate(String text, String targetLang) {
        if (encoderPtr == 0L || decoderPtr == 0L) {
            throw new IllegalStateException("Offline NMT engine already closed.");
        }
        if (text == null || text.trim().isEmpty()) return "";

        String prefixToken = null;
        if (!langPrefixMap.isEmpty() && targetLang != null) {
            prefixToken = langPrefixMap.get(targetLang.trim().toLowerCase(Locale.ROOT));
        }

        List<String> segments = splitSegments(text, SEGMENT_CHAR_SOFT_LIMIT);
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < segments.size(); i++) {
            String piece = segments.get(i);
            String translated = translateSingleSegment(piece, prefixToken);
            if (!translated.isEmpty()) {
                if (out.length() > 0) out.append(' ');
                out.append(translated);
            }
        }
        return out.toString().trim();
    }

    private String translateSingleSegment(String segment, String prefixToken) {
        int[] rawIds = tokenizer.encode(segment, prefixToken);
        int sLen = Math.min(rawIds.length, maxSourceLen);
        if (sLen <= 0) return "";
        long[] srcIds = new long[sLen];
        long[] srcMask = new long[sLen];
        for (int i = 0; i < sLen; i++) {
            srcIds[i] = rawIds[i];
            srcMask[i] = 1L;
        }
        if (rawIds.length > maxSourceLen) {
            srcIds[sLen - 1] = tokenizer.eosTokenId;
        }

        long[][] encInShapes = new long[][] {
                new long[] {1L, sLen},
                new long[] {1L, sLen},
        };
        RamblerOrtBridge.RunResult encRes = RamblerOrtBridge.run(
                encoderPtr,
                new String[] {"input_ids", "attention_mask"},
                new int[] {RamblerOrtBridge.TYPE_INT64, RamblerOrtBridge.TYPE_INT64},
                new Object[] {srcIds, srcMask},
                encInShapes,
                new String[] {"last_hidden_state"});
        float[] encHidden = encRes.floatOutput(0);
        long[] encShape = encRes.shapes[0];
        if (encHidden == null || encShape == null || encShape.length < 3) {
            throw new IllegalStateException("Unexpected encoder output shape.");
        }

        int stepLimit = Math.min(maxTargetLen, Math.max(24, sLen * 3 + 12));
        int[] decHistory = new int[stepLimit + 1];
        decHistory[0] = tokenizer.decoderStartTokenId;
        int decLen = 1;

        long[] encHiddenShape = new long[] {encShape[0], encShape[1], encShape[2]};
        long[] encMaskShape = new long[] {1L, sLen};
        String[] decInNames = new String[] {"input_ids", "encoder_hidden_states", "encoder_attention_mask"};
        int[] decInTypes = new int[] {
                RamblerOrtBridge.TYPE_INT64,
                RamblerOrtBridge.TYPE_FLOAT,
                RamblerOrtBridge.TYPE_INT64,
        };
        String[] decOutNames = new String[] {"next_logits"};

        for (int step = 0; step < stepLimit; step++) {
            long[] curDecIds = new long[decLen];
            for (int i = 0; i < decLen; i++) {
                curDecIds[i] = decHistory[i];
            }
            RamblerOrtBridge.RunResult decRes = RamblerOrtBridge.run(
                    decoderPtr,
                    decInNames,
                    decInTypes,
                    new Object[] {curDecIds, encHidden, srcMask},
                    new long[][] {
                            new long[] {1L, decLen},
                            encHiddenShape,
                            encMaskShape,
                    },
                    decOutNames);
            float[] logits = decRes.floatOutput(0);
            if (logits == null || logits.length == 0) break;

            int nxt = selectNextToken(logits, decHistory, decLen, tokenizer.eosTokenId, tokenizer.padTokenId);
            if (nxt < 0) break;
            decHistory[decLen++] = nxt;
            if (nxt == tokenizer.eosTokenId) {
                break;
            }
        }
        return tokenizer.decode(decHistory, decLen);
    }

    /**
     * Selects the next greedy token while strictly masking MarianMT {@code pad_token_id} on
     * every decoding step and blocking repeating 3-grams to prevent runaway loops.
     */
    static int selectNextToken(
            float[] logits, int[] history, int historyLen, int eosId, int padId) {
        if (logits == null || logits.length == 0) return -1;
        int n = logits.length;
        // MarianMT sets bad_words_ids=[[pad_token_id]] on every step (pad logit is 0.0 while real tokens can be negative)
        if (padId >= 0 && padId < n && padId != eosId) {
            logits[padId] = -1e9f;
        }
        if (history != null && historyLen >= 3) {
            int b1 = history[historyLen - 2];
            int b2 = history[historyLen - 1];
            for (int j = 0; j <= historyLen - 3; j++) {
                if (history[j] == b1 && history[j + 1] == b2) {
                    int blocked = history[j + 2];
                    if (blocked >= 0 && blocked < n && blocked != eosId) {
                        logits[blocked] = -1e9f;
                    }
                }
            }
        }

        int bestIdx = 0;
        float bestVal = logits[0];
        for (int i = 1; i < n; i++) {
            float v = logits[i];
            if (v > bestVal) {
                bestVal = v;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    static List<String> splitSegments(String raw, int softLimitChars) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) return Collections.emptyList();
        if (trimmed.length() <= softLimitChars) {
            return Collections.singletonList(trimmed);
        }
        ArrayList<String> sentences = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            cur.append(c);
            boolean boundary = (c == '.' || c == '!' || c == '?' || c == '\u0964' || c == '\n');
            if (boundary && cur.length() > 0) {
                String s = cur.toString().trim();
                if (!s.isEmpty()) sentences.add(s);
                cur.setLength(0);
            }
        }
        String tail = cur.toString().trim();
        if (!tail.isEmpty()) sentences.add(tail);

        ArrayList<String> batched = new ArrayList<>();
        StringBuilder batch = new StringBuilder();
        for (int i = 0; i < sentences.size(); i++) {
            String s = sentences.get(i);
            if (batch.length() > 0 && batch.length() + 1 + s.length() > softLimitChars) {
                batched.add(batch.toString());
                batch.setLength(0);
            }
            if (batch.length() > 0) batch.append(' ');
            batch.append(s);
        }
        if (batch.length() > 0) batched.add(batch.toString());
        return batched;
    }

    @Override
    public synchronized void close() {
        if (decoderPtr != 0L) {
            RamblerOrtBridge.releaseSession(decoderPtr);
            decoderPtr = 0L;
        }
        if (encoderPtr != 0L) {
            RamblerOrtBridge.releaseSession(encoderPtr);
            encoderPtr = 0L;
        }
    }

    private static String readUtf8File(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int off = 0;
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
            return new String(buf, StandardCharsets.UTF_8);
        }
    }
}

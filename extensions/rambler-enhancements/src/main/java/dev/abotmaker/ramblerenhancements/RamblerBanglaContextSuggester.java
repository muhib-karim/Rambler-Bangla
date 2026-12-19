/*
 * On-device Bangla contextual next-word & style-phrase suggester (Issue #191).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.*;
import android.inputmethodservice.InputMethodService;
import android.os.*;
import android.text.TextUtils;
import android.view.inputmethod.EditorInfo;
import com.akshaykadam.pixelboard.extension.rambler.*;
import java.lang.ref.WeakReference;
import java.text.Normalizer;
import java.util.*;

/** Combines RBLM trigram/bigram/prefix predictions with WritingStyleStore promoted phrases & register. */
public final class RamblerBanglaContextSuggester {
    private static final int LOOKBACK_CHARS = 160, MIN_PREFIX_CHARS = 2;
    private static final long CLIPBOARD_CACHE_TTL_MS = 2_000L;
    private static final Object CLIP_CACHE_LOCK = new Object();
    private static WeakReference<ClipboardManager> cachedClipboardRef = new WeakReference<>(null);
    private static ClipboardManager.OnPrimaryClipChangedListener cachedClipListener;
    private static boolean cachedClipListenerAttached;
    private static long cachedClipReadRealtimeMs = -1L, cachedClipTimestamp = Long.MIN_VALUE;
    private static int cachedClipMimeCount = -1;
    private static String cachedClipLabel, cachedClipSnippet;
    static volatile int clipboardPrimaryReadsForTesting;

    private static final Set<String> FORMAL_WORDS = RamblerBanglaAiSettings.wordSet(
            "আপনি আপনার আপনাকে আপনারা আপনাদের উনি উনার উনাকে আছেন ছিলেন করুন বলুন দিন যান আসুন দেখুন জানুন পারুন পারেন থাকুন শুনুন নিন লিখুন পাঠান রাখুন হন খান পড়ুন করবেন দেবেন দিবেন বলবেন যাবেন আসবেন থাকবেন পারবেন");
    private static final Set<String> CASUAL_TUMI_WORDS = RamblerBanglaAiSettings.wordSet(
            "তুমি তোমার তোমাকে তোমায় তোমরা তোমাদের আছো ছিলে করো বলো দাও যাও আসো দেখো জানো পারো থাকো শোনো নাও লেখো পাঠাও রাখো হও খাও পড়ো করবে দেবে দিবে বলবে যাবে আসবে থাকবে পারবে");
    private static final Set<String> CASUAL_TUI_WORDS = RamblerBanglaAiSettings.wordSet(
            "তুই তোর তোকে তোরা তোদের আছিস ছিলি করিস বলিস দিস যাস আসিস দেখিস জানিস পারিস থাকিস শুনিস নিস লিখিস পাঠাস রাখিস হস খাস");
    private static final Set<String> NON_VERB_UN_WORDS = RamblerBanglaAiSettings.wordSet(
            "আগুন বেগুন সাবুন মামুন হারুন তরুণ করুণ ফাল্গুন জুন শগুন নতুন গুণ চুন");
    private static final Map<String, String[]> COLD_START_BY_PREV = Map.of(
            "আমি", new String[]{"এখন", "ভালো", "একটু", "আজ", "বাংলাদেশ", "বাংলা"},
            "আপনি", new String[]{"কেমন", "কখন", "কোথায়", "ভালো"},
            "তুমি", new String[]{"কেমন", "কখন", "কোথায়", "কি"},
            "অনেক", new String[]{"ধন্যবাদ", "ভালো", "সময়", "কাজ"},
            "ভালো", new String[]{"আছি", "হয়েছে", "লাগছে", "থেকো"});
    private static final String[] COLD_START_PREFIX = {"ভালো", "ভালোবাসা", "বাংলা", "বাংলাদেশ", "কেমন", "ধন্যবাদ", "আমাকে", "আমাদের"};

    public static final class ContextSuggestion {
        public final String label, commitText;
        public final int deleteCount;
        public ContextSuggestion(String label, String commitText, int deleteCount) {
            this.label = label == null ? "" : label; this.commitText = commitText == null ? "" : commitText;
            this.deleteCount = Math.max(0, deleteCount);
        }
    }
    private static final class ParsedContext {
        final String prev2, prev1, partialPrefix; final int deleteCount;
        ParsedContext(String p2, String p1, String pp, int dc) { prev2 = p2; prev1 = p1; partialPrefix = pp; deleteCount = dc; }
    }
    private static final class ScoredCandidate {
        final String text; double score;
        ScoredCandidate(String t, double s) { text = t; score = s; }
    }

    private RamblerBanglaContextSuggester() {}

    static void clearClipboardCacheForTesting() {
        synchronized (CLIP_CACHE_LOCK) { resetClipMetadataLocked(); clipboardPrimaryReadsForTesting = 0; }
    }
    private static void resetClipMetadataLocked() {
        cachedClipSnippet = null; cachedClipReadRealtimeMs = -1L; cachedClipTimestamp = Long.MIN_VALUE;
        cachedClipMimeCount = -1; cachedClipLabel = null;
    }

    static String readSafeClipboardSnippetIfEnabled(Context ctx) {
        if (ctx == null || RamblerTextPipeline.isManualIncognitoActive() || !RamblerBanglaAiSettings.readClipboardReplyContextEnabled(ctx)) return "";
        return readSafeClipboardSnippetCached(ctx);
    }

    /** Timestamp- and listener-cached safe clipboard reader (~2s TTL). */
    static String readSafeClipboardSnippetCached(Context ctx) {
        if (ctx == null || RamblerTextPipeline.isManualIncognitoActive()) return "";
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null && ctx.getApplicationContext() != null && ctx.getApplicationContext() != ctx) {
                cm = (ClipboardManager) ctx.getApplicationContext().getSystemService(Context.CLIPBOARD_SERVICE);
            }
            if (cm == null) return "";
            long nowMs = SystemClock.elapsedRealtime();
            boolean hasPrimary; ClipDescription desc = null;
            try { hasPrimary = cm.hasPrimaryClip(); if (hasPrimary) desc = cm.getPrimaryClipDescription(); } catch (Throwable ignored) { return ""; }
            if (!hasPrimary) {
                synchronized (CLIP_CACHE_LOCK) { ensureClipListenerLocked(cm); resetClipMetadataLocked(); cachedClipSnippet = ""; cachedClipReadRealtimeMs = nowMs; }
                return "";
            }
            long descTs = (desc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ? desc.getTimestamp() : Long.MIN_VALUE;
            int mimeCount = desc != null ? desc.getMimeTypeCount() : -1;
            String label = (desc != null && desc.getLabel() != null) ? desc.getLabel().toString() : null;
            synchronized (CLIP_CACHE_LOCK) {
                ensureClipListenerLocked(cm);
                if (cachedClipSnippet != null && cachedClipboardRef.get() == cm && cachedClipReadRealtimeMs >= 0L
                        && (nowMs - cachedClipReadRealtimeMs) < CLIPBOARD_CACHE_TTL_MS
                        && (descTs > 0L ? descTs == cachedClipTimestamp : (cachedClipListenerAttached && descTs == cachedClipTimestamp))
                        && mimeCount == cachedClipMimeCount && Objects.equals(label, cachedClipLabel)) return cachedClipSnippet;
            }
            clipboardPrimaryReadsForTesting++;
            String resolved = extractSafeSnippetFromClip(ctx, cm.getPrimaryClip());
            synchronized (CLIP_CACHE_LOCK) {
                cachedClipboardRef = new WeakReference<>(cm); cachedClipSnippet = resolved;
                cachedClipReadRealtimeMs = SystemClock.elapsedRealtime(); cachedClipTimestamp = descTs;
                cachedClipMimeCount = mimeCount; cachedClipLabel = label;
            }
            return resolved;
        } catch (Throwable ignored) { return ""; }
    }

    private static void ensureClipListenerLocked(ClipboardManager cm) {
        ClipboardManager prev = cachedClipboardRef.get();
        if (prev == cm && cachedClipListenerAttached) return;
        if (prev != null && prev != cm && cachedClipListener != null) try { prev.removePrimaryClipChangedListener(cachedClipListener); } catch (Throwable ignored) {}
        if (cachedClipListener == null) cachedClipListener = () -> { synchronized (CLIP_CACHE_LOCK) { resetClipMetadataLocked(); } };
        cachedClipboardRef = new WeakReference<>(cm);
        try { cm.addPrimaryClipChangedListener(cachedClipListener); cachedClipListenerAttached = true; } catch (Throwable ignored) { cachedClipListenerAttached = false; }
    }

    private static String extractSafeSnippetFromClip(Context ctx, ClipData clip) {
        ClipData.Item item = (clip != null && clip.getItemCount() > 0) ? clip.getItemAt(0) : null;
        if (item == null) return "";
        CharSequence t = item.getText();
        if (TextUtils.isEmpty(t)) t = item.coerceToText(ctx);
        return (!TextUtils.isEmpty(t) && RamblerBanglaSmartReplyEngine.isSafeClipboardCandidate(t)) ? t.toString().trim() : "";
    }

    public static boolean hasTriggerContext(CharSequence beforeCursor) { return parseContext(beforeCursor) != null; }

    public static List<ContextSuggestion> suggest(Context ctx, CharSequence beforeCursor, int limit) {
        if (limit <= 0) return Collections.emptyList();
        ParsedContext parsed = parseContext(beforeCursor);
        if (parsed == null) return Collections.emptyList();
        RamblerWritingStyleStore.StyleSnapshot style = RamblerWritingStyleStore.snapshot(ctx);
        String styleReg = style.dominantRegister, ctxReg = resolveIncomingContextRegister(ctx);
        String reg = (!styleReg.isEmpty() && !"balanced".equals(styleReg)) ? styleReg : (!ctxReg.isEmpty() ? ctxReg : styleReg);
        LinkedHashMap<String, ScoredCandidate> pool = new LinkedHashMap<>();

        addStylePhraseCandidates(pool, style, parsed, reg, styleReg, ctxReg);
        List<String> lm = GboardRamblerBanglaLM.predictNextWords(parsed.prev2, parsed.prev1, parsed.partialPrefix, Math.max(limit * 3, 12));
        for (int i = 0; i < lm.size(); i++) {
            String w = Normalizer.normalize(lm.get(i), Normalizer.Form.NFC);
            if (!w.isEmpty()) addOrMaxScore(pool, w, 3.2 - (i * 0.14) + registerScore(w, styleReg, ctxReg));
        }
        addRegisterCompanionIfAppropriate(pool, parsed, reg, styleReg, ctxReg);
        if (pool.size() < limit) addColdStartFallback(pool, parsed, reg, styleReg, ctxReg);
        if (pool.isEmpty()) return Collections.emptyList();

        ArrayList<ScoredCandidate> ranked = new ArrayList<>(pool.values());
        ranked.sort((a, b) -> Double.compare(b.score, a.score));
        ArrayList<ContextSuggestion> out = new ArrayList<>(Math.min(limit, ranked.size()));
        for (int i = 0; i < ranked.size() && out.size() < limit; i++) {
            String text = Normalizer.normalize(ranked.get(i).text, Normalizer.Form.NFC).trim();
            if (!text.isEmpty()) out.add(new ContextSuggestion(text, text, parsed.deleteCount));
        }
        return out.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(out);
    }

    private static void addStylePhraseCandidates(Map<String, ScoredCandidate> pool, RamblerWritingStyleStore.StyleSnapshot style,
            ParsedContext parsed, String reg, String styleReg, String ctxReg) {
        if (style == null || style.promotedPhrases.isEmpty()) return;
        for (RamblerWritingStyleStore.PhraseEntry entry : style.promotedPhrases) {
            if (entry == null || entry.phrase.isEmpty()) continue;
            String[] words = entry.phrase.split("\\s+");
            if (words.length < 2) continue;
            double score = 5.0 + Math.min(2.0, entry.count * 0.25);
            if (parsed.deleteCount == 0 && parsed.prev1 != null) {
                if (words.length >= 3 && words[0].equals(parsed.prev2) && words[1].equals(parsed.prev1)) {
                    addOrMaxScore(pool, words[2], score + 1.0 + registerScore(words[2], styleReg, ctxReg));
                } else if (words[0].equals(parsed.prev1)) {
                    String cont = joinFrom(words, 1);
                    if (!cont.isEmpty()) addOrMaxScore(pool, cont, score + registerScore(words[1], styleReg, ctxReg));
                    if (words.length >= 3) addOrMaxScore(pool, words[1], score - 0.3 + registerScore(words[1], styleReg, ctxReg));
                }
            } else if (parsed.deleteCount > 0 && parsed.partialPrefix != null) {
                String prefix = parsed.partialPrefix;
                if (parsed.prev1 != null && words[0].equals(parsed.prev1) && matchesPrefix(words[1], prefix)) {
                    addOrMaxScore(pool, joinFrom(words, 1), score + registerScore(words[1], styleReg, ctxReg));
                    if (words.length >= 3) addOrMaxScore(pool, words[1], score - 0.2 + registerScore(words[1], styleReg, ctxReg));
                } else if (parsed.prev1 == null && matchesPrefix(words[0], prefix)) {
                    addOrMaxScore(pool, entry.phrase, score + registerScore(words[0], styleReg, ctxReg));
                    addOrMaxScore(pool, words[0], score - 0.2 + registerScore(words[0], styleReg, ctxReg));
                }
            }
        }
    }

    private static void addRegisterCompanionIfAppropriate(Map<String, ScoredCandidate> pool, ParsedContext parsed,
            String reg, String styleReg, String ctxReg) {
        if (parsed.prev1 == null) return;
        String cand = switch (parsed.prev1) {
            case "কেমন" -> "formal".equals(reg) ? "আছেন" : ("casual_tumi".equals(reg) ? "আছো" : ("casual_tui".equals(reg) ? "আছিস" : null));
            case "ভালো" -> "আছি";
            case "আপনি", "তুমি" -> "কেমন";
            default -> null;
        };
        if (cand != null && matchesPrefix(cand, parsed.partialPrefix)) addOrMaxScore(pool, cand, 3.6 + registerScore(cand, styleReg, ctxReg));
    }

    private static void addColdStartFallback(Map<String, ScoredCandidate> pool, ParsedContext parsed,
            String reg, String styleReg, String ctxReg) {
        String[] fb = "কেমন".equals(parsed.prev1)
                ? ("casual_tumi".equals(reg) ? new String[]{"আছো", "আছেন", "লাগছে"} : ("casual_tui".equals(reg) ? new String[]{"আছিস", "আছো", "আছেন"} : new String[]{"আছেন", "আছো", "লাগছে"}))
                : (parsed.prev1 != null ? COLD_START_BY_PREV.get(parsed.prev1) : null);
        if (fb == null && parsed.partialPrefix != null && !parsed.partialPrefix.isEmpty()) fb = COLD_START_PREFIX;
        if (fb != null) for (int i = 0; i < fb.length; i++) if (matchesPrefix(fb[i], parsed.partialPrefix)) addOrMaxScore(pool, fb[i], 1.8 - i * 0.1 + registerScore(fb[i], styleReg, ctxReg));
    }

    private static boolean matchesPrefix(String cand, String prefix) { return prefix == null || prefix.isEmpty() || (cand.startsWith(prefix) && !cand.equals(prefix)); }

    private static double registerScore(String w, String styleReg, String ctxReg) {
        boolean explicitStyle = styleReg != null && !styleReg.isEmpty() && !"balanced".equals(styleReg);
        if (!explicitStyle) return ctxReg.isEmpty() ? 0.0 : registerAdjustment(w, ctxReg);
        double base = registerAdjustment(w, styleReg);
        return (!ctxReg.isEmpty() && !ctxReg.equals(styleReg)) ? (base + 0.25 * registerAdjustment(w, ctxReg)) : base;
    }

    /** Reads conservative register cues strictly from opt-in RAM-only screen/notification context. */
    static String resolveIncomingContextRegister(Context ctx) {
        if (ctx == null || RamblerTextPipeline.isManualIncognitoActive()) return "";
        if (!(ctx instanceof InputMethodService ims)) return "";
        EditorInfo info;
        try { info = ims.getCurrentInputEditorInfo(); } catch (Throwable ignored) { return ""; }
        if (info == null || RamblerTextPipeline.isSensitiveOrIncognitoField(info)) return "";
        String pkg = info.packageName;
        if (pkg == null || pkg.trim().isEmpty() || RamblerBanglaNotificationListenerService.isSensitivePackage(pkg)) return "";
        RamblerBanglaAiSettings.Snapshot ai = RamblerBanglaAiSettings.snapshot(ctx);
        if (!ai.contextSuggestionsEnabled || (!ai.screenContextEnabled && !ai.notificationContextEnabled)) return "";
        String text = ai.screenContextEnabled ? RamblerBanglaContextAccessibilityService.getVisibleAppContext(ctx, pkg) : "";
        if ((text == null || text.isEmpty()) && ai.notificationContextEnabled) text = RamblerBanglaNotificationListenerService.getRecentIncomingMessage(ctx, pkg);
        return inferRegisterFromText(text);
    }

    static String inferRegisterFromText(String text) {
        if (text == null || text.trim().isEmpty()) return "";
        String nfc = Normalizer.normalize(text, Normalizer.Form.NFC);
        int formal = 0, tumi = 0, tui = 0;
        for (String raw : nfc.split("[\\s\\u0964\\u0965.,!?;:\"'()\\[\\]{}@#/]+")) {
            if (raw.isEmpty()) continue;
            if (isFormalWord(raw)) formal++;
            else if (isCasualTumiWord(raw)) tumi++;
            else if (isCasualTuiWord(raw)) tui++;
        }
        if (formal > tumi && formal > tui) return "formal";
        if (tumi > formal && tumi > tui) return "casual_tumi";
        if (tui > formal && tui > tumi) return "casual_tui";
        return "";
    }

    private static boolean isFormalWord(String w) {
        return FORMAL_WORDS.contains(w) || w.endsWith("ছেন") || w.endsWith("ছিলেন") || (w.length() >= 4 && (w.endsWith("বেন") || (w.endsWith("ুন") && !NON_VERB_UN_WORDS.contains(w))));
    }
    private static boolean isCasualTumiWord(String w) { return CASUAL_TUMI_WORDS.contains(w) || (w.length() >= 4 && (w.endsWith("ছো") || w.endsWith("ছিলে"))); }
    private static boolean isCasualTuiWord(String w) { return CASUAL_TUI_WORDS.contains(w) || (w.length() >= 4 && (w.endsWith("ছিস") || w.endsWith("ছিলি"))); }

    private static double registerAdjustment(String w, String reg) {
        boolean f = isFormalWord(w), tm = isCasualTumiWord(w), tu = isCasualTuiWord(w);
        return switch (reg) {
            case "formal" -> f ? 1.35 : ((tm || tu) ? -0.95 : 0.0);
            case "casual_tumi" -> tm ? 1.35 : ((f || tu) ? -0.95 : 0.0);
            case "casual_tui" -> tu ? 1.35 : ((f || tm) ? -0.95 : 0.0);
            default -> 0.0;
        };
    }

    private static void addOrMaxScore(Map<String, ScoredCandidate> pool, String text, double score) {
        String key = Normalizer.normalize(text, Normalizer.Form.NFC).trim(); if (key.isEmpty()) return;
        ScoredCandidate ex = pool.get(key);
        if (ex == null) pool.put(key, new ScoredCandidate(key, score)); else if (score > ex.score) ex.score = score;
    }
    private static String joinFrom(String[] words, int from) {
        StringBuilder sb = new StringBuilder(); for (int i = from; i < words.length; i++) { if (i > from) sb.append(' '); sb.append(words[i]); } return sb.toString();
    }

    private static ParsedContext parseContext(CharSequence beforeCursor) {
        if (beforeCursor == null || beforeCursor.length() == 0 || isStrip2TriggerActive(beforeCursor)) return null;
        int len = beforeCursor.length(), startWin = Math.max(0, len - LOOKBACK_CHARS);
        if (startWin > 0) while (startWin < len && (isClusterContinuationChar(beforeCursor.charAt(startWin)) || beforeCursor.charAt(startWin - 1) == '\u09CD')) startWin++;
        String rawTail = beforeCursor.subSequence(startWin, len).toString();
        if (rawTail.isEmpty()) return null;
        int rawLen = rawTail.length(), deleteCount = 0, scanEnd;
        char lastCh = rawTail.charAt(rawLen - 1);
        boolean endsWithSpace = (lastCh == ' ' || lastCh == '\t');
        String partialPrefix = "", tail;
        if (endsWithSpace) {
            tail = Normalizer.normalize(rawTail, Normalizer.Form.NFC);
            scanEnd = trimHorizontalEnd(tail, tail.length());
            if (scanEnd == 0 || !GboardRamblerPayloadCodec.isBengaliWordChar(tail.charAt(scanEnd - 1))) return null;
        } else {
            int rawStart = scanTokenStart(rawTail, rawLen);
            if (rawStart > 0 && isTriggerPrefixChar(rawTail.charAt(rawStart - 1))) return null;
            String rawPartial = rawTail.substring(rawStart, rawLen);
            deleteCount = rawPartial.length();
            partialPrefix = Normalizer.normalize(rawPartial, Normalizer.Form.NFC);
            if (partialPrefix.length() < MIN_PREFIX_CHARS || !isPureBanglaWord(partialPrefix)) return null;
            tail = Normalizer.normalize(rawTail.substring(0, rawStart), Normalizer.Form.NFC);
            scanEnd = trimHorizontalEnd(tail, tail.length());
        }
        String prev1 = extractPrevBanglaWord(tail, scanEnd), prev2 = null;
        if (prev1 == null && scanEnd > 0 && !isSentenceOrClauseStop(tail.charAt(scanEnd - 1))) {
            int w1 = scanTokenStart(tail, scanEnd);
            if (w1 < scanEnd && w1 > 0 && isTriggerPrefixChar(tail.charAt(w1 - 1))) return null;
        }
        if (prev1 != null) prev2 = extractPrevBanglaWord(tail, trimHorizontalEnd(tail, scanTokenStart(tail, scanEnd)));
        if ((endsWithSpace && prev1 == null) || (prev1 == null && partialPrefix.isEmpty())) return null;
        if (GboardRamblerScriptFix.currentLayout3() == 3 && prev1 == null && !GboardRamblerPayloadCodec.containsBengali(partialPrefix)) return null;
        return new ParsedContext(prev2, prev1, partialPrefix, deleteCount);
    }

    private static int trimHorizontalEnd(String s, int end) { while (end > 0 && (s.charAt(end - 1) == ' ' || s.charAt(end - 1) == '\t')) end--; return end; }
    private static int scanTokenStart(String s, int end) { int i = end; while (i > 0 && !isContextBoundary(s.charAt(i - 1))) i--; return i; }
    private static String extractPrevBanglaWord(String tail, int end) {
        if (end <= 0 || isSentenceOrClauseStop(tail.charAt(end - 1))) return null;
        int start = scanTokenStart(tail, end);
        if (start >= end || (start > 0 && isTriggerPrefixChar(tail.charAt(start - 1)))) return null;
        String cand = tail.substring(start, end);
        return isPureBanglaWord(cand) ? cand : null;
    }
    private static boolean isTriggerPrefixChar(char c) { return c == '@' || c == '#' || c == '/'; }
    private static boolean isStrip2TriggerActive(CharSequence bc) {
        RamblerAtMentionStore.ActivePrefix a = RamblerAtMentionStore.extractActivePrefix(bc, false);
        if (a != null && a.kind != null) return true;
        int i = bc.length() - 1;
        while (i >= 0 && !isContextBoundary(bc.charAt(i))) {
            char c = bc.charAt(i); if (isTriggerPrefixChar(c) || (c >= '0' && c <= '9') || GboardRamblerPayloadCodec.isBengaliDigit(c)) return true; i--;
        }
        return i >= 0 && isTriggerPrefixChar(bc.charAt(i));
    }
    private static boolean isPureBanglaWord(String s) {
        if (s == null || s.isEmpty() || !GboardRamblerPayloadCodec.containsBengali(s)) return false;
        for (int i = 0; i < s.length(); i++) if (!GboardRamblerPayloadCodec.isBengaliWordChar(s.charAt(i))) return false;
        return true;
    }
    static boolean isClusterContinuationChar(char c) {
        int type = Character.getType(c);
        return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK
                || (c >= '\u0981' && c <= '\u0983') || c == '\u09BC' || (c >= '\u09BE' && c <= '\u09CD')
                || c == '\u09D7' || (c >= '\u09E2' && c <= '\u09E3') || c == '\u200C' || c == '\u200D' || Character.isLowSurrogate(c);
    }
    private static boolean isSentenceOrClauseStop(char c) { return "\n\r\u0964\u0965.?!,;:@#/()".indexOf(c) >= 0; }
    private static boolean isContextBoundary(char c) { return Character.isWhitespace(c) || isSentenceOrClauseStop(c) || "\"'[]{}".indexOf(c) >= 0; }
}

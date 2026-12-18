/*
 * On-device Bangla contextual next-word & style-phrase suggester (Issue #191).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;

import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerBanglaLM;
import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerPayloadCodec;
import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerScriptFix;

import java.lang.ref.WeakReference;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Combines {@link GboardRamblerBanglaLM} O(log N) trigram/bigram/prefix predictions with
 * {@link RamblerWritingStyleStore} promoted phrases and register preferences ({@code formal} vs
 * {@code casual_tumi}/{@code casual_tui}). Yields cleanly whenever {@code @}, {@code #},
 * {@code /}, or numeric Strip 2.0 triggers are active.
 */
public final class RamblerBanglaContextSuggester {
    private static final int LOOKBACK_CHARS = 160;
    private static final int MIN_PREFIX_CHARS = 2;
    private static final long CLIPBOARD_CACHE_TTL_MS = 2_000L;

    private static final Object CLIP_CACHE_LOCK = new Object();
    private static WeakReference<ClipboardManager> cachedClipboardRef = new WeakReference<>(null);
    private static ClipboardManager.OnPrimaryClipChangedListener cachedClipListener;
    private static boolean cachedClipListenerAttached;
    private static long cachedClipReadRealtimeMs = -1L;
    private static long cachedClipTimestamp = Long.MIN_VALUE;
    private static int cachedClipMimeCount = -1;
    private static String cachedClipLabel;
    private static String cachedClipSnippet;
    static volatile int clipboardPrimaryReadsForTesting;

    private static final Set<String> FORMAL_WORDS = unmodifiableSet(
            "আপনি", "আপনার", "আপনাকে", "আপনারা", "আপনাদের",
            "উনি", "উনার", "উনাকে", "আছেন", "ছিলেন",
            "করুন", "বলুন", "দিন", "যান", "আসুন", "দেখুন", "জানুন", "পারুন", "পারেন",
            "থাকুন", "শুনুন", "নিন", "লিখুন", "পাঠান", "রাখুন", "হন", "খান", "পড়ুন",
            "করবেন", "দেবেন", "দিবেন", "বলবেন", "যাবেন", "আসবেন", "থাকবেন", "পারবেন");

    private static final Set<String> CASUAL_TUMI_WORDS = unmodifiableSet(
            "তুমি", "তোমার", "তোমাকে", "তোমায়", "তোমরা", "তোমাদের",
            "আছো", "ছিলে", "করো", "বলো", "দাও", "যাও", "আসো", "দেখো", "জানো", "পারো",
            "থাকো", "শোনো", "নাও", "লেখো", "পাঠাও", "রাখো", "হও", "খাও", "পড়ো",
            "করবে", "দেবে", "দিবে", "বলবে", "যাবে", "আসবে", "থাকবে", "পারবে");

    private static final Set<String> CASUAL_TUI_WORDS = unmodifiableSet(
            "তুই", "তোর", "তোকে", "তোরা", "তোদের",
            "আছিস", "ছিলি", "করিস", "বলিস", "দিস", "যাস", "আসিস", "দেখিস", "জানিস",
            "পারিস", "থাকিস", "শুনিস", "নিস", "লিখিস", "পাঠাস", "রাখিস", "হস", "খাস");

    private static final Set<String> NON_VERB_UN_WORDS = unmodifiableSet(
            "আগুন", "বেগুন", "সাবুন", "মামুন", "হারুন", "তরুণ", "করুণ",
            "ফাল্গুন", "জুন", "শগুন", "নতুন", "গুণ", "চুন");

    /** Single contextual suggestion chip ready for Strip 2.0 display & commit. */
    public static final class ContextSuggestion {
        public final String label;
        public final String commitText;
        public final int deleteCount;

        public ContextSuggestion(String label, String commitText, int deleteCount) {
            this.label = label == null ? "" : label;
            this.commitText = commitText == null ? "" : commitText;
            this.deleteCount = Math.max(0, deleteCount);
        }
    }

    private static final class ParsedContext {
        final String prev2;
        final String prev1;
        final String partialPrefix;
        final int deleteCount;

        ParsedContext(String prev2, String prev1, String partialPrefix, int deleteCount) {
            this.prev2 = prev2;
            this.prev1 = prev1;
            this.partialPrefix = partialPrefix;
            this.deleteCount = deleteCount;
        }
    }

    private static final class ScoredCandidate {
        final String text;
        double score;

        ScoredCandidate(String text, double score) {
            this.text = text;
            this.score = score;
        }
    }

    private RamblerBanglaContextSuggester() {}

    static void clearClipboardCacheForTesting() {
        synchronized (CLIP_CACHE_LOCK) {
            cachedClipSnippet = null;
            cachedClipReadRealtimeMs = -1L;
            cachedClipTimestamp = Long.MIN_VALUE;
            cachedClipMimeCount = -1;
            cachedClipLabel = null;
            clipboardPrimaryReadsForTesting = 0;
        }
    }

    /** Reads safe clipboard reply context only when enabled and non-incognito, using a short TTL cache. */
    static String readSafeClipboardSnippetIfEnabled(Context ctx) {
        if (ctx == null || RamblerTextPipeline.isManualIncognitoActive()) return "";
        if (!RamblerBanglaAiSettings.readClipboardReplyContextEnabled(ctx)) return "";
        return readSafeClipboardSnippetCached(ctx);
    }

    /**
     * Timestamp- and listener-cached safe clipboard reader (~2s TTL) so repeated keystrokes on
     * Android 12+ do not trigger repeated clipboard access notifications or Binder IPC storms.
     */
    static String readSafeClipboardSnippetCached(Context ctx) {
        if (ctx == null || RamblerTextPipeline.isManualIncognitoActive()) return "";
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) {
                Context appCtx = ctx.getApplicationContext();
                if (appCtx != null && appCtx != ctx) {
                    cm = (ClipboardManager) appCtx.getSystemService(Context.CLIPBOARD_SERVICE);
                }
            }
            if (cm == null) return "";

            long nowMs = SystemClock.elapsedRealtime();
            boolean hasPrimary;
            ClipDescription desc = null;
            try {
                hasPrimary = cm.hasPrimaryClip();
                if (hasPrimary) {
                    desc = cm.getPrimaryClipDescription();
                }
            } catch (Throwable ignored) {
                return "";
            }

            if (!hasPrimary) {
                synchronized (CLIP_CACHE_LOCK) {
                    ensureClipListenerLocked(cm);
                    cachedClipSnippet = "";
                    cachedClipReadRealtimeMs = nowMs;
                    cachedClipTimestamp = Long.MIN_VALUE;
                    cachedClipMimeCount = -1;
                    cachedClipLabel = null;
                }
                return "";
            }

            long descTs = (desc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    ? desc.getTimestamp()
                    : Long.MIN_VALUE;
            int mimeCount = desc != null ? desc.getMimeTypeCount() : -1;
            String label = (desc != null && desc.getLabel() != null) ? desc.getLabel().toString() : null;

            synchronized (CLIP_CACHE_LOCK) {
                ensureClipListenerLocked(cm);
                if (cachedClipSnippet != null
                        && cachedClipboardRef.get() == cm
                        && cachedClipReadRealtimeMs >= 0L
                        && (nowMs - cachedClipReadRealtimeMs) < CLIPBOARD_CACHE_TTL_MS) {
                    boolean timestampMatches = descTs > 0L
                            ? descTs == cachedClipTimestamp
                            : (cachedClipListenerAttached && descTs == cachedClipTimestamp);
                    if (timestampMatches
                            && mimeCount == cachedClipMimeCount
                            && equalsNullable(label, cachedClipLabel)) {
                        return cachedClipSnippet;
                    }
                }
            }

            clipboardPrimaryReadsForTesting++;
            ClipData clip = cm.getPrimaryClip();
            String resolved = extractSafeSnippetFromClip(ctx, clip);
            synchronized (CLIP_CACHE_LOCK) {
                cachedClipboardRef = new WeakReference<>(cm);
                cachedClipSnippet = resolved;
                cachedClipReadRealtimeMs = SystemClock.elapsedRealtime();
                cachedClipTimestamp = descTs;
                cachedClipMimeCount = mimeCount;
                cachedClipLabel = label;
            }
            return resolved;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void ensureClipListenerLocked(ClipboardManager cm) {
        ClipboardManager prev = cachedClipboardRef.get();
        if (prev == cm && cachedClipListenerAttached) return;
        if (prev != null && prev != cm && cachedClipListener != null) {
            try {
                prev.removePrimaryClipChangedListener(cachedClipListener);
            } catch (Throwable ignored) {}
        }
        if (cachedClipListener == null) {
            cachedClipListener = () -> {
                synchronized (CLIP_CACHE_LOCK) {
                    cachedClipSnippet = null;
                    cachedClipReadRealtimeMs = -1L;
                    cachedClipTimestamp = Long.MIN_VALUE;
                    cachedClipMimeCount = -1;
                    cachedClipLabel = null;
                }
            };
        }
        cachedClipboardRef = new WeakReference<>(cm);
        cachedClipListenerAttached = false;
        try {
            cm.addPrimaryClipChangedListener(cachedClipListener);
            cachedClipListenerAttached = true;
        } catch (Throwable ignored) {
            cachedClipListenerAttached = false;
        }
    }

    private static String extractSafeSnippetFromClip(Context ctx, ClipData clip) {
        if (clip == null || clip.getItemCount() <= 0) return "";
        ClipData.Item item = clip.getItemAt(0);
        if (item == null) return "";
        CharSequence text = item.getText();
        if (TextUtils.isEmpty(text)) {
            text = item.coerceToText(ctx);
        }
        if (TextUtils.isEmpty(text)) return "";
        if (!RamblerBanglaSmartReplyEngine.isSafeClipboardCandidate(text)) return "";
        return text.toString().trim();
    }

    private static boolean equalsNullable(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    public static boolean hasTriggerContext(CharSequence beforeCursor) {
        return parseContext(beforeCursor) != null;
    }

    public static List<ContextSuggestion> suggest(
            Context ctx, CharSequence beforeCursor, int limit) {
        if (limit <= 0) return Collections.emptyList();
        ParsedContext parsed = parseContext(beforeCursor);
        if (parsed == null) return Collections.emptyList();

        RamblerWritingStyleStore.StyleSnapshot style = RamblerWritingStyleStore.snapshot(ctx);
        String reg = style.dominantRegister;

        LinkedHashMap<String, ScoredCandidate> pool = new LinkedHashMap<>();

        // 1. Personal style promoted phrases
        addStylePhraseCandidates(pool, style, parsed, reg);

        // 2. O(log N) Statistical Bangla LM continuations & prefix completions
        List<String> lmWords = GboardRamblerBanglaLM.predictNextWords(
                parsed.prev2, parsed.prev1, parsed.partialPrefix, Math.max(limit * 3, 12));
        for (int i = 0; i < lmWords.size(); i++) {
            String w = Normalizer.normalize(lmWords.get(i), Normalizer.Form.NFC);
            if (w.isEmpty()) continue;
            double base = 3.2 - (i * 0.14);
            double regAdj = registerAdjustment(w, reg);
            addOrMaxScore(pool, w, base + regAdj);
        }

        // 3. Register-aligned cue companions when user has a clear register & strong cue word
        addRegisterCompanionIfAppropriate(pool, parsed, reg);

        // 4. Minimal cold-boot fallback only if both LM and style phrases produced fewer than limit
        if (pool.size() < limit) {
            addColdStartFallback(pool, parsed, reg);
        }

        if (pool.isEmpty()) return Collections.emptyList();
        ArrayList<ScoredCandidate> ranked = new ArrayList<>(pool.values());
        Collections.sort(ranked, new Comparator<ScoredCandidate>() {
            @Override
            public int compare(ScoredCandidate a, ScoredCandidate b) {
                return Double.compare(b.score, a.score);
            }
        });

        ArrayList<ContextSuggestion> out = new ArrayList<>(Math.min(limit, ranked.size()));
        for (int i = 0; i < ranked.size() && out.size() < limit; i++) {
            String text = Normalizer.normalize(ranked.get(i).text, Normalizer.Form.NFC).trim();
            if (!text.isEmpty()) {
                out.add(new ContextSuggestion(text, text, parsed.deleteCount));
            }
        }
        return out.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(out);
    }

    private static void addStylePhraseCandidates(
            Map<String, ScoredCandidate> pool,
            RamblerWritingStyleStore.StyleSnapshot style,
            ParsedContext parsed,
            String reg) {
        if (style == null || style.promotedPhrases.isEmpty()) return;
        for (RamblerWritingStyleStore.PhraseEntry entry : style.promotedPhrases) {
            if (entry == null || entry.phrase.isEmpty()) continue;
            String[] words = entry.phrase.split("\\s+");
            if (words.length < 2) continue;
            double phraseScore = 5.0 + Math.min(2.0, entry.count * 0.25);

            if (parsed.deleteCount == 0 && parsed.prev1 != null) {
                if (words.length >= 3 && parsed.prev2 != null
                        && words[0].equals(parsed.prev2) && words[1].equals(parsed.prev1)) {
                    String next = words[2];
                    addOrMaxScore(pool, next, phraseScore + 1.0 + registerAdjustment(next, reg));
                } else if (words[0].equals(parsed.prev1)) {
                    String cont = joinRange(words, 1, words.length);
                    if (!cont.isEmpty()) {
                        addOrMaxScore(pool, cont, phraseScore + registerAdjustment(words[1], reg));
                    }
                    if (words.length >= 3) {
                        addOrMaxScore(pool, words[1], phraseScore - 0.3 + registerAdjustment(words[1], reg));
                    }
                }
            } else if (parsed.deleteCount > 0 && parsed.partialPrefix != null) {
                String prefix = parsed.partialPrefix;
                if (parsed.prev1 != null) {
                    if (words[0].equals(parsed.prev1)
                            && words[1].startsWith(prefix) && !words[1].equals(prefix)) {
                        String cont = joinRange(words, 1, words.length);
                        addOrMaxScore(pool, cont, phraseScore + registerAdjustment(words[1], reg));
                        if (words.length >= 3) {
                            addOrMaxScore(pool, words[1], phraseScore - 0.2 + registerAdjustment(words[1], reg));
                        }
                    }
                } else {
                    if (words[0].startsWith(prefix) && !words[0].equals(prefix)) {
                        addOrMaxScore(pool, entry.phrase, phraseScore + registerAdjustment(words[0], reg));
                        addOrMaxScore(pool, words[0], phraseScore - 0.2 + registerAdjustment(words[0], reg));
                    }
                }
            }
        }
    }

    private static void addRegisterCompanionIfAppropriate(
            Map<String, ScoredCandidate> pool, ParsedContext parsed, String reg) {
        if (parsed.prev1 == null) return;
        String cand = null;
        if ("কেমন".equals(parsed.prev1)) {
            if ("formal".equals(reg)) cand = "আছেন";
            else if ("casual_tumi".equals(reg)) cand = "আছো";
            else if ("casual_tui".equals(reg)) cand = "আছিস";
        } else if ("ভালো".equals(parsed.prev1)) {
            cand = "আছি";
        } else if ("আপনি".equals(parsed.prev1)) {
            cand = "কেমন";
        } else if ("তুমি".equals(parsed.prev1)) {
            cand = "কেমন";
        }
        if (cand != null && matchesPrefix(cand, parsed.partialPrefix)) {
            addOrMaxScore(pool, cand, 3.6 + registerAdjustment(cand, reg));
        }
    }

    private static void addColdStartFallback(
            Map<String, ScoredCandidate> pool, ParsedContext parsed, String reg) {
        String[] fallbacks = null;
        if (parsed.prev1 != null) {
            switch (parsed.prev1) {
                case "আমি":
                    fallbacks = new String[] {"এখন", "ভালো", "একটু", "আজ", "বাংলাদেশ", "বাংলা"};
                    break;
                case "আপনি":
                    fallbacks = new String[] {"কেমন", "কখন", "কোথায়", "ভালো"};
                    break;
                case "তুমি":
                    fallbacks = new String[] {"কেমন", "কখন", "কোথায়", "কি"};
                    break;
                case "কেমন":
                    fallbacks = "casual_tumi".equals(reg)
                            ? new String[] {"আছো", "আছেন", "লাগছে"}
                            : new String[] {"আছেন", "আছো", "লাগছে"};
                    break;
                case "অনেক":
                    fallbacks = new String[] {"ধন্যবাদ", "ভালো", "সময়", "কাজ"};
                    break;
                case "ভালো":
                    fallbacks = new String[] {"আছি", "হয়েছে", "লাগছে", "থেকো"};
                    break;
                default:
                    break;
            }
        }
        if (fallbacks == null && parsed.partialPrefix != null && !parsed.partialPrefix.isEmpty()) {
            fallbacks = new String[] {
                    "ভালো", "ভালোবাসা", "বাংলা", "বাংলাদেশ", "কেমন", "ধন্যবাদ", "আমাকে", "আমাদের"
            };
        }
        if (fallbacks == null) return;
        for (int i = 0; i < fallbacks.length; i++) {
            String w = fallbacks[i];
            if (matchesPrefix(w, parsed.partialPrefix)) {
                addOrMaxScore(pool, w, 1.8 - i * 0.1 + registerAdjustment(w, reg));
            }
        }
    }

    private static boolean matchesPrefix(String candidate, String partialPrefix) {
        if (partialPrefix == null || partialPrefix.isEmpty()) return true;
        return candidate.startsWith(partialPrefix) && !candidate.equals(partialPrefix);
    }

    private static double registerAdjustment(String word, String reg) {
        if ("formal".equals(reg)) {
            if (isFormalWord(word)) return 1.35;
            if (isCasualTumiWord(word) || isCasualTuiWord(word)) return -0.95;
        } else if ("casual_tumi".equals(reg)) {
            if (isCasualTumiWord(word)) return 1.35;
            if (isFormalWord(word) || isCasualTuiWord(word)) return -0.95;
        } else if ("casual_tui".equals(reg)) {
            if (isCasualTuiWord(word)) return 1.35;
            if (isFormalWord(word) || isCasualTumiWord(word)) return -0.95;
        }
        return 0.0;
    }

    private static boolean isFormalWord(String w) {
        if (FORMAL_WORDS.contains(w)) return true;
        if (w.endsWith("ছেন") || w.endsWith("ছিলেন")) return true;
        if (w.endsWith("বেন") && w.length() >= 4) return true;
        return w.endsWith("ুন") && w.length() >= 4 && !NON_VERB_UN_WORDS.contains(w);
    }

    private static boolean isCasualTumiWord(String w) {
        if (CASUAL_TUMI_WORDS.contains(w)) return true;
        return w.length() >= 4 && (w.endsWith("ছো") || w.endsWith("ছিলে"));
    }

    private static boolean isCasualTuiWord(String w) {
        if (CASUAL_TUI_WORDS.contains(w)) return true;
        return w.length() >= 4 && (w.endsWith("ছিস") || w.endsWith("ছিলি"));
    }

    private static void addOrMaxScore(
            Map<String, ScoredCandidate> pool, String text, double score) {
        String key = Normalizer.normalize(text, Normalizer.Form.NFC).trim();
        if (key.isEmpty()) return;
        ScoredCandidate existing = pool.get(key);
        if (existing == null) {
            pool.put(key, new ScoredCandidate(key, score));
        } else if (score > existing.score) {
            existing.score = score;
        }
    }

    private static String joinRange(String[] words, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from) sb.append(' ');
            sb.append(words[i]);
        }
        return sb.toString();
    }

    private static ParsedContext parseContext(CharSequence beforeCursor) {
        if (beforeCursor == null || beforeCursor.length() == 0) return null;
        if (isStrip2TriggerActive(beforeCursor)) return null;

        int len = beforeCursor.length();
        int startWindow = Math.max(0, len - LOOKBACK_CHARS);
        if (startWindow > 0) {
            while (startWindow < len
                    && (isClusterContinuationChar(beforeCursor.charAt(startWindow))
                        || beforeCursor.charAt(startWindow - 1) == '\u09CD')) {
                startWindow++;
            }
        }
        String rawTail = beforeCursor.subSequence(startWindow, len).toString();
        if (rawTail.isEmpty()) return null;

        int rawLen = rawTail.length();
        char rawLastCh = rawTail.charAt(rawLen - 1);
        boolean endsWithSpace = (rawLastCh == ' ' || rawLastCh == '\t');

        String partialPrefix = "";
        int deleteCount = 0;
        String tail;
        int scanEnd;

        if (endsWithSpace) {
            tail = Normalizer.normalize(rawTail, Normalizer.Form.NFC);
            scanEnd = tail.length();
            while (scanEnd > 0 && isHorizontalSpace(tail.charAt(scanEnd - 1))) {
                scanEnd--;
            }
            if (scanEnd == 0) return null;
            char boundaryChar = tail.charAt(scanEnd - 1);
            if (!GboardRamblerPayloadCodec.isBengaliWordChar(boundaryChar)) {
                return null;
            }
        } else {
            // Compute deleteCount on RAW UTF-16 code units BEFORE NFC normalization so NFD sequences
            // (e.g. য+়, ড+়, ে+া) delete the exact buffer characters without under-deleting.
            int rawTokStart = rawLen;
            while (rawTokStart > 0 && !isContextBoundary(rawTail.charAt(rawTokStart - 1))) {
                rawTokStart--;
            }
            if (rawTokStart > 0) {
                char prevBoundary = rawTail.charAt(rawTokStart - 1);
                if (prevBoundary == '@' || prevBoundary == '#' || prevBoundary == '/') {
                    return null;
                }
            }
            String rawPartial = rawTail.substring(rawTokStart, rawLen);
            deleteCount = rawPartial.length();
            partialPrefix = Normalizer.normalize(rawPartial, Normalizer.Form.NFC);
            if (partialPrefix.length() < MIN_PREFIX_CHARS || !isPureBanglaWord(partialPrefix)) {
                return null;
            }
            tail = Normalizer.normalize(rawTail.substring(0, rawTokStart), Normalizer.Form.NFC);
            scanEnd = tail.length();
            while (scanEnd > 0 && isHorizontalSpace(tail.charAt(scanEnd - 1))) {
                scanEnd--;
            }
        }

        String prev1 = null;
        String prev2 = null;
        if (scanEnd > 0) {
            int w1End = scanEnd;
            if (!isSentenceOrClauseStop(tail.charAt(w1End - 1))) {
                int w1Start = w1End;
                while (w1Start > 0 && !isContextBoundary(tail.charAt(w1Start - 1))) {
                    w1Start--;
                }
                if (w1Start < w1End) {
                    if (w1Start > 0 && isTriggerPrefixChar(tail.charAt(w1Start - 1))) {
                        return null;
                    }
                    String candidate1 = tail.substring(w1Start, w1End);
                    if (isPureBanglaWord(candidate1)) {
                        prev1 = candidate1;
                        int p2End = w1Start;
                        while (p2End > 0 && isHorizontalSpace(tail.charAt(p2End - 1))) {
                            p2End--;
                        }
                        if (p2End > 0 && !isSentenceOrClauseStop(tail.charAt(p2End - 1))) {
                            int w2Start = p2End;
                            while (w2Start > 0 && !isContextBoundary(tail.charAt(w2Start - 1))) {
                                w2Start--;
                            }
                            if (w2Start < p2End && (w2Start == 0 || !isTriggerPrefixChar(tail.charAt(w2Start - 1)))) {
                                String candidate2 = tail.substring(w2Start, p2End);
                                if (isPureBanglaWord(candidate2)) {
                                    prev2 = candidate2;
                                }
                            }
                        }
                    }
                }
            }
        }

        if (endsWithSpace && prev1 == null) return null;

        boolean hasBangla = (prev1 != null) || !partialPrefix.isEmpty();
        if (!hasBangla) return null;
        if (GboardRamblerScriptFix.currentLayout3() == 3
                && prev1 == null
                && !GboardRamblerPayloadCodec.containsBengali(partialPrefix)) {
            return null;
        }
        return new ParsedContext(prev2, prev1, partialPrefix, deleteCount);
    }

    private static boolean isTriggerPrefixChar(char c) {
        return c == '@' || c == '#' || c == '/';
    }

    private static boolean isStrip2TriggerActive(CharSequence beforeCursor) {
        RamblerAtMentionStore.ActivePrefix active =
                RamblerAtMentionStore.extractActivePrefix(beforeCursor, false);
        if (active != null) {
            switch (active.kind) {
                case AT_MENTION:
                case EMAIL_DOMAIN:
                case HASHTAG:
                case SLASH_COMMAND:
                case DIGIT_PREFIX:
                    return true;
                default:
                    break;
            }
        }
        int len = beforeCursor.length();
        int i = len - 1;
        while (i >= 0 && !isContextBoundary(beforeCursor.charAt(i))) {
            char c = beforeCursor.charAt(i);
            if (c == '@' || c == '#' || c == '/' || (c >= '0' && c <= '9')
                    || GboardRamblerPayloadCodec.isBengaliDigit(c)) {
                return true;
            }
            i--;
        }
        if (i >= 0) {
            char boundary = beforeCursor.charAt(i);
            if (boundary == '@' || boundary == '#' || boundary == '/') return true;
        }
        return false;
    }

    private static boolean isPureBanglaWord(String s) {
        if (s == null || s.isEmpty() || !GboardRamblerPayloadCodec.containsBengali(s)) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!GboardRamblerPayloadCodec.isBengaliWordChar(s.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isClusterContinuationChar(char c) {
        int type = Character.getType(c);
        return type == Character.NON_SPACING_MARK
                || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK
                || (c >= '\u0981' && c <= '\u0983')
                || c == '\u09BC'
                || (c >= '\u09BE' && c <= '\u09CD')
                || c == '\u09D7'
                || (c >= '\u09E2' && c <= '\u09E3')
                || c == '\u200C'
                || c == '\u200D'
                || Character.isLowSurrogate(c);
    }

    private static boolean isHorizontalSpace(char c) {
        return c == ' ' || c == '\t';
    }

    private static boolean isSentenceOrClauseStop(char c) {
        return c == '\n' || c == '\r' || c == '\u0964' || c == '\u0965'
                || c == '.' || c == '?' || c == '!' || c == ',' || c == ';' || c == ':'
                || c == '@' || c == '#' || c == '/' || c == '(' || c == ')';
    }

    private static boolean isContextBoundary(char c) {
        return Character.isWhitespace(c) || isSentenceOrClauseStop(c)
                || c == '"' || c == '\'' || c == '[' || c == ']' || c == '{' || c == '}';
    }

    private static Set<String> unmodifiableSet(String... items) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(items)));
    }
}
